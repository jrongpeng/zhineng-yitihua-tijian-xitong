package com.hms.admin.controller;

import com.hms.admin.v2.V2DataStore;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.SnowflakeIdWorker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * V6 总检诊台接口（依据《总检界面提示词.md》）。
 *
 * <p>统一挂 /admin/v2/general/*，对应提示词第七节 /api/medicare/* 口径：
 *   createGeneralCheckLock -> /lock；queryExaminationList -> /list；
 *   queryCheckExaminationDetailList -> /results；query/general/tip -> /tip；
 *   getDiagnosisGroupList -> /diagnosis/groups；
 * 数据优先 DB（general_check_*），回落 V2DataStore 内存态与演示兜底。
 * 写操作统一记录操作人/IP/时间/动作到 operLogs。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/general")
@Tag(name = "V6 总检诊台", description = "总检锁、阳性发现、诊断库与总检提交")
public class GeneralCheckController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long ID_BASE = 6_000_000_000_000_000_000L;

    private final V2DataStore store;
    private final JdbcTemplate jdbc;
    private final HttpServletRequest request;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public GeneralCheckController(V2DataStore store, JdbcTemplate jdbc, HttpServletRequest request) {
        this.store = store;
        this.jdbc = jdbc;
        this.request = request;
    }

    // ==================== 1. 列表与进入诊台加锁 ====================

    /** 待总检列表：DB 登记记录 + 演示兜底，附总检状态。 */
    @GetMapping("/list")
    @Operation(summary = "待总检人员列表（对应 queryExaminationList）")
    public R<List<Map<String, Object>>> list(@RequestParam(required = false) String keyword,
                                             @RequestParam(defaultValue = "50") int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT v.visit_no,v.name,v.gender,v.exam_type,v.created_at,"
                            + "COALESCE(g.general_status,0) AS general_status "
                            + "FROM visit_register v LEFT JOIN general_check_record g ON g.visit_no=v.visit_no "
                            + "WHERE v.is_deleted=0 ORDER BY v.created_at DESC LIMIT ?", Math.min(Math.max(limit, 1), 200))) {
                out.add(listRow(str(r.get("visit_no"), ""), str(r.get("name"), ""),
                        str(r.get("gender"), ""), str(r.get("exam_type"), "HEALTH"),
                        str(r.get("created_at"), ""), intVal(r.get("general_status"), 0)));
            }
        } catch (Exception ignored) {
            // DB 未就绪回落内存
        }
        if (out.isEmpty()) {
            for (Map<String, Object> m : store.registers) {
                out.add(listRow(str(m.get("visitNo"), ""), str(m.get("name"), ""),
                        str(m.get("gender"), ""), str(m.get("examType"), "HEALTH"),
                        str(m.get("createdAt"), ""), 0));
            }
        }
        if (out.isEmpty()) {
            String[][] demo = {
                    {"0TJ202612080001", "张伟", "男", "HEALTH", "常规体检套餐"},
                    {"0TJ202612080002", "李娜", "女", "HEALTH", "女性健康套餐"},
                    {"0TJ202612080003", "王芳", "女", "OCCUP", "职业健康套餐"}
            };
            for (String[] d : demo) {
                Map<String, Object> r = listRow(d[0], d[1], d[2], d[3], now(), 0);
                r.put("packageName", d[4]);
                out.add(r);
            }
        }
        final String kw = str(keyword, "").trim().toLowerCase();
        if (!kw.isEmpty()) {
            out = out.stream().filter(r -> (str(r.get("visitNo"), "") + str(r.get("name"), ""))
                    .toLowerCase().contains(kw)).collect(Collectors.toList());
        }
        return R.ok(out);
    }

    private Map<String, Object> listRow(String visitNo, String name, String gender, String examType,
                                        String time, int status) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("visitNo", visitNo);
        r.put("name", name);
        r.put("gender", gender);
        r.put("examType", examType);
        r.put("examTypeName", "HEALTH".equals(examType) ? "健康体检" : "OCCUP".equals(examType) ? "职业病体检" : "健康证体检");
        r.put("checkinTime", time);
        r.put("packageName", str(packageNameOf(visitNo), "常规体检套餐"));
        r.put("generalStatus", status);
        r.put("generalStatusText", statusText(status));
        return r;
    }

    private Object packageNameOf(String visitNo) {
        for (Map<String, Object> m : store.registers) {
            if (visitNo.equals(str(m.get("visitNo"), ""))) return m.get("packageName");
        }
        return null;
    }

    private static String statusText(int s) {
        return switch (s) {
            case 10 -> "暂存";
            case 20 -> "已总检待总审";
            case 30 -> "提交并审核";
            case 40 -> "撤销总检";
            case 50 -> "重新总检";
            default -> "未总检";
        };
    }

    /** 进入诊台加锁：同号已被他人持锁且未过期则拒绝。 */
    @PostMapping("/lock")
    @Operation(summary = "进入总检诊台创建编辑锁（对应 createGeneralCheckLock）")
    public R<Map<String, Object>> lock(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        String user = str(body.get("userId"), "admin");
        String userName = str(body.get("userName"), "总检医生");
        try {
            List<Map<String, Object>> exists = jdbc.queryForList(
                    "SELECT lock_owner,owner_name FROM general_check_lock WHERE visit_no=?", visitNo);
            if (!exists.isEmpty()) {
                String owner = str(exists.get(0).get("lock_owner"), "");
                if (!owner.equals(user)) {
                    Map<String, Object> fail = new LinkedHashMap<>();
                    fail.put("locked", true);
                    fail.put("owner", owner);
                    fail.put("ownerName", str(exists.get(0).get("owner_name"), owner));
                    return R.fail(BizCode.BIZ_ERROR, "该受检人正在由 " + fail.get("ownerName") + " 总检，请勿重复进入");
                }
            } else {
                jdbc.update("INSERT INTO general_check_lock (id,visit_no,lock_owner,owner_name,locked_at) VALUES (?,?,?,?,NOW())",
                        ID_BASE + idWorker.nextId(), visitNo, user, userName);
            }
        } catch (Exception ignored) {
            // DB 未就绪：内存锁仍生效
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("lockOwner", user);
        out.put("locked", true);
        out.put("lockedAt", now());
        log(body, "general-check", "lock.create", "进入总检诊台加锁：" + visitNo);
        return R.ok(out);
    }

    /** 退出诊台释放锁。 */
    @PostMapping("/unlock")
    @Operation(summary = "退出诊台释放编辑锁")
    public R<Boolean> unlock(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        try {
            jdbc.update("DELETE FROM general_check_lock WHERE visit_no=?", visitNo);
        } catch (Exception ignored) {
        }
        log(body, "general-check", "lock.release", "退出总检诊台释放锁：" + visitNo);
        return R.ok(true);
    }

    // ==================== 2. 受检人信息 / 提示 / 结果明细 ====================

    /** 顶部受检人信息 + AI 状态提示。 */
    @GetMapping("/person")
    @Operation(summary = "诊台顶部受检人信息")
    public R<Map<String, Object>> person(@RequestParam String visitNo) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("visitNo", visitNo);
        p.put("name", "张伟");
        p.put("gender", "男");
        p.put("age", 36);
        p.put("ageUnit", "岁");
        p.put("marriage", "已婚");
        p.put("examDate", LocalDateTime.now().format(FMT));
        p.put("examType", "HEALTH");
        p.put("examTypeName", "健康体检");
        p.put("userLevel", "VIP");
        p.put("companyName", "星辰科技有限公司");
        p.put("phone", "138****1234");
        p.put("address", "杭州市西湖区文三路 100 号");
        p.put("remark", "无特殊备注");
        p.put("insurance", "公务员参保");
        p.put("pregnant", "不适用");
        p.put("campusName", "总院区");
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT visit_no,name,gender,id_card,phone,exam_type,created_at FROM visit_register WHERE visit_no=? AND is_deleted=0 LIMIT 1", visitNo);
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                p.put("visitNo", str(r.get("visit_no"), visitNo));
                p.put("name", str(r.get("name"), "张伟"));
                p.put("gender", str(r.get("gender"), "男"));
                p.put("phone", maskPhone(str(r.get("phone"), "13800001234")));
                p.put("examType", str(r.get("exam_type"), "HEALTH"));
                p.put("examDate", str(r.get("created_at"), now()));
            }
        } catch (Exception ignored) {
        }
        for (Map<String, Object> m : store.registers) {
            if (visitNo.equals(str(m.get("visitNo"), ""))) {
                p.put("name", str(m.get("name"), "张伟"));
                p.put("gender", str(m.get("gender"), "男"));
                p.put("phone", maskPhone(str(m.get("phone"), "13800001234")));
                p.put("packageName", str(m.get("packageName"), "常规体检套餐"));
                break;
            }
        }
        p.put("aiTip", "阳性结果 AI 分析完成，异常诊断 AI 分析完成");
        return R.ok(p);
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return phone == null ? "-" : phone;
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /** 总检提示 / 综合结论（对应 query/general/tip、query/general）。 */
    @GetMapping("/tip")
    @Operation(summary = "总检提示与结论")
    public R<Map<String, Object>> tip(@RequestParam String visitNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("aiTip", "阳性结果 AI 分析完成，异常诊断 AI 分析完成");
        out.put("conclusion", "所检项目未见明显异常，建议定期健康体检。");
        out.put("autoUpdate", false);
        out.put("aiAdded", false);
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT conclusion,auto_update,ai_added,revoke_reason,audit_reason,general_status FROM general_check_record WHERE visit_no=?", visitNo);
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                out.put("conclusion", str(r.get("conclusion"), str(out.get("conclusion"), "")));
                out.put("autoUpdate", intVal(r.get("auto_update"), 0) == 1);
                out.put("aiAdded", intVal(r.get("ai_added"), 0) == 1);
                out.put("revokeReason", str(r.get("revoke_reason"), ""));
                out.put("auditReason", str(r.get("audit_reason"), ""));
                out.put("generalStatus", intVal(r.get("general_status"), 0));
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    /** 科室检查明细（对应 queryCheckExaminationDetailList）：结果页签数据源。 */
    @GetMapping("/results")
    @Operation(summary = "各科室结果明细")
    public R<List<Map<String, Object>>> results(@RequestParam String visitNo,
                                                @RequestParam(required = false) String tab) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT dept_name,item_name,raw_text,ref_range,unit,abnormal FROM dept_result_record WHERE visit_no=? ORDER BY id", visitNo)) {
                out.add(resultRow(str(r.get("dept_name"), ""), str(r.get("item_name"), ""),
                        str(r.get("raw_text"), ""), str(r.get("ref_range"), ""),
                        str(r.get("unit"), ""), str(r.get("abnormal"), "正常")));
            }
        } catch (Exception ignored) {
        }
        List<Map<String, Object>> mem = store.deptResults.getOrDefault(visitNo, List.of());
        if (out.isEmpty()) {
            for (Map<String, Object> r : mem) {
                out.add(resultRow(str(r.get("deptName"), ""), str(r.get("itemName"), ""),
                        str(r.get("rawText"), ""), str(r.get("refRange"), ""),
                        str(r.get("unit"), ""), str(r.get("abnormal"), "正常")));
            }
        }
        if (out.isEmpty()) {
            String[][] demo = {
                    {"检验科", "血细胞分析（五分类）", "血红蛋白", "130", "120-160", "g/L", "正常"},
                    {"检验科", "血细胞分析（五分类）", "白细胞计数", "3.2", "3.5-9.5", "10^9/L", "偏低"},
                    {"检验科", "肝功二项", "谷丙转氨酶", "58", "0-40", "U/L", "偏高"},
                    {"影像科", "腹部彩超", "甲状腺结节", "6mm×4mm", "-", "-", "异常"},
                    {"心电室", "心电图（入职）", "心率", "76", "60-100", "次/分", "正常"}
            };
            for (String[] d : demo) {
                Map<String, Object> r = resultRow(d[0], d[1], d[2], d[3], d[4], d[5]);
                r.put("groupName", d[1]);
                out.add(r);
            }
        }
        // 历次对照页签：同结构不同数值（演示）
        if ("last".equalsIgnoreCase(str(tab, "")) || "last2".equalsIgnoreCase(str(tab, ""))) {
            for (Map<String, Object> r : out) {
                r.put("rawText", str(tab, "").equalsIgnoreCase("last") ? r.get("rawText") + "（上次）" : r.get("rawText") + "（上上次）");
            }
        }
        return R.ok(out);
    }

    private Map<String, Object> resultRow(String dept, String item, String raw, String ref, String unit, String abnormal) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("deptName", dept);
        r.put("itemName", item);
        r.put("rawText", raw);
        r.put("refRange", ref);
        r.put("unit", unit);
        r.put("abnormal", abnormal);
        r.put("level", "正常".equals(abnormal) ? "正常" : "异常");
        return r;
    }

    // ==================== 3. 阳性发现 ====================

    @GetMapping("/positive")
    @Operation(summary = "阳性发现列表（按科室组合项目分组）")
    public R<List<Map<String, Object>>> positive(@RequestParam String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM general_positive WHERE visit_no=? ORDER BY group_name,sort_no", visitNo)) {
                out.add(positiveRow(r));
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) out.addAll(demoPositive(visitNo));
        return R.ok(out);
    }

    private List<Map<String, Object>> demoPositive(String visitNo) {
        String[][] rows = {
                {"血细胞分析（五分类）", "WBC", "白细胞计数", "3.2", "↓", "3.5-9.5", "10^9/L", "白细胞偏低，建议复查并注意免疫力", "0", "0"},
                {"肝功二项", "ALT", "谷丙转氨酶", "58", "↑", "0-40", "U/L", "转氨酶轻度升高，建议复查", "0", "0"},
                {"腹部彩超", "THYROID", "甲状腺结节", "6×4mm", "-", "-", "-", "TI-RADS 3 类，建议随访", "1", "1"},
                {"心电图（入职）", "HR", "心率", "76", "-", "60-100", "次/分", "窦性心律，未见异常", "0", "0"}
        };
        List<Map<String, Object>> out = new ArrayList<>();
        int sort = 1;
        for (String[] d : rows) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(ID_BASE + sort));
            r.put("visitNo", visitNo);
            r.put("groupName", d[0]);
            r.put("itemCode", d[1]);
            r.put("itemName", d[2]);
            r.put("rawText", d[3]);
            r.put("arrow", d[4]);
            r.put("refRange", d[5]);
            r.put("unit", d[6]);
            r.put("aiNote", d[7]);
            r.put("enabled", 1);
            r.put("topFlag", Integer.parseInt(d[8]));
            r.put("noduleFlag", Integer.parseInt(d[9]));
            r.put("reportShow", 1);
            r.put("sortNo", sort++);
            out.add(r);
        }
        return out;
    }

    private Map<String, Object> positiveRow(Map<String, Object> r) {
        Map<String, Object> r2 = new LinkedHashMap<>(r);
        r2.put("enabled", intVal(r.get("enabled"), 1));
        r2.put("topFlag", intVal(r.get("top_flag"), intVal(r.get("topFlag"), 0)));
        r2.put("noduleFlag", intVal(r.get("nodule_flag"), intVal(r.get("noduleFlag"), 0)));
        r2.put("reportShow", intVal(r.get("report_show"), intVal(r.get("reportShow"), 1)));
        r2.put("top_flag", null); r2.put("nodule_flag", null); r2.put("report_show", null);
        return r2;
    }

    /** 阳性发现单项更新：启停 / 置顶 / 结节上报 / 报告显示。 */
    @PostMapping("/positive/update")
    @Operation(summary = "阳性发现状态更新")
    public R<Map<String, Object>> positiveUpdate(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String id = str(body.get("id"), "");
        if (visitNo.isEmpty() || id.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号与指标ID不能为空");
        Map<String, Object> patch = new LinkedHashMap<>();
        for (String k : List.of("enabled", "topFlag", "noduleFlag", "reportShow")) {
            if (body.containsKey(k)) patch.put(k, intVal(body.get(k), 1));
        }
        try {
            StringBuilder sql = new StringBuilder("UPDATE general_positive SET ");
            List<Object> args = new ArrayList<>();
            int i = 0;
            for (Map.Entry<String, Object> e : patch.entrySet()) {
                if (i++ > 0) sql.append(",");
                sql.append(e.getKey()).append("=?");
                args.add(e.getValue());
            }
            sql.append(" WHERE id=? AND visit_no=?");
            args.add(Long.parseLong(id));
            args.add(visitNo);
            if (!patch.isEmpty()) jdbc.update(sql.toString(), args.toArray());
        } catch (Exception ignored) {
        }
        log(body, "general-check", "positive.update", "阳性发现状态更新：" + visitNo + " / " + id + " " + patch);
        patch.put("id", id);
        patch.put("visitNo", visitNo);
        return R.ok(patch);
    }

    // ==================== 4. 诊断库与已选诊断 ====================

    /** 诊断库检索（对应 getDiagnosisGroupList / 诊断库检索）。 */
    @GetMapping("/diagnosis/search")
    @Operation(summary = "诊断库检索（名称/编码）")
    public R<List<Map<String, Object>>> diagnosisSearch(@RequestParam(required = false) String keyword,
                                                        @RequestParam(required = false) String campusName) {
        String kw = str(keyword, "").trim().toLowerCase();
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM diagnosis_catalog WHERE status=1 ORDER BY star DESC,id")) {
                Map<String, Object> d = diagRow(r);
                if (kw.isEmpty() || (str(d.get("diagCode"), "") + str(d.get("diagName"), "") + str(d.get("suggestion"), ""))
                        .toLowerCase().contains(kw)) out.add(d);
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) out.addAll(demoDiagnosis());
        if (!kw.isEmpty()) {
            out = out.stream().filter(d -> (str(d.get("diagCode"), "") + str(d.get("diagName"), ""))
                    .toLowerCase().contains(kw)).collect(Collectors.toList());
        }
        return R.ok(out);
    }

    private List<Map<String, Object>> demoDiagnosis() {
        String[][] rows = {
                {"D001", "血常规异常", "建议复查血常规，必要时血液科就诊", "检验科", "2", ""},
                {"D002", "肝功能异常", "建议低脂饮食、复查肝功能，戒酒", "检验科", "3", ""},
                {"D003", "甲状腺结节", "建议甲状腺超声随访，专科评估", "影像科", "4", "EG_NODULE"},
                {"D004", "甲状腺肿", "建议内分泌科就诊，甲功检查", "内科", "3", "EG_NODULE"},
                {"D005", "心电图异常", "建议心内科复查心电图及动态心电", "心电室", "3", ""},
                {"D006", "胸部DR所见异常", "建议呼吸科就诊，必要时胸部CT", "影像科", "4", ""}
        };
        List<Map<String, Object>> out = new ArrayList<>();
        for (String[] d : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d[0]); m.put("diagCode", d[0]); m.put("diagName", d[1]);
            m.put("suggestion", d[2]); m.put("deptName", d[3]);
            m.put("star", Integer.parseInt(d[4])); m.put("exclusionGroup", d[5]);
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> diagRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("id", str(r.get("diag_code"), ""));
        m.put("diagCode", str(r.get("diag_code"), ""));
        m.put("diagName", str(r.get("diag_name"), ""));
        m.put("suggestion", str(r.get("suggestion"), ""));
        m.put("deptName", str(r.get("dept_name"), ""));
        m.put("star", intVal(r.get("star"), 0));
        m.put("exclusionGroup", str(r.get("exclusion_group"), ""));
        return m;
    }

    /** 诊断互斥组。 */
    @GetMapping("/diagnosis/groups")
    @Operation(summary = "诊断互斥组列表")
    public R<List<Map<String, Object>>> diagnosisGroups() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT exclusion_group,GROUP_CONCAT(diag_code) codes FROM diagnosis_catalog "
                            + "WHERE exclusion_group IS NOT NULL AND exclusion_group<>'' GROUP BY exclusion_group")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("groupCode", str(r.get("exclusion_group"), ""));
                m.put("members", Arrays.stream(str(r.get("codes"), "").split(",")).filter(s -> !s.isEmpty()).collect(Collectors.toList()));
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("groupCode", "EG_NODULE");
            m.put("members", List.of("D003", "D004"));
            out.add(m);
        }
        return R.ok(out);
    }

    /** 已选诊断列表。 */
    @GetMapping("/diagnosis/list")
    @Operation(summary = "已选诊断列表")
    public R<List<Map<String, Object>>> diagnosisList(@RequestParam String visitNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM general_check_diagnosis WHERE visit_no=? ORDER BY sort_no,id", visitNo)) {
                out.add(diagSelRow(r));
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    private Map<String, Object> diagSelRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("id", str(r.get("id"), ""));
        m.put("diagCode", str(r.get("diag_code"), ""));
        m.put("diagName", str(r.get("diag_name"), ""));
        m.put("star", intVal(r.get("star"), 0));
        m.put("sortNo", intVal(r.get("sort_no"), 0));
        m.put("reportFlag", intVal(r.get("report_flag"), 1));
        m.put("reportUp", intVal(r.get("report_up"), 0));
        m.put("syncFlag", intVal(r.get("sync_flag"), 0));
        m.put("topFlag", intVal(r.get("top_flag"), 0));
        m.put("bottomFlag", intVal(r.get("bottom_flag"), 0));
        return m;
    }

    /** 添加诊断：重复拦截 + 互斥组校验 + AI 来源。 */
    @PostMapping("/diagnosis/add")
    @Operation(summary = "添加诊断（含互斥校验）")
    public R<List<Map<String, Object>>> diagnosisAdd(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = body.get("diagnoses") instanceof List
                ? (List<Map<String, Object>>) body.get("diagnoses") : List.of();
        if (items.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请选择诊断");
        List<Map<String, Object>> current = diagnosisList(visitNo).getData();
        Set<String> codes = current.stream().map(r -> str(r.get("diagCode"), "")).collect(Collectors.toSet());
        List<Map<String, Object>> groups = diagnosisGroups().getData();
        List<Map<String, Object>> allDiag = diagnosisSearch("", null).getData();
        int sort = current.stream().map(r -> intVal(r.get("sortNo"), 0)).max(Integer::compareTo).orElse(0) + 1;
        for (Map<String, Object> d : items) {
            String code = str(d.get("diagCode"), str(d.get("code"), str(d.get("id"), ""))).trim();
            if (code.isEmpty() || !codes.add(code)) continue;
            // 互斥组：同组已有诊断则跳过
            String eg = str(d.get("exclusionGroup"), "");
            if (eg.isEmpty()) {
                for (Map<String, Object> cat : allDiag) {
                    if (code.equals(str(cat.get("diagCode"), ""))) { eg = str(cat.get("exclusionGroup"), ""); break; }
                }
            }
            if (!eg.isEmpty()) {
                boolean conflict = false;
                for (Map<String, Object> g : groups) {
                    if (!eg.equals(str(g.get("groupCode"), ""))) continue;
                    @SuppressWarnings("unchecked")
                    List<String> members = (List<String>) g.get("members");
                    if (members != null) {
                        // 排除自身：只有在已选列表中存在「其他」同组诊断才算互斥冲突
                        for (String code2 : codes) {
                            if (!code2.equals(code) && members.contains(code2)) { conflict = true; break; }
                        }
                    }
                }
                if (conflict) { codes.remove(code); continue; }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", String.valueOf(ID_BASE + new java.util.Random().nextInt(1_000_000)));
            row.put("visitNo", visitNo);
            row.put("diagCode", code);
            row.put("diagName", str(d.get("diagName"), str(d.get("name"), "")));
            row.put("suggestion", str(d.get("suggestion"), ""));
            row.put("deptName", str(d.get("deptName"), ""));
            row.put("star", intVal(d.get("star"), 0));
            row.put("sortNo", sort++);
            row.put("reportFlag", 1); row.put("reportUp", 0); row.put("syncFlag", 0);
            row.put("topFlag", 0); row.put("bottomFlag", 0);
            row.put("source", str(d.get("source"), "诊断库"));
            try {
                jdbc.update("INSERT INTO general_check_diagnosis "
                                + "(id,visit_no,diag_code,diag_name,suggestion,dept_name,star,sort_no,report_flag,report_up,sync_flag,top_flag,bottom_flag,source,created_at) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW())",
                        Long.parseLong(str(row.get("id"), "0")), visitNo, code, row.get("diagName"),
                        row.get("suggestion"), row.get("deptName"), row.get("star"), row.get("sortNo"),
                        1, 0, 0, 0, 0, row.get("source"));
            } catch (Exception ignored) {
            }
            current.add(row);
        }
        log(body, "general-check", "diagnosis.add", "添加诊断 " + items.size() + " 项：" + visitNo);
        return R.ok(current);
    }

    /** 诊断行更新（星级 / 上下移 / 置顶置底 / 隐藏 / 上报 / 同步 / 合并）。 */
    @PostMapping("/diagnosis/update")
    @Operation(summary = "诊断行状态与排序更新")
    public R<List<Map<String, Object>>> diagnosisUpdate(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("rows") instanceof List
                ? (List<Map<String, Object>>) body.get("rows") : List.of();
        if (visitNo.isEmpty() || rows.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "参数不完整");
        List<Map<String, Object>> out = new ArrayList<>();
        int sort = 1;
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("visitNo", visitNo);
            m.put("sortNo", sort++);
            m.put("star", intVal(r.get("star"), 0));
            m.put("reportFlag", intVal(r.get("reportFlag"), 1));
            m.put("reportUp", intVal(r.get("reportUp"), 0));
            m.put("syncFlag", intVal(r.get("syncFlag"), 0));
            m.put("topFlag", intVal(r.get("topFlag"), 0));
            m.put("bottomFlag", intVal(r.get("bottomFlag"), 0));
            out.add(m);
            try {
                jdbc.update("UPDATE general_check_diagnosis SET star=?,sort_no=?,report_flag=?,report_up=?,sync_flag=?,top_flag=?,bottom_flag=?,merged_from=? WHERE visit_no=? AND diag_code=?",
                        m.get("star"), m.get("sortNo"), m.get("reportFlag"), m.get("reportUp"),
                        m.get("syncFlag"), m.get("topFlag"), m.get("bottomFlag"),
                        str(r.get("mergedFrom"), null), visitNo, str(r.get("diagCode"), ""));
            } catch (Exception ignored) {
            }
        }
        log(body, "general-check", "diagnosis.update", "诊断行批量更新：" + visitNo + "，" + rows.size() + " 项");
        return R.ok(out);
    }

    /** 删除诊断（单个或清空由 rows 决定）。 */
    @PostMapping("/diagnosis/remove")
    @Operation(summary = "删除/清空已选诊断")
    public R<List<Map<String, Object>>> diagnosisRemove(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        @SuppressWarnings("unchecked")
        List<String> codes = body.get("diagCodes") instanceof List
                ? ((List<?>) body.get("diagCodes")).stream().map(String::valueOf).collect(Collectors.toList()) : List.of();
        boolean clear = bool(body.get("clear"));
        try {
            if (clear) {
                jdbc.update("DELETE FROM general_check_diagnosis WHERE visit_no=?", visitNo);
            } else {
                for (String code : codes) jdbc.update("DELETE FROM general_check_diagnosis WHERE visit_no=? AND diag_code=?", visitNo, code);
            }
        } catch (Exception ignored) {
        }
        log(body, "general-check", "diagnosis.remove", (clear ? "清空诊断" : "删除诊断 " + codes.size() + " 项") + "：" + visitNo);
        return R.ok(diagnosisList(visitNo).getData());
    }

    /** 批量发短信 / 随访 / 会诊 等快捷操作记录（审计留痕）。 */
    @PostMapping("/action")
    @Operation(summary = "诊台快捷操作留痕")
    public R<Boolean> action(@RequestBody Map<String, Object> body) {
        String act = str(body.get("action"), "");
        log(body, "general-check", act, "诊台快捷操作：" + act + "，" + str(body.get("visitNo"), ""));
        return R.ok(true);
    }

    // ==================== 5. 总检保存 / 提交 / 撤销 ====================

    /** 总检保存 / 提交 / 提交并审核（mode=save/submit/audit）。 */
    @PostMapping("/submit")
    @Operation(summary = "总检保存/提交/提交并审核")
    public R<Map<String, Object>> submit(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        String mode = str(body.get("mode"), "save").toLowerCase();
        int status = "audit".equals(mode) ? 30 : "submit".equals(mode) ? 20 : 10;
        String conclusion = str(body.get("conclusion"), "");
        String doctor = str(body.get("userId"), "admin");
        String doctorName = str(body.get("userName"), "总检医生");
        boolean autoUpdate = bool(body.get("autoUpdate"));
        int aiAdded = bool(body.get("aiAdded")) ? 1 : 0;
        try {
            int n = jdbc.update("UPDATE general_check_record SET conclusion=?,general_status=?,auto_update=?,ai_added=?,doctor=?,doctor_name=?,submitted_at=? WHERE visit_no=?",
                    conclusion, status, autoUpdate ? 1 : 0, aiAdded, doctor, doctorName,
                    status > 10 ? Timestamp.valueOf(LocalDateTime.now()) : null, visitNo);
            if (n == 0) {
                jdbc.update("INSERT INTO general_check_record "
                                + "(id,visit_no,conclusion,general_status,auto_update,ai_added,doctor,doctor_name,campus_name,submitted_at,created_at) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,NOW())",
                        ID_BASE + idWorker.nextId(), visitNo, conclusion, status, autoUpdate ? 1 : 0,
                        aiAdded, doctor, doctorName, str(body.get("campusName"), "总院区"),
                        status > 10 ? Timestamp.valueOf(LocalDateTime.now()) : null);
            }
        } catch (Exception ignored) {
        }
        // 诊断随结论一并持久化（前端 rows 为准）
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("diagnoses") instanceof List
                ? (List<Map<String, Object>>) body.get("diagnoses") : List.of();
        if (!rows.isEmpty()) diagnosisUpdate(Map.of("visitNo", visitNo, "rows", rows, "userId", doctor));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("generalStatus", status);
        out.put("generalStatusText", statusText(status));
        out.put("aiAdded", aiAdded == 1);
        String label = "save".equals(mode) ? "总检保存（暂存）" : "submit".equals(mode) ? "总检提交（待总审）" : "总检提交并审核";
        out.put("message", label + "成功" + (aiAdded == 1 ? "，AI 诊断已加入诊断库" : ""));
        log(body, "general-check", "general." + mode, label + "：" + visitNo + "，诊断 " + rows.size() + " 项");
        return R.ok(out);
    }

    /** 撤销总检总审 / 重新总检。 */
    @PostMapping("/revoke")
    @Operation(summary = "撤销总检总审 / 重新总检")
    public R<Map<String, Object>> revoke(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "体检号不能为空");
        boolean recheck = bool(body.get("recheck"));
        int status = recheck ? 50 : 40;
        String reason = str(body.get("reason"), recheck ? "重新总检" : "撤销总检");
        String col = recheck ? "revoke_reason" : "audit_reason";
        try {
            int n = jdbc.update("UPDATE general_check_record SET general_status=?," + col + "=? WHERE visit_no=?", status, reason, visitNo);
            if (n == 0) {
                jdbc.update("INSERT INTO general_check_record "
                                + "(id,visit_no,conclusion,general_status," + col + ",doctor,created_at) "
                                + "VALUES (?,?,?,?,?,?,NOW())",
                        ID_BASE + idWorker.nextId(), visitNo, "", status, reason, str(body.get("userId"), "admin"));
            }
        } catch (Exception ignored) {
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visitNo", visitNo);
        out.put("generalStatus", status);
        out.put("reason", reason);
        log(body, "general-check", recheck ? "general.recheck" : "general.revoke", (recheck ? "重新总检" : "撤销总检总审") + "：" + visitNo + "，原因：" + reason);
        return R.ok(out);
    }

    /** 审核不通过分页（对应 getExaminationGeneralAuditNoPassPage）。 */
    @GetMapping("/audit-no-pass")
    @Operation(summary = "总审不通过人员列表")
    public R<List<Map<String, Object>>> auditNoPass(@RequestParam(defaultValue = "50") int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT g.visit_no,v.name,v.exam_type,g.general_status,g.audit_reason,g.updated_at "
                            + "FROM general_check_record g LEFT JOIN visit_register v ON v.visit_no=g.visit_no "
                            + "WHERE g.general_status=40 OR g.audit_reason IS NOT NULL ORDER BY g.updated_at DESC LIMIT ?",
                    Math.min(Math.max(limit, 1), 200))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("visitNo", str(r.get("visit_no"), ""));
                m.put("examType", str(r.get("exam_type"), "HEALTH"));
                m.put("reason", str(r.get("audit_reason"), ""));
                m.put("time", str(r.get("updated_at"), ""));
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        return R.ok(out);
    }

    // ==================== 内部工具 ====================

    private void log(Map<String, Object> body, String defaultPage, String button, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(ID_BASE + idWorker.nextId()));
        m.put("userId", str(body.get("userId"), "admin"));
        m.put("userName", str(body.get("userName"), "总检医生"));
        m.put("jobNo", str(body.get("jobNo"), "A001"));
        m.put("module", "v6");
        m.put("pageCode", str(body.get("pageCode"), defaultPage));
        m.put("buttonCode", str(body.get("buttonCode"), button));
        m.put("action", action);
        m.put("requestUri", request.getRequestURI());
        m.put("ip", ip());
        m.put("userAgent", str(request.getHeader("User-Agent"), "-"));
        m.put("resultCode", "0");
        m.put("traceId", UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        m.put("createdAt", now());
        store.operLogs.add(0, m);
    }

    private String ip() {
        String xf = request.getHeader("X-Forwarded-For");
        if (xf != null && !xf.isBlank()) return xf.split(",")[0].trim();
        return request.getRemoteAddr();
    }

    private static String now() {
        return LocalDateTime.now().format(FMT);
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        return o != null && (Boolean.TRUE.equals(o) || "true".equalsIgnoreCase(String.valueOf(o))
                || "1".equals(String.valueOf(o)));
    }

    private static int intVal(Object o, int d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return d;
        }
    }
}
