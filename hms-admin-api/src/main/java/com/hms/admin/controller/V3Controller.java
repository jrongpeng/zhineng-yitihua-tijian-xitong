package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.admin.v2.CodeGenerator;
import com.hms.admin.v2.V2DataStore;
import com.hms.admin.service.PdfTemplateService;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * V3 功能优化接口：导检单/条码单拖拽模板、组合项目双排序、体检科室、科室结果录入。
 *
 * <p>路径统一挂在 /admin/v2 下，与 V2Controller 具体路径不重叠。
 * 数据优先落库（sql/v2-slip-upgrade.sql 中的表），表未就绪时回落 V2DataStore 内存态，
 * 保证演示环境可完整联调；所有写操作记录操作人、IP、时间与页面/按钮标识。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2")
@Tag(name = "V3 单据与科室优化", description = "导检单/条码单模板设计、组合项目双排序、体检科室、科室结果录入")
public class V3Controller {

    private static final Logger LOGGER = LoggerFactory.getLogger(V3Controller.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long ID_BASE = 3_000_000_000_000_000_000L;

    private final V2DataStore store;
    private final JdbcTemplate jdbc;
    private final HttpServletRequest request;
    private final CodeGenerator codes;
    private final ExamDateService examDateService;
    private final PdfTemplateService pdfTemplateService;
    private final com.hms.admin.service.ComboCodeSupport comboCodeSupport;
    private final com.hms.admin.service.ReexamSupport reexamSupport;

    public V3Controller(V2DataStore store, JdbcTemplate jdbc, HttpServletRequest request,
                        ExamDateService examDateService, PdfTemplateService pdfTemplateService,
                        com.hms.admin.service.ComboCodeSupport comboCodeSupport,
                        com.hms.admin.service.ReexamSupport reexamSupport) {
        this.store = store;
        this.jdbc = jdbc;
        this.request = request;
        this.codes = new CodeGenerator(jdbc);
        this.examDateService = examDateService;
        this.pdfTemplateService = pdfTemplateService;
        this.comboCodeSupport = comboCodeSupport;
        this.reexamSupport = reexamSupport;
    }

    /** 启动时幂等建结果模板表并补结果记录扩展列（sql/dept-result-upgrade.sql）。 */
    @PostConstruct
    public void bootstrapDeptResult() {
        try {
            ClassPathResource res = new ClassPathResource("dept-result-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            List<String> statements = Arrays.stream(text.split(";"))
                    .map(x -> x.replaceAll("(?m)^\\s*--.*$", "").trim())
                    .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            int ok = 0;
            for (String stmt : statements) {
                try { jdbc.execute(stmt); ok++; }
                catch (Exception e) { /* CREATE TABLE IF NOT EXISTS / INSERT IGNORE / 重复 ALTER 均可跳过 */ }
            }
            LOGGER.info("[DEPT-RESULT-DDL] 结果模板表就绪，执行 {}/{} 条", ok, statements.size());
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT-DDL] 自举失败（可手动执行 sql/dept-result-upgrade.sql）: {}", e.getMessage());
        }
    }

    // ==================== 1. 单据模板与可拖拽字段字典 ====================

    /** 字段字典：personal 个人信息 / item 项目信息 / barcode 条码与页眉页脚。 */
    private static final List<Map<String, Object>> SLIP_FIELDS = fieldDefs();

    private static List<Map<String, Object>> fieldDefs() {
        List<Map<String, Object>> out = new ArrayList<>();
        String[][] defs = {
                {"visitNo", "体检号", "personal"}, {"name", "姓名", "personal"},
                {"gender", "性别", "personal"}, {"age", "年龄", "personal"},
                {"idCard", "证件号码", "personal"}, {"phone", "联系电话", "personal"},
                {"archiveNo", "档案号", "personal"}, {"companyName", "团体客户", "personal"},
                {"packageName", "体检套餐", "personal"}, {"examType", "体检类型", "personal"},
                {"campusName", "院区", "personal"}, {"examDate", "体检日期", "personal"},
                {"address", "联系地址", "personal"}, {"emergencyContact", "紧急联系人", "personal"},
                {"dept", "科室", "item"}, {"itemName", "检查项目", "item"},
                {"place", "检查位置", "item"}, {"itemCode", "项目编码", "item"},
                {"comboName", "组合项目", "item"}, {"sortNo", "导检序号", "item"},
                {"barcode", "条码图形", "barcode"}, {"barcodeText", "体检号条码文字", "barcode"},
                {"slipTitle", "单据标题", "barcode"}, {"footerNote", "页脚说明", "barcode"}
        };
        for (String[] d : defs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", d[0]);
            m.put("label", d[1]);
            m.put("group", d[2]);
            m.put("groupName", "personal".equals(d[2]) ? "个人信息" : "item".equals(d[2]) ? "项目信息" : "条码与其他");
            out.add(m);
        }
        return Collections.unmodifiableList(out);
    }

    @GetMapping("/slip/fields")
    @Operation(summary = "可拖拽字段字典（个人信息 / 项目信息 / 条码）")
    public R<List<Map<String, Object>>> slipFields() {
        return R.ok(SLIP_FIELDS);
    }

    @GetMapping("/slip/templates")
    @Operation(summary = "导检单与条码单模板列表")
    public R<List<Map<String, Object>>> slipTemplates() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String type : List.of("GUIDE", "BARCODE", "SETTLEMENT")) {
            out.add(loadTemplate(type));
        }
        return R.ok(out);
    }

    @GetMapping("/slip/template")
    @Operation(summary = "按类型读取单个模板")
    public R<Map<String, Object>> slipTemplate(@RequestParam(defaultValue = "GUIDE") String type) {
        return R.ok(loadTemplate(normalizeType(type)));
    }

    @PostMapping("/slip/template/save")
    @Operation(summary = "保存拖拽设计后的模板（字段布局、纸张尺寸、条码样式）")
    public R<Map<String, Object>> saveTemplate(@RequestBody Map<String, Object> body) {
        String type = normalizeType(str(body.get("templateType"), "GUIDE"));
        String fieldsJson;
        try {
            Object f = body.get("fields");
            fieldsJson = MAPPER.writeValueAsString(f == null ? List.of() : f);
        } catch (Exception e) {
            return R.fail(BizCode.PARAM_ERROR, "字段布局不是合法结构");
        }
        boolean settle = "SETTLEMENT".equals(type);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("templateType", type);
        row.put("templateName", str(body.get("templateName"), settle ? "标准体检结算单（V2）"
                : type.equals("GUIDE") ? "标准导检单" : "标准条码单"));
        row.put("pageWidth", dec(body.get("pageWidth"), settle ? 210 : type.equals("GUIDE") ? 210 : 80));
        row.put("pageHeight", dec(body.get("pageHeight"), settle ? 297 : type.equals("GUIDE") ? 297 : 50));
        row.put("pageOrientation", str(body.get("pageOrientation"), settle ? "portrait"
                : type.equals("GUIDE") ? "portrait" : "landscape"));
        row.put("title", str(body.get("title"), settle ? "体 检 结 算 单"
                : type.equals("GUIDE") ? "体检导检单" : "体检条码单"));
        row.put("fontSize", intVal(body.get("fontSize"), settle ? 9 : type.equals("GUIDE") ? 13 : 12));
        row.put("fieldsJson", fieldsJson);
        row.put("barcodeStyle", str(body.get("barcodeStyle"), "CODE128"));
        row.put("barcodeHeight", intVal(body.get("barcodeHeight"), settle ? 34 : type.equals("GUIDE") ? 40 : 36));
        // 结算单条码下方不再打印文字（用户口径：条码下面的字去掉）
        row.put("barcodeShowText", settle ? 0 : bool(body.get("barcodeShowText")) ? 1 : 0);
        try {
            Object parsed = MAPPER.readValue(fieldsJson, Object.class);
            row.put("fields", parsed);
        } catch (Exception e) {
            row.put("fields", List.of());
        }

        boolean persisted = persistTemplate(type, row);
        store.slipTemplates.put(type, row);
        // 保存即生效：清掉 PDF 模板快照，下一次打印立即使用新版式
        pdfTemplateService.invalidateTemplate(type);
        row.put("persisted", persisted);
        row.put("updatedAt", now());
        Object fieldCount = row.get("fields");
        log(body, "slip-design", "slip.template.save", "保存" + row.get("templateName") + "模板，字段 "
                + (fieldCount instanceof List<?> l ? l.size() : 0) + " 个");
        return R.ok(row);
    }

    @PostMapping("/slip/template/reset")
    @Operation(summary = "恢复指定类型的默认模板")
    public R<Map<String, Object>> resetTemplate(@RequestBody Map<String, Object> body) {
        String type = normalizeType(str(body.get("templateType"), "GUIDE"));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("templateType", type);
        row.put("templateName", type.equals("GUIDE") ? "标准导检单" : "标准条码单");
        row.put("pageWidth", type.equals("GUIDE") ? 210 : 80);
        row.put("pageHeight", type.equals("GUIDE") ? 297 : 50);
        row.put("pageOrientation", type.equals("GUIDE") ? "portrait" : "landscape");
        row.put("title", type.equals("GUIDE") ? "体检导检单" : "体检条码单");
        row.put("fontSize", type.equals("GUIDE") ? 13 : 12);
        row.put("fields", List.of());
        row.put("barcodeStyle", "CODE128");
        row.put("barcodeHeight", type.equals("GUIDE") ? 40 : 36);
        row.put("barcodeShowText", 1);
        persistTemplate(type, row);
        store.slipTemplates.put(type, row);
        pdfTemplateService.invalidateTemplate(type);
        log(body, "slip-design", "slip.template.reset", "恢复默认" + row.get("templateName"));
        return R.ok(row);
    }

    private Map<String, Object> loadTemplate(String type) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM sys_slip_template WHERE template_type=? AND IFNULL(is_deleted,0)=0"
                            + " ORDER BY is_default DESC, sort_no ASC, id ASC LIMIT 1", type);
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("templateType", str(r.get("template_type"), type));
                out.put("templateName", str(r.get("template_name"), ""));
                out.put("pageWidth", r.get("page_width"));
                out.put("pageHeight", r.get("page_height"));
                out.put("pageOrientation", str(r.get("page_orientation"), "portrait"));
                out.put("title", str(r.get("title"), ""));
                out.put("fontSize", intVal(r.get("font_size"), 13));
                out.put("barcodeStyle", str(r.get("barcode_style"), "CODE128"));
                out.put("barcodeHeight", intVal(r.get("barcode_height"), 40));
                out.put("barcodeShowText", intVal(r.get("barcode_show_text"), 1));
                String json = str(r.get("fields_json"), "[]");
                try {
                    out.put("fields", MAPPER.readValue(json, Object.class));
                } catch (Exception e) {
                    out.put("fields", List.of());
                }
                out.put("persisted", true);
                return out;
            }
        } catch (Exception ignored) {
            // 表未导入或数据库不可用：回落内存态
        }
        return new LinkedHashMap<>(store.slipTemplates.getOrDefault(type, Map.of()));
    }

    private boolean persistTemplate(String type, Map<String, Object> row) {
        try {
            String fieldsJson = MAPPER.writeValueAsString(row.getOrDefault("fields", List.of()));
            // 设计器保存的是「该类型的默认模板」：存在则按 id 更新，不存在才新增
            List<Map<String, Object>> exist = jdbc.queryForList(
                    "SELECT id FROM sys_slip_template WHERE template_type=? AND IFNULL(is_deleted,0)=0"
                            + " ORDER BY is_default DESC, sort_no ASC, id ASC LIMIT 1", type);
            if (!exist.isEmpty()) {
                jdbc.update("UPDATE sys_slip_template SET template_name=?,page_width=?,page_height=?,page_orientation=?,"
                                + "title=?,font_size=?,fields_json=?,barcode_style=?,barcode_height=?,barcode_show_text=?,"
                                + "is_default=1 WHERE id=?",
                        row.get("templateName"), row.get("pageWidth"), row.get("pageHeight"), row.get("pageOrientation"),
                        row.get("title"), row.get("fontSize"), fieldsJson, row.get("barcodeStyle"),
                        row.get("barcodeHeight"), row.get("barcodeShowText"), exist.get(0).get("id"));
            } else {
                long legacyId = "GUIDE".equals(type) ? 1L : "BARCODE".equals(type) ? 2L : 3L;
                Long maxId = jdbc.queryForObject("SELECT IFNULL(MAX(id),0) FROM sys_slip_template", Long.class);
                long newId = (maxId == null || maxId == 0) ? legacyId : maxId + 1;
                jdbc.update("INSERT INTO sys_slip_template "
                                + "(id,template_type,template_name,page_width,page_height,page_orientation,title,font_size,"
                                + "fields_json,barcode_style,barcode_height,barcode_show_text,is_default,sort_no) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,1,10)",
                        newId, type, row.get("templateName"), row.get("pageWidth"),
                        row.get("pageHeight"), row.get("pageOrientation"), row.get("title"), row.get("fontSize"),
                        fieldsJson, row.get("barcodeStyle"), row.get("barcodeHeight"), row.get("barcodeShowText"));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== 2. 组合项目导检单 / 报告单双排序 ====================

    @GetMapping("/combo-sort/list")
    @Operation(summary = "组合项目双排序列表（导检单排序 / 报告单排序）")
    public R<List<Map<String, Object>>> comboSortList() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, int[]> dbSort = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT combo_code,guide_sort_no,report_sort_no FROM sys_combo_sort")) {
                dbSort.put(str(r.get("combo_code"), ""),
                        new int[]{intVal(r.get("guide_sort_no"), 0), intVal(r.get("report_sort_no"), 0)});
            }
        } catch (Exception ignored) {
            // 表未就绪：使用内存态
        }
        int i = 1;
        for (Map<String, Object> c : store.kbComboItems) {
            String code = str(c.get("id"), str(c.get("code"), ""));
            int[] s = dbSort.getOrDefault(code, new int[]{intVal(c.get("guideSortNo"), i), intVal(c.get("reportSortNo"), i)});
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("comboCode", code);
            m.put("comboName", str(c.get("name"), ""));
            m.put("guideSortNo", s[0]);
            m.put("reportSortNo", s[1]);
            out.add(m);
            i++;
        }
        return R.ok(out);
    }

    @PostMapping("/combo-sort/save")
    @Operation(summary = "保存组合项目导检单 / 报告单排序")
    public R<Map<String, Object>> comboSortSave(@RequestBody Map<String, Object> body) {
        List<Map<String, Object>> rows = maps(body.get("rows"));
        if (rows.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "排序数据不能为空");
        int saved = 0;
        for (Map<String, Object> r : rows) {
            String code = str(r.get("comboCode"), "");
            if (code.isBlank()) continue;
            int guide = intVal(r.get("guideSortNo"), 0);
            int report = intVal(r.get("reportSortNo"), 0);
            try {
                jdbc.update("INSERT INTO sys_combo_sort (combo_code,combo_name,guide_sort_no,report_sort_no) "
                                + "VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE combo_name=VALUES(combo_name),"
                                + "guide_sort_no=VALUES(guide_sort_no),report_sort_no=VALUES(report_sort_no)",
                        code, str(r.get("comboName"), ""), guide, report);
                saved++;
            } catch (Exception ignored) {
                // 表未就绪时继续，内存态仍更新
            }
            for (Map<String, Object> c : store.kbComboItems) {
                if (code.equals(str(c.get("id"), str(c.get("code"), "")))) {
                    c.put("guideSortNo", guide);
                    c.put("reportSortNo", report);
                    break;
                }
            }
        }
        log(body, "kb-combo-sort", "combo.sort.save", "保存组合项目双排序 " + saved + " 条");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", saved);
        out.put("total", rows.size());
        return R.ok(out);
    }

    // ==================== 3. 体检科室（图一「编辑科室」） ====================

    @GetMapping("/exam-dept/list")
    @Operation(summary = "体检科室列表（含三项病史与全科体检标记）")
    public R<List<Map<String, Object>>> examDeptList() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT * FROM sys_exam_dept WHERE is_deleted=0 ORDER BY sort_no,id")) {
                out.add(examDeptRow(r));
            }
        } catch (Exception e) {
            // 表未就绪：返回空列表由前端显示空态，不再回落内存演示科室
            return R.ok(new ArrayList<>());
        }
        out.sort(Comparator.comparingInt(m -> intVal(m.get("sortNo"), 0)));
        return R.ok(out);
    }

    @PostMapping("/exam-dept/save")
    @Operation(summary = "新增 / 编辑体检科室")
    public R<Map<String, Object>> examDeptSave(@RequestBody Map<String, Object> body) {
        String name = str(body.get("deptName"), "").trim();
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "科室名称不能为空");
        String id = str(body.get("id"), "");
        // 同名科室复用已有 DB 记录，避免唯一键冲突导致 DB / 内存态 ID 分叉
        if (id.isEmpty()) {
            try {
                List<Map<String, Object>> exist = jdbc.queryForList(
                        "SELECT id FROM sys_exam_dept WHERE dept_name=? AND is_deleted=0 LIMIT 1", name);
                if (!exist.isEmpty()) id = str(exist.get(0).get("id"), "");
            } catch (Exception ignored) {
                // 表未就绪：内存态去重
            }
            if (id.isEmpty()) {
                for (Map<String, Object> m : store.examDepartments) {
                    if (name.equals(str(m.get("deptName"), ""))) {
                        id = str(m.get("id"), "");
                        break;
                    }
                }
            }
        }
        // 同名复用后仍无 id 才视为真正新增；新增时自动生成 KS + 6 位数字编码
        boolean isNew = id.isEmpty();
        String deptCode = str(body.get("deptCode"), "").trim();
        if (isNew && deptCode.isEmpty()) {
            try {
                deptCode = codes.generate("exam-dept", "sys_exam_dept", "dept_code");
            } catch (Exception e) {
                return R.fail(BizCode.SYSTEM_ERROR, "科室编码生成失败：" + e.getMessage());
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", isNew ? String.valueOf(ID_BASE + store.nextId()) : id);
        row.put("deptCode", deptCode);
        row.put("deptName", name);
        row.put("sortNo", intVal(body.get("sortNo"), 0));
        row.put("remark", str(body.get("remark"), ""));
        row.put("generalFlag", yesNo(body.get("generalFlag"), "否"));
        row.put("diseaseHistory", history(body.get("diseaseHistory")));
        row.put("familyHistory", history(body.get("familyHistory")));
        row.put("surgeryHistory", history(body.get("surgeryHistory")));
        row.put("status", 1);
        boolean persisted = false;
        try {
            if (isNew) {
                jdbc.update("INSERT INTO sys_exam_dept (id,dept_code,dept_name,sort_no,remark,general_flag,"
                                + "disease_history,family_history,surgery_history,status,is_deleted) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,1,0)",
                        Long.parseLong(str(row.get("id"), "0")), deptCode, name, row.get("sortNo"), row.get("remark"),
                        row.get("generalFlag"), row.get("diseaseHistory"), row.get("familyHistory"),
                        row.get("surgeryHistory"));
            } else if (id.matches("\\d+")) {
                jdbc.update("UPDATE sys_exam_dept SET dept_name=?,sort_no=?,remark=?,general_flag=?,"
                                + "disease_history=?,family_history=?,surgery_history=? WHERE id=?",
                        name, row.get("sortNo"), row.get("remark"), row.get("generalFlag"),
                        row.get("diseaseHistory"), row.get("familyHistory"), row.get("surgeryHistory"),
                        Long.parseLong(id));
            } else {
                // 演示数据的字符串 ID：按科室名称更新 DB 记录
                jdbc.update("UPDATE sys_exam_dept SET sort_no=?,remark=?,general_flag=?,"
                                + "disease_history=?,family_history=?,surgery_history=? WHERE dept_name=?",
                        row.get("sortNo"), row.get("remark"), row.get("generalFlag"),
                        row.get("diseaseHistory"), row.get("familyHistory"), row.get("surgeryHistory"), name);
            }
            persisted = true;
        } catch (Exception ignored) {
            // 表未就绪或约束冲突：回落内存态
        }
        upsertMemory(store.examDepartments, row);
        row.put("persisted", persisted);
        log(body, "exam-department", "exam.dept.save", (id.isEmpty() ? "新增" : "编辑") + "体检科室：" + name);
        return R.ok(row);
    }

    @PostMapping("/exam-dept/delete")
    @Operation(summary = "删除体检科室")
    public R<Map<String, Object>> examDeptDelete(@RequestBody Map<String, Object> body) {
        String id = str(body.get("id"), "");
        if (id.isBlank()) return R.fail(BizCode.PARAM_ERROR, "科室 ID 不能为空");
        try {
            // 物理删除：科室名称有唯一键，软删记录会占用名称导致无法再次新增
            if (id.matches("\\d+")) jdbc.update("DELETE FROM sys_exam_dept WHERE id=?", Long.parseLong(id));
            else jdbc.update("DELETE FROM sys_exam_dept WHERE dept_name=?", id);
        } catch (Exception ignored) {
            // 表未就绪：内存态删除
        }
        store.examDepartments.removeIf(m -> id.equals(str(m.get("id"), "")));
        log(body, "exam-department", "exam.dept.delete", "删除体检科室 " + id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", 1);
        out.put("id", id);
        return R.ok(out);
    }

    private Map<String, Object> examDeptRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", str(r.get("id"), ""));
        m.put("deptCode", str(r.get("dept_code"), ""));
        m.put("deptName", str(r.get("dept_name"), ""));
        m.put("sortNo", intVal(r.get("sort_no"), 0));
        m.put("remark", str(r.get("remark"), ""));
        m.put("generalFlag", str(r.get("general_flag"), "否"));
        m.put("diseaseHistory", str(r.get("disease_history"), "无"));
        m.put("familyHistory", str(r.get("family_history"), "无"));
        m.put("surgeryHistory", str(r.get("surgery_history"), "无"));
        m.put("status", intVal(r.get("status"), 1));
        return m;
    }

    // ==================== 4. 科室结果录入（刷体检号） ====================

    /**
     * 刷体检号：从 pe_exam_order / pe_person 带出真实人员信息；
     * 同时带出本次订单的组合项目（item_type=2），供前端按科室分组展示。
     * 体检号命中多个订单时取注册时间最新的一条。表未就绪时回落演示数据。
     */
    @GetMapping("/dept-result/scan")
    @Operation(summary = "刷体检号：带出人员信息、科室与本次组合项目")
    public R<Map<String, Object>> deptResultScan(jakarta.servlet.http.HttpServletRequest httpRequest) {
        // 兼容旧前端 / 直接调用：参数名 visitNo / no / visitno 均可；
        // 编译未保留形参名时按形参名绑定会失败，故从 request 参数表按名取值兜底。
        String code = firstNonBlank(httpRequest.getParameter("visitNo"),
                httpRequest.getParameter("no"), httpRequest.getParameter("visitno"),
                httpRequest.getParameter("VisitNo"), httpRequest.getParameter("NO"));
        Map<String, Object> person = new LinkedHashMap<>();
        List<Map<String, Object>> combos = new ArrayList<>();
        boolean found = false;
        // 复查轮次：不传按该体检号当前轮次；round>1 时组合取自该轮复查复制结果（体检号不变）
        String roundParam = firstNonBlank(httpRequest.getParameter("round"), httpRequest.getParameter("roundNo"));
        int round = 1;
        if (!code.isBlank()) {
            round = roundParam.isBlank() ? reexamSupport.currentRound(code) : Math.max(1, intVal(roundParam, 1));
        }
        if (!code.isBlank()) {
            try {
                // 同一体检号可能存在历史订单，取最新一条
                List<Map<String, Object>> ords = jdbc.queryForList(
                        "SELECT o.*, p.name AS p_name, p.sex_flag, p.id_card_no, p.age, p.phone, "
                                + "p.dept_name AS p_dept, p.unit_id, p.exam_date, p.archive_no, "
                                + "IFNULL(oa.name, p.unit_id) AS org_name, "
                                + "p.idcard_photo, p.site_photo, "
                                + "IFNULL(p.person_status,'10') AS p_status, IFNULL(sd.status_color,'#86909C') AS status_color, "
                                + "IFNULL(sd.status_name,'登记') AS status_name "
                                + "FROM pe_exam_order o LEFT JOIN pe_person p ON p.person_id=o.person_id "
                                + "LEFT JOIN organization_archives oa ON oa.organization_archives_id=p.unit_id "
                                + "LEFT JOIN pe_person_status_dict sd ON sd.status_code=IFNULL(p.person_status,'10') "
                                + "WHERE o.pe_no=? ORDER BY o.register_time DESC, o.order_id DESC LIMIT 1", code);
                if (!ords.isEmpty()) {
                    Map<String, Object> o = ords.get(0);
                    person.put("visitNo", str(o.get("pe_no"), code));
                    person.put("name", str(o.get("p_name"), ""));
                    person.put("personStatus", str(o.get("p_status"), "10"));
                    person.put("statusName", str(o.get("status_name"), "登记"));
                    person.put("statusColor", str(o.get("status_color"), "#86909C"));
                    String sex = str(o.get("sex_flag"), "");
                    person.put("gender", "1".equals(sex) ? "男" : "2".equals(sex) ? "女" : str(sex, "-"));
                    person.put("age", o.get("age"));
                    person.put("idCard", str(o.get("id_card_no"), ""));
                    person.put("phone", str(o.get("phone"), ""));
                    person.put("archiveNo", str(o.get("archive_no"), str(o.get("pe_no"), "")));
                    person.put("packageName", str(o.get("package_name"), ""));
                    person.put("companyName", str(o.get("org_name"), str(o.get("unit_id"), "个人")));
                    person.put("examType", str(o.get("physical_type_flag"), "HEALTH"));
                    person.put("campusId", str(o.get("hospital_area_flag"), "0"));
                    person.put("examDate", str(o.get("exam_date"), ""));
                    person.put("deptName", str(o.get("p_dept"), ""));
                    person.put("orderId", o.get("order_id"));
                    // 证件照与现场拍照：优先取 pe_person，回落 pe_person_photo（按证件号 / 体检号）
                    String idPhoto = str(o.get("idcard_photo"), "");
                    String sitePhoto = str(o.get("site_photo"), "");
                    if (idPhoto.isEmpty() || sitePhoto.isEmpty()) {
                        try {
                            String card = person.get("idCard").toString();
                            List<Map<String, Object>> phs = jdbc.queryForList(
                                    "SELECT idcard_photo, site_photo FROM pe_person_photo WHERE id_card_no=? OR pe_no=? LIMIT 1", card, code);
                            if (!phs.isEmpty()) {
                                if (idPhoto.isEmpty()) idPhoto = str(phs.get(0).get("idcard_photo"), "");
                                if (sitePhoto.isEmpty()) sitePhoto = str(phs.get(0).get("site_photo"), "");
                            }
                        } catch (Exception ignore) { /* 照片表未就绪时忽略 */ }
                    }
                    person.put("idcardPhoto", idPhoto);
                    person.put("sitePhoto", sitePhoto);
                    found = true;

                    if (round > 1) {
                        // 复查轮次：组合项目取自该轮复制结果（建复查批次时按上一轮带原值快照复制）
                        for (Map<String, Object> c : jdbc.queryForList(
                                "SELECT id, combo_code, combo_name, dept_name, exam_status FROM pe_dept_combo"
                                        + " WHERE visit_no=? AND IFNULL(round_no,1)=? AND IFNULL(is_deleted,0)=0"
                                        + " ORDER BY dept_name, id", code, round)) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("itemId", c.get("id"));
                            String rawCode = str(c.get("combo_code"), "");
                            m.put("comboCode", comboCodeSupport.resolve(rawCode));
                            m.put("comboCodeRaw", rawCode);
                            m.put("comboName", str(c.get("combo_name"), ""));
                            String d = str(c.get("dept_name"), "");
                            m.put("deptName", d.isEmpty() ? "未指定科室" : d);
                            String st = normalizeComboStatus(str(c.get("exam_status"), "0"));
                            m.put("status", st);
                            m.put("statusName", comboStatusName(st));
                            m.put("roundNo", round);
                            combos.add(m);
                        }
                    } else {
                    // 本次订单的组合项目（item_type=2），排除套餐(1）
                    // 按「科室排序号 + 组合项目排序号」升序：科室下拉与组合项目表均随此顺序，前端默认选中第一项
                    long orderId = ((Number) o.get("order_id")).longValue();
                    for (Map<String, Object> it : jdbc.queryForList(
                            "SELECT it.item_id, it.source_id, it.name_snapshot, it.dept_name_snapshot, it.exec_status,"
                                    + " c.exec_dept_name "
                                    + "FROM pe_order_item it "
                                    // 组合主数据关联兼容两种快照写法：标准编码 ZH000033，或登记通道写入的 pe_combo.id
                                    + "LEFT JOIN pe_combo c ON c.combo_code=it.source_id "
                                    + "   OR (it.source_id REGEXP '^[0-9]+$' AND c.id=CAST(it.source_id AS UNSIGNED)) "
                                    + "LEFT JOIN pe_exam_dept d ON d.dept_name=it.dept_name_snapshot "
                                    + "WHERE it.order_id=? AND it.item_type='2' AND it.discard_flag=0 "
                                    + "ORDER BY IFNULL(d.sort_no,9999), IFNULL(c.sort_no,9999), it.item_id", orderId)) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("itemId", it.get("item_id"));
                        String rawCode = str(it.get("source_id"), "");
                        m.put("comboCode", comboCodeSupport.resolve(rawCode));
                        m.put("comboCodeRaw", rawCode);
                        m.put("comboName", str(it.get("name_snapshot"), ""));
                        // 科室兜底：快照为空时回退组合主数据 exec_dept_name，避免落进「未指定科室」后按科室筛不出来
                        String deptName = str(it.get("dept_name_snapshot"), "").trim();
                        if (deptName.isEmpty()) deptName = str(it.get("exec_dept_name"), "").trim();
                        if (deptName.isEmpty()) deptName = "未指定科室";
                        m.put("deptName", deptName);
                        String st = normalizeComboStatus(str(it.get("exec_status"), "0"));
                        m.put("status", st);
                        m.put("statusName", comboStatusName(st));
                        combos.add(m);
                    }
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[DEPT-RESULT] 读取订单失败: {} | {}", e.getMessage(), code);
            }
        }
        if (!found) {
            // BUG-002：未知体检号一律报错，禁止返回演示人员“张伟”，避免把结果写到他人名下。
            // 空号与未命中都返回业务错误，前端据此提示并清空界面，不得进入录入态。
            return R.fail("10002", code.isBlank()
                    ? "请先扫描或输入体检号"
                    : "未找到体检号 " + code + " 对应的体检记录，请核对后重试");
        }

        // 科室下拉：从本次组合项目去重（保证选择后一定有数据）
        List<Map<String, Object>> depts = new ArrayList<>();
        java.util.Set<String> deptSet = new java.util.LinkedHashSet<>();
        for (Map<String, Object> c : combos) deptSet.add(str(c.get("deptName"), "未指定科室"));
        for (String d : deptSet) depts.add(map("value", d, "label", d));
        if (depts.isEmpty()) for (String name : List.of("检验科", "影像科", "内科")) depts.add(map("value", name, "label", name));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", found);
        out.put("person", person);
        out.put("depts", depts);
        out.put("combos", combos);
        out.put("round", round);
        if (!code.isBlank()) {
            out.put("currentRound", reexamSupport.currentRound(code));
            out.put("rounds", reexamSupport.rounds(code));
        }
        out.put("items", List.of()); // 兼容旧前端字段
        return R.ok(out);
    }

    /** 选中组合项目 -> 其下挂体检项目（含正常结果 default_result）。 */
    @GetMapping("/dept-result/combo-items")
    @Operation(summary = "组合项目下的体检项目列表")
    public R<List<Map<String, Object>>> deptResultComboItems(@RequestParam(required = false) String comboCode) {
        List<Map<String, Object>> out = new ArrayList<>();
        // 组合标识归一：历史上 source_id 可能写的是 pe_combo.id（如 33），明细表只认 ZH000033
        List<String> codeList = comboCodeSupport.candidates(comboCode);
        String code = codeList.isEmpty() ? "" : codeList.get(codeList.size() - 1);
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT i.item_code, i.item_name, i.default_result, i.result_type, i.ref_range, i.unit, "
                            + "i.exec_dept_name, i.sex_flag, ci.qty, ci.sort_no "
                            + "FROM pe_combo_item ci JOIN pe_exam_item i ON i.item_code=ci.item_code "
                            + "WHERE ci.combo_code=? ORDER BY ci.sort_no, ci.id", code)) {
                out.add(map("itemCode", str(r.get("item_code"), ""),
                        "itemName", str(r.get("item_name"), ""),
                        "defaultResult", str(r.get("default_result"), ""),
                        "resultType", str(r.get("result_type"), ""),
                        "refRange", str(r.get("ref_range"), ""),
                        "unit", str(r.get("unit"), ""),
                        "deptName", str(r.get("exec_dept_name"), ""),
                        "sexFlag", str(r.get("sex_flag"), ""),
                        "qty", r.get("qty")));
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 读取组合项目明细失败: {}", e.getMessage());
        }
        return R.ok(out);
    }

    /** 结果模板检索：按项目编码 + 关键字，返回项目专有模板 + 通用模板，可按名称/拼音过滤。 */
    @GetMapping("/dept-result/templates")
    @Operation(summary = "结果模板检索（名称/拼音，可多选）")
    public R<List<Map<String, Object>>> deptResultTemplates(@RequestParam(required = false) String itemCode,
                                                              @RequestParam(required = false, defaultValue = "") String keyword) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            StringBuilder sql = new StringBuilder("SELECT template_code, item_code, item_name, template_text, "
                    + "pinyin_code, dept_name, positive_flag FROM dept_result_template WHERE status_flag=1 "
                    + "AND (item_code IS NULL OR item_code=? ) ");
            List<Object> args = new ArrayList<>();
            args.add(str(itemCode, ""));
            String k = str(keyword, "").trim();
            if (!k.isEmpty()) {
                sql.append(" AND (template_text LIKE ? OR pinyin_code LIKE ?) ");
                args.add("%" + k + "%"); args.add("%" + k.toLowerCase() + "%");
            }
            sql.append(" ORDER BY (item_code IS NULL) ASC, sort_no, id LIMIT 50");
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                out.add(map("templateCode", str(r.get("template_code"), ""),
                        "itemCode", str(r.get("item_code"), ""),
                        "itemName", str(r.get("item_name"), ""),
                        "templateText", str(r.get("template_text"), ""),
                        "pinyinCode", str(r.get("pinyin_code"), ""),
                        "deptName", str(r.get("dept_name"), ""),
                        "positiveFlag", str(r.get("positive_flag"), "正常")));
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 读取结果模板失败: {}", e.getMessage());
        }
        // 表未就绪时给兜底模板
        if (out.isEmpty()) {
            String[][] def = {{"未见明显异常", "正常"}, {"正常", "正常"}, {"阴性", "正常"}, {"轻度异常", "A"}, {"中度异常", "B"}};
            for (String[] d : def) out.add(map("templateCode", "", "templateText", d[0], "positiveFlag", d[1]));
        }
        return R.ok(out);
    }

    @PostMapping("/dept-result/save")
    @Operation(summary = "保存科室结果录入")
    public R<Map<String, Object>> deptResultSave(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "");
        String dept = str(body.get("deptName"), "");
        String comboCode = str(body.get("comboCode"), "");
        String comboName = str(body.get("comboName"), "");
        List<Map<String, Object>> rows = maps(body.get("items"));
        if (visitNo.isBlank()) return R.fail(BizCode.PARAM_ERROR, "请先刷体检号");
        if (rows.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "没有可保存的结果");
        String operator = str(body.get("userName"), str(body.get("userId"), "admin"));
        // 复查轮次：不传按当前轮次；round>1 时同步把结构化结果写进 pe_dept_combo_item（带变化判定），
        // 供复查报告对照与总检汇总使用，dept_result_record 仍保留为录入流水。
        final int round = Math.max(1, intVal(body.get("round"), reexamSupport.currentRound(visitNo)));
        int saved = 0;
        for (Map<String, Object> r : rows) {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", String.valueOf(ID_BASE + store.nextId()));
            record.put("visitNo", visitNo);
            record.put("deptName", str(r.get("deptName"), dept));
            record.put("itemCode", str(r.get("itemCode"), ""));
            record.put("itemName", str(r.get("itemName"), ""));
            record.put("rawText", str(r.get("rawText"), ""));
            record.put("unit", str(r.get("unit"), ""));
            record.put("refRange", str(r.get("refRange"), ""));
            record.put("abnormal", str(r.get("abnormal"), "正常"));
            record.put("positiveFlag", str(r.get("positiveFlag"), str(r.get("abnormal"), "正常")));
            record.put("deptSummary", str(r.get("deptSummary"), "是"));
            record.put("templateCode", str(r.get("templateCode"), ""));
            record.put("comboName", str(r.get("comboName"), ""));
            record.put("operator", operator);
            record.put("createdAt", now());
            try {
                jdbc.update("INSERT INTO dept_result_record "
                                + "(id,visit_no,dept_name,item_code,item_name,combo_name,raw_text,unit,ref_range,abnormal,"
                                + "positive_flag,dept_summary,template_code,operator,created_at) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        Long.parseLong(str(record.get("id"), "0")), visitNo, record.get("deptName"),
                        record.get("itemCode"), record.get("itemName"), record.get("comboName"),
                        record.get("rawText"), record.get("unit"), record.get("refRange"), record.get("abnormal"),
                        record.get("positiveFlag"), record.get("deptSummary"), record.get("templateCode"),
                        operator, now());
                saved++;
            } catch (Exception e) {
                // 兼容旧表结构（无新列）：降级为原字段写入
                try {
                    jdbc.update("INSERT INTO dept_result_record "
                                    + "(id,visit_no,dept_name,item_code,item_name,raw_text,unit,ref_range,abnormal,operator,created_at) "
                                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                            Long.parseLong(str(record.get("id"), "0")), visitNo, record.get("deptName"),
                            record.get("itemCode"), record.get("itemName"), record.get("rawText"),
                            record.get("unit"), record.get("refRange"), record.get("abnormal"), operator, now());
                    saved++;
                } catch (Exception ignored2) { /* 表未就绪：内存态仍保存 */ }
            }
            // 轮次回写 + 复查结构化结果同步（幂等，失败不影响录入流水）
            try {
                jdbc.update("UPDATE dept_result_record SET round_no=? WHERE id=?",
                        round, Long.parseLong(str(record.get("id"), "0")));
            } catch (Exception ignore) { }
            if (round > 1) {
                try {
                    String itemCode = str(r.get("itemCode"), "");
                    String raw = str(r.get("rawText"), "");
                    List<Map<String, Object>> origin = jdbc.queryForList(
                            "SELECT IFNULL(origin_value,'') ov, IFNULL(origin_hint,'') oh, IFNULL(origin_ref,'') oref"
                                    + " FROM pe_dept_combo_item WHERE visit_no=? AND IFNULL(round_no,1)=? AND item_code=? LIMIT 1",
                            visitNo, round, itemCode);
                    String flag = origin.isEmpty() ? null : reexamSupport.changeFlag(raw,
                            str(r.get("abnormal"), ""), str(origin.get(0).get("ov"), ""), str(origin.get(0).get("oh"), ""),
                            str(origin.get(0).get("oref"), ""), str(r.get("refRange"), ""));
                    jdbc.update("UPDATE pe_dept_combo_item SET result_value=?, hint_level=?, change_flag=?"
                                    + " WHERE visit_no=? AND IFNULL(round_no,1)=? AND item_code=?",
                            raw, str(r.get("abnormal"), ""), flag, visitNo, round, itemCode);
                } catch (Exception ignore) { }
            }
            store.deptResults.computeIfAbsent(visitNo, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(record);
        }
        // 保存结果后自动把当前组合项目标记为「已检」
        String comboStatus = "0";
        try {
            Long orderId = latestOrderId(visitNo);
            if (orderId != null && (!comboCode.isEmpty() || !comboName.isEmpty())) {
                int n = 0;
                if (!comboCode.isEmpty()) {
                    n = jdbc.update("UPDATE pe_order_item SET exec_status='1' WHERE order_id=? AND item_type='2' "
                            + "AND discard_flag=0 AND source_id=?", orderId, comboCode);
                }
                if (n == 0 && !comboName.isEmpty()) {
                    n = jdbc.update("UPDATE pe_order_item SET exec_status='1' WHERE order_id=? AND item_type='2' "
                            + "AND discard_flag=0 AND name_snapshot=?", orderId, comboName);
                }
                if (n > 0) {
                    comboStatus = "1";
                    // 首个项目从未检变为已检时，回填当天日期为体检日期（幂等）
                    examDateService.ensureToday(visitNo);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 更新组合项目状态失败: {}", e.getMessage());
        }
        log(body, "dept-result", "dept.result.save", "保存科室结果：" + dept + "，" + rows.size() + " 项，体检号 " + visitNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", saved);
        out.put("total", rows.size());
        out.put("visitNo", visitNo);
        out.put("deptName", dept);
        out.put("comboStatus", comboStatus);
        out.put("comboStatusName", comboStatusName(comboStatus));
        return R.ok(out);
    }

    /**
     * 检项结果面板：按体检号返回该客户最新订单的全部体检项目（含科室/单位/参考区间），
     * 并带出已录入结果（rawText/判定/阳性等级）；未录入的项目 rawText 为空、entered=false。
     */
    @GetMapping("/dept-result/visit-items")
    @Operation(summary = "检项结果：按体检号列出全部项目与录入状态")
    public R<List<Map<String, Object>>> deptResultVisitItems(@RequestParam(required = false) String visitNo,
                                                             @RequestParam(required = false) String round) {
        List<Map<String, Object>> out = new ArrayList<>();
        String no = str(visitNo, "").trim();
        if (no.isEmpty()) return R.ok(out);
        // 复查轮次：round>1 时项目清单取自该轮 to pe_dept_combo_item（只含本次复查项目，未查项也列出）
        int rn = round == null || round.isBlank() ? reexamSupport.currentRound(no) : Math.max(1, intVal(round, 1));
        if (rn > 1) {
            try {
                for (Map<String, Object> r : jdbc.queryForList(
                        "SELECT i.item_code, i.item_name, i.dept_name, i.unit, i.ref_range, IFNULL(i.result_value,'') rv,"
                                + " IFNULL(i.hint_level,'') hl, IFNULL(i.change_flag,'') cf,"
                                + " IFNULL(i.origin_value,'') ov, IFNULL(i.origin_ref,'') oref"
                                + " FROM pe_dept_combo_item i JOIN pe_dept_combo c ON c.id=i.combo_id"
                                + " WHERE c.visit_no=? AND IFNULL(c.round_no,1)=? AND IFNULL(c.is_deleted,0)=0"
                                + " ORDER BY i.dept_name, i.sort_no, i.id", no, rn)) {
                    String raw = str(r.get("rv"), "");
                    out.add(map("itemCode", str(r.get("item_code"), ""),
                            "itemName", str(r.get("item_name"), ""),
                            "deptName", str(r.get("dept_name"), ""),
                            "unit", str(r.get("unit"), ""),
                            "refRange", str(r.get("ref_range"), ""),
                            "rawText", raw,
                            "abnormal", str(r.get("hl"), ""),
                            "positiveFlag", str(r.get("hl"), ""),
                            "level", str(r.get("hl"), ""),
                            "changeFlag", str(r.get("cf"), ""),
                            "originValue", str(r.get("ov"), ""),
                            "originRef", str(r.get("oref"), ""),
                            "entered", !raw.isEmpty(),
                            "round", rn,
                            "createdAt", ""));
                }
            } catch (Exception e) {
                LOGGER.warn("[DEPT-RESULT] 读取复查轮次项目失败: {}", e.getMessage());
            }
            return R.ok(out);
        }
        try {
            String sql = "SELECT i.item_code, i.item_name, i.exec_dept_name, i.unit, i.ref_range, "
                    + "r.raw_text, r.abnormal, r.positive_flag, r.created_at "
                    + "FROM pe_order_item it "
                    + "JOIN pe_exam_order o ON o.order_id=it.order_id "
                    + "JOIN pe_combo_item ci ON ci.combo_code=it.source_id "
                    + "   OR (it.source_id REGEXP '^[0-9]+$' AND ci.combo_code=("
                    + "        SELECT pc2.combo_code FROM pe_combo pc2 WHERE pc2.id=CAST(it.source_id AS UNSIGNED) LIMIT 1)) "
                    + "JOIN pe_exam_item i ON i.item_code=ci.item_code "
                    + "LEFT JOIN dept_result_record r ON r.visit_no=o.pe_no AND r.item_code=i.item_code "
                    + "  AND r.created_at=(SELECT MAX(created_at) FROM dept_result_record "
                    + "                   WHERE visit_no=o.pe_no AND item_code=i.item_code) "
                    + "WHERE o.order_id=(SELECT order_id FROM pe_exam_order WHERE pe_no=? "
                    + "  ORDER BY register_time DESC, order_id DESC LIMIT 1) "
                    + "  AND it.item_type='2' AND it.discard_flag=0 "
                    + "ORDER BY i.exec_dept_name, ci.sort_no, i.item_code";
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Map<String, Object> r : jdbc.queryForList(sql, no)) {
                String code = str(r.get("item_code"), "");
                if (!seen.add(code)) continue; // 同一项目在多组合重复出现，去重
                String raw = str(r.get("raw_text"), "");
                Map<String, Object> m = map(
                        "itemCode", code,
                        "itemName", str(r.get("item_name"), ""),
                        "deptName", str(r.get("exec_dept_name"), ""),
                        "unit", str(r.get("unit"), ""),
                        "refRange", str(r.get("ref_range"), ""),
                        "rawText", raw,
                        "abnormal", str(r.get("abnormal"), ""),
                        "positiveFlag", str(r.get("positive_flag"), ""),
                        "level", str(r.get("positive_flag"), ""),
                        "entered", !raw.isEmpty(),
                        "createdAt", str(r.get("created_at"), ""));
                out.add(m);
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 读取体检号项目失败: {}", e.getMessage());
        }
        return R.ok(out);
    }

    @GetMapping("/dept-result/list")
    @Operation(summary = "查询某体检号已录入的科室结果")
    public R<List<Map<String, Object>>> deptResultList(@RequestParam(required = false) String visitNo,
                                                       @RequestParam(required = false) String round) {
        List<Map<String, Object>> out = new ArrayList<>();
        int rn = round == null || round.isBlank() ? 0 : Math.max(0, intVal(round, 0));
        try {
            String sql = rn > 0
                    ? "SELECT * FROM dept_result_record WHERE visit_no=? AND IFNULL(round_no,1)=? ORDER BY created_at DESC"
                    : "SELECT * FROM dept_result_record WHERE visit_no=? ORDER BY created_at DESC";
            Object[] args = rn > 0 ? new Object[]{str(visitNo, ""), rn} : new Object[]{str(visitNo, "")};
            for (Map<String, Object> r : jdbc.queryForList(sql, args)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("visitNo", str(r.get("visit_no"), ""));
                m.put("deptName", str(r.get("dept_name"), ""));
                m.put("itemName", str(r.get("item_name"), ""));
                m.put("comboName", str(r.get("combo_name"), ""));
                m.put("rawText", str(r.get("raw_text"), ""));
                m.put("abnormal", str(r.get("abnormal"), ""));
                m.put("positiveFlag", str(r.get("positive_flag"), str(r.get("abnormal"), "正常")));
                m.put("deptSummary", str(r.get("dept_summary"), "是"));
                m.put("templateCode", str(r.get("template_code"), ""));
                m.put("createdAt", str(r.get("created_at"), ""));
                out.add(m);
            }
        } catch (Exception ignored) {
            // 表未就绪：回落内存态
        }
        if (out.isEmpty()) out.addAll(store.deptResults.getOrDefault(str(visitNo, ""), List.of()));
        return R.ok(out);
    }

    /** 修改组合项目状态：0 未检 / 1 已检 / 2 弃检。 */
    @PostMapping("/dept-result/combo-status")
    @Operation(summary = "修改组合项目状态（未检/已检/弃检）")
    public R<Map<String, Object>> deptResultComboStatus(@RequestBody Map<String, Object> body) {
        String visitNo = str(body.get("visitNo"), "").trim();
        String comboCode = str(body.get("comboCode"), "").trim();
        String comboName = str(body.get("comboName"), "").trim();
        String status = normalizeComboStatus(str(body.get("status"), "0"));
        if (visitNo.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先刷体检号");
        if (comboCode.isEmpty() && comboName.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少组合项目");
        int updated = 0;
        try {
            Long orderId = latestOrderId(visitNo);
            if (orderId == null) return R.fail(BizCode.PARAM_NOT_FOUND, "未找到体检号对应订单：" + visitNo);
            if (!comboCode.isEmpty()) {
                updated = jdbc.update("UPDATE pe_order_item SET exec_status=? WHERE order_id=? AND item_type='2' "
                        + "AND discard_flag=0 AND source_id=?", status, orderId, comboCode);
            }
            if (updated == 0 && !comboName.isEmpty()) {
                updated = jdbc.update("UPDATE pe_order_item SET exec_status=? WHERE order_id=? AND item_type='2' "
                        + "AND discard_flag=0 AND name_snapshot=?", status, orderId, comboName);
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 修改组合项目状态失败: {}", e.getMessage());
            return R.fail(BizCode.BIZ_ERROR, "状态修改失败：" + e.getMessage());
        }
        log(body, "dept-result", "dept.result.combo.status",
                "体检号 " + visitNo + " 组合项目 " + (comboName.isEmpty() ? comboCode : comboName) + " 状态改为 " + comboStatusName(status));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("status", status);
        out.put("statusName", comboStatusName(status));
        return R.ok(out);
    }

    /**
     * 科室人员抽屉：按科室统计未检人员与已检人员。
     * 组合项目状态取 pe_order_item.exec_status：0/null 未检、1 已检、2 弃检；
     * 人员在该科室下只要还有未检组合项目即归入「未检人员」，全部已检或弃检归入「已检人员」。
     */
    @GetMapping("/dept-result/dept-persons")
    @Operation(summary = "科室未检/已检人员列表（右侧抽屉）")
    public R<Map<String, Object>> deptResultDeptPersons(@RequestParam(required = false) String deptName) {
        String dept = str(deptName, "").trim();
        List<Map<String, Object>> unexamined = new ArrayList<>();
        List<Map<String, Object>> examined = new ArrayList<>();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT o.order_id, o.pe_no, p.name, p.sex_flag, p.age, p.phone, o.register_time, o.package_name, "
                            + "IFNULL(p.person_status,'10') AS person_status, IFNULL(d.status_color,'#86909C') AS status_color, "
                            + "IFNULL(d.status_name,'登记') AS status_name, "
                            + "oi.source_id AS combo_code, oi.name_snapshot AS combo_name, oi.dept_name_snapshot AS dept_name, "
                            + "oi.exec_status, oi.item_id "
                            + "FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id=oi.order_id "
                            + "LEFT JOIN pe_person p ON CAST(p.person_id AS CHAR)=CAST(o.person_id AS CHAR) "
                            + "LEFT JOIN pe_person_status_dict d ON d.status_code=IFNULL(p.person_status,'10') "
                            + "WHERE oi.item_type='2' AND oi.discard_flag=0 "
                            + "AND o.order_id=(SELECT o2.order_id FROM pe_exam_order o2 WHERE o2.pe_no=o.pe_no "
                            + "ORDER BY o2.register_time DESC, o2.order_id DESC LIMIT 1) ");
            List<Object> args = new ArrayList<>();
            if (!dept.isEmpty()) { sql.append(" AND IFNULL(oi.dept_name_snapshot,'')=? "); args.add(dept); }
            sql.append(" ORDER BY o.register_time DESC, o.order_id DESC, oi.item_id ASC");
            Map<String, Map<String, Object>> grouped = new LinkedHashMap<>();
            for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
                String peNo = str(r.get("pe_no"), "");
                if (peNo.isEmpty()) continue;
                Map<String, Object> p = grouped.get(peNo);
                if (p == null) {
                    p = new LinkedHashMap<>();
                    p.put("visitNo", peNo);
                    p.put("name", str(r.get("name"), ""));
                    String sex = str(r.get("sex_flag"), "");
                    p.put("gender", "1".equals(sex) ? "男" : "2".equals(sex) ? "女" : "");
                    p.put("age", r.get("age"));
                    p.put("phone", str(r.get("phone"), ""));
                    p.put("personStatus", str(r.get("person_status"), "10"));
                    p.put("statusName", str(r.get("status_name"), "登记"));
                    p.put("statusColor", str(r.get("status_color"), "#86909C"));
                    p.put("packageName", str(r.get("package_name"), ""));
                    p.put("registerTime", str(r.get("register_time"), ""));
                    p.put("combos", new ArrayList<Map<String, Object>>());
                    grouped.put(peNo, p);
                }
                String st = normalizeComboStatus(str(r.get("exec_status"), "0"));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> cs = (List<Map<String, Object>>) p.get("combos");
                cs.add(map("comboCode", str(r.get("combo_code"), ""), "comboName", str(r.get("combo_name"), ""),
                        "deptName", str(r.get("dept_name"), ""), "status", st, "statusName", comboStatusName(st)));
            }
            for (Map<String, Object> p : grouped.values()) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> cs = (List<Map<String, Object>>) p.get("combos");
                long pending = cs.stream().filter(c -> "0".equals(c.get("status"))).count();
                long abandoned = cs.stream().filter(c -> "2".equals(c.get("status"))).count();
                long done = cs.size() - pending - abandoned;
                p.put("pendingCount", pending);
                p.put("doneCount", done);
                p.put("abandonedCount", abandoned);
                p.put("comboSummary", cs.stream().map(c -> str(c.get("comboName"), "")).collect(Collectors.joining("、")));
                p.put("pendingCombos", cs.stream().filter(c -> "0".equals(c.get("status"))).map(c -> str(c.get("comboName"), "")).collect(Collectors.joining("、")));
                p.put("doneCombos", cs.stream().filter(c -> !"0".equals(c.get("status"))).map(c -> str(c.get("comboName"), "")).collect(Collectors.joining("、")));
                if (pending > 0) unexamined.add(p); else examined.add(p);
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 读取科室人员失败: {}", e.getMessage());
        }
        List<String> allDepts = new ArrayList<>();
        try {
            allDepts = jdbc.queryForList(
                    "SELECT DISTINCT dept_name_snapshot FROM pe_order_item WHERE item_type='2' "
                            + "AND IFNULL(discard_flag,0)=0 AND IFNULL(dept_name_snapshot,'')<>'' ORDER BY dept_name_snapshot",
                    String.class);
        } catch (Exception ignored) { /* 表未就绪 */ }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deptName", dept);
        out.put("depts", allDepts);
        out.put("unexamined", unexamined);
        out.put("examined", examined);
        return R.ok(out);
    }

    /** 读取科室小结与诊断建议（按体检号 + 科室 + 组合项目）。 */
    @GetMapping("/dept-result/summary")
    @Operation(summary = "读取科室小结与诊断建议")
    public R<Map<String, Object>> deptResultSummary(@RequestParam(required = false) String visitNo,
                                                    @RequestParam(required = false) String deptName,
                                                    @RequestParam(required = false) String comboName) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summaryText", "");
        out.put("adviceList", new ArrayList<Map<String, Object>>());
        String no = str(visitNo, "").trim();
        if (no.isEmpty()) return R.ok(out);
        try {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT summary_text, advice_json FROM dept_result_summary "
                            + "WHERE visit_no=? AND IFNULL(dept_name,'')=? AND IFNULL(combo_name,'')=? ORDER BY id DESC LIMIT 1",
                    no, str(deptName, ""), str(comboName, ""));
            if (!rs.isEmpty()) {
                out.put("summaryText", str(rs.get(0).get("summary_text"), ""));
                String json = str(rs.get(0).get("advice_json"), "");
                if (!json.isBlank()) {
                    try {
                        Object parsed = MAPPER.readValue(json, List.class);
                        if (parsed instanceof List) out.put("adviceList", parsed);
                    } catch (Exception ignored) { /* 非法 JSON 时返回空表 */ }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 读取科室小结失败: {}", e.getMessage());
        }
        return R.ok(out);
    }

    /** 保存科室小结与诊断建议（同一体检号 + 科室 + 组合项目仅保留最新一条）。 */
    @PostMapping("/dept-result/summary/save")
    @Operation(summary = "保存科室小结与诊断建议")
    public R<Map<String, Object>> deptResultSummarySave(@RequestBody Map<String, Object> body) {
        String no = str(body.get("visitNo"), "").trim();
        if (no.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请先刷体检号");
        String dept = str(body.get("deptName"), "");
        String comboName = str(body.get("comboName"), "");
        String comboCode = str(body.get("comboCode"), "");
        String summaryText = str(body.get("summaryText"), "");
        List<Map<String, Object>> advices = maps(body.get("adviceList"));
        List<Map<String, Object>> cleaned = new ArrayList<>();
        for (Map<String, Object> a : advices) {
            String content = str(a.get("content"), str(a.get("advice"), "")).trim();
            if (content.isEmpty()) continue;
            Map<String, Object> item = map("content", content);
            String diagCode = str(a.get("diagCode"), "").trim();
            String diagName = str(a.get("diagName"), "").trim();
            if (!diagCode.isEmpty()) item.put("diagCode", diagCode);
            if (!diagName.isEmpty()) item.put("diagName", diagName);
            cleaned.add(item);
        }
        String json;
        try { json = MAPPER.writeValueAsString(cleaned); } catch (Exception e) { json = "[]"; }
        String operator = str(body.get("userName"), str(body.get("userId"), "admin"));
        try {
            List<Long> ids = jdbc.queryForList(
                    "SELECT id FROM dept_result_summary WHERE visit_no=? AND IFNULL(dept_name,'')=? AND IFNULL(combo_name,'')=? "
                            + "ORDER BY id DESC LIMIT 1", Long.class, no, dept, comboName);
            if (ids.isEmpty()) {
                jdbc.update("INSERT INTO dept_result_summary (visit_no, dept_name, combo_name, combo_code, summary_text, "
                                + "advice_json, operator, created_at, updated_at) VALUES (?,?,?,?,?,?,?,NOW(),NOW())",
                        no, dept, comboName, comboCode, summaryText, json, operator);
            } else {
                jdbc.update("UPDATE dept_result_summary SET summary_text=?, advice_json=?, combo_code=?, operator=?, "
                                + "updated_at=NOW() WHERE id=?", summaryText, json, comboCode, operator, ids.get(0));
            }
        } catch (Exception e) {
            LOGGER.warn("[DEPT-RESULT] 保存科室小结失败: {}", e.getMessage());
            return R.fail(BizCode.BIZ_ERROR, "科室小结保存失败：" + e.getMessage());
        }
        log(body, "dept-result", "dept.result.summary.save", "保存科室小结与诊断建议：" + dept + "/" + comboName + "，" + cleaned.size() + " 条建议");
        return R.ok(map("saved", true, "adviceCount", cleaned.size()));
    }

    /** 最新订单ID（按体检号）。 */
    private Long latestOrderId(String visitNo) {
        try {
            List<Long> ids = jdbc.queryForList(
                    "SELECT order_id FROM pe_exam_order WHERE pe_no=? ORDER BY register_time DESC, order_id DESC LIMIT 1",
                    Long.class, visitNo);
            return ids.isEmpty() ? null : ids.get(0);
        } catch (Exception e) { return null; }
    }

    /** 组合项目状态归一：0 未检（含空）、1 已检、2 弃检。 */
    private static String normalizeComboStatus(String v) {
        if ("1".equals(v)) return "1";
        if ("2".equals(v)) return "2";
        return "0";
    }

    private static String comboStatusName(String v) {
        return switch (normalizeComboStatus(v)) {
            case "1" -> "已检";
            case "2" -> "弃检";
            default -> "未检";
        };
    }

    // ==================== 内部工具 ====================

    private static String normalizeType(String t) {
        if (t == null) return "GUIDE";
        String v = t.trim().toUpperCase();
        if ("BARCODE".equals(v) || "条码单".equals(t) || "2".equals(v)) return "BARCODE";
        if ("SETTLEMENT".equals(v) || "结算单".equals(t) || "体检结算单".equals(t) || "10".equals(v)) return "SETTLEMENT";
        return "GUIDE";
    }

    private static String history(Object o) {
        String s = str(o, "无");
        return "有".equals(s) || "是".equals(s) || "1".equals(s) ? "有" : "无";
    }

    private static String yesNo(Object o, String dft) {
        String s = str(o, dft);
        return "是".equals(s) || "1".equals(s) || "true".equalsIgnoreCase(s) ? "是" : "否";
    }

    private void upsertMemory(List<Map<String, Object>> list, Map<String, Object> row) {
        list.removeIf(m -> str(row.get("id"), "").equals(str(m.get("id"), "")));
        list.add(row);
        list.sort(Comparator.comparingInt(m -> intVal(m.get("sortNo"), 0)));
    }

    private void log(Map<String, Object> body, String page, String button, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(store.nextId()));
        m.put("userId", str(body.get("userId"), "admin"));
        m.put("userName", str(body.get("userName"), "系统管理员"));
        m.put("jobNo", str(body.get("jobNo"), "A001"));
        m.put("module", "v3");
        m.put("pageCode", str(body.get("pageCode"), page));
        m.put("buttonCode", str(body.get("buttonCode"), button));
        m.put("action", action);
        m.put("requestUri", request.getRequestURI());
        m.put("ip", ip());
        m.put("resultCode", "0");
        m.put("traceId", UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        m.put("createdAt", now());
        store.operLogs.add(0, m);
    }

    private String ip() {
        String x = request.getHeader("X-Forwarded-For");
        return x == null || x.isBlank() ? request.getRemoteAddr() : x.split(",")[0].trim();
    }

    private static String now() {
        return LocalDateTime.now().format(FMT);
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    /** 取第一个非空（去空白）参数，全部为空时返回空串。 */
    private static String firstNonBlank(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    /** 有序键值对快捷构造。 */
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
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

    private static double dec(Object o, double d) {
        if (o == null) return d;
        if (o instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            return d;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object o) {
        if (!(o instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : list) {
            if (x instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        }
        return out;
    }
}
