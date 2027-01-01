package com.hms.admin.service.occ;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 职业健康直报（P2-4）：疑似职业病 / 职业禁忌证台账 + 卫健委上报包导出。
 *
 * <p>判定不猜词，走库里既有的两张关系表：</p>
 * <ul>
 *   <li>{@code pe_occ_factor_disease}：因素 → 病名（{@code disease_kind='sus'} 疑似职业病、
 *       {@code 'ban'} 职业禁忌证），共 376 条映射；</li>
 *   <li>{@code pe_occ_disease}：GBZ 职业病目录（{@code disease_type='2'}，77 条，其中 id 116~122
 *       是监护原则方法学条目，必须排除）与职业禁忌证目录（{@code disease_type='1'}，117 条）。</li>
 * </ul>
 *
 * <p>体检结论取 {@code general_check_diagnosis.diag_name}，与因素映射出的病名做核心词互含匹配：
 * 命中疑似目录 → 结论 1 疑似职业病；命中禁忌目录 → 结论 2 职业禁忌证。
 * 同一人同一病名只留一条（uk {@code pe_no + conclusion_type + disease_name}）。</p>
 *
 * <p>上报包：ZIP（CSV 台账 + manifest.json），CSV 带 UTF-8 BOM 便于 Excel 直接打开，
 * 每个包登记一行 {@code occ_report_batch} 并落盘留档，可重复下载。</p>
 *
 * @author hms
 */
@Service
public class OccReportService {

    private static final Logger log = LoggerFactory.getLogger(OccReportService.class);

    private static final DateTimeFormatter KEY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final JdbcTemplate jdbc;

    public OccReportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 看板与台账

    /** 看板：结论与状态分布、近 12 月趋势、因素与单位 Top、最近批次。 */
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> s = one("SELECT "
                + " COUNT(*) total,"
                + " SUM(CASE WHEN report_state=0 THEN 1 ELSE 0 END) pending,"
                + " SUM(CASE WHEN report_state=1 THEN 1 ELSE 0 END) reported,"
                + " SUM(CASE WHEN report_state=2 THEN 1 ELSE 0 END) returned,"
                + " SUM(CASE WHEN report_state=9 THEN 1 ELSE 0 END) voided,"
                + " SUM(CASE WHEN conclusion_type=1 AND report_state<>9 THEN 1 ELSE 0 END) suspected,"
                + " SUM(CASE WHEN conclusion_type=2 AND report_state<>9 THEN 1 ELSE 0 END) contra,"
                + " SUM(CASE WHEN report_state=1 AND report_time>=DATE_FORMAT(CURDATE(),'%Y-%m-01') THEN 1 ELSE 0 END) monthReported,"
                + " COUNT(DISTINCT CASE WHEN report_state<>9 THEN unit_id END) unitCount,"
                + " COUNT(DISTINCT CASE WHEN report_state<>9 THEN pe_no END) personCount"
                + " FROM occ_report");
        out.putAll(s);
        out.put("batchCount", intOf(one("SELECT COUNT(*) n FROM occ_report_batch WHERE status<>9").get("n")));
        out.put("lastBatch", one("SELECT batch_no batchNo,batch_date batchDate,report_count reportCount,"
                + " suspected_count suspected,contra_count contra,file_name fileName,created_at createdAt"
                + " FROM occ_report_batch WHERE status<>9 ORDER BY batch_id DESC LIMIT 1"));
        out.put("byMonth", list("SELECT DATE_FORMAT(report_time,'%Y-%m') ym,"
                + " SUM(conclusion_type=1) sus,SUM(conclusion_type=2) ban,COUNT(*) total"
                + " FROM occ_report WHERE report_state=1 AND report_time IS NOT NULL"
                + " AND report_time>=DATE_SUB(CURDATE(),INTERVAL 12 MONTH)"
                + " GROUP BY DATE_FORMAT(report_time,'%Y-%m') ORDER BY ym"));
        out.put("byStage", list("SELECT IFNULL(exam_stage,'未填') name,COUNT(*) value FROM occ_report"
                + " WHERE report_state<>9 GROUP BY IFNULL(exam_stage,'未填') ORDER BY value DESC"));
        out.put("topFactors", list("SELECT factor_names name,COUNT(*) value FROM occ_report"
                + " WHERE report_state<>9 AND factor_names IS NOT NULL AND factor_names<>''"
                + " GROUP BY factor_names ORDER BY value DESC LIMIT 10"));
        out.put("topUnits", list("SELECT IFNULL(unit_name,'未知单位') name,COUNT(*) value,"
                + " SUM(conclusion_type=1) sus FROM occ_report WHERE report_state<>9"
                + " GROUP BY IFNULL(unit_name,'未知单位') ORDER BY value DESC LIMIT 10"));
        out.put("catalog", one("SELECT (SELECT COUNT(*) FROM pe_occ_disease WHERE disease_type='2' AND id NOT BETWEEN 116 AND 122) occ,"
                + " (SELECT COUNT(*) FROM pe_occ_disease WHERE disease_type='1') ban,"
                + " (SELECT COUNT(*) FROM pe_occ_factor WHERE status_flag=1) factor,"
                + " (SELECT COUNT(*) FROM pe_occ_factor_disease) mapping,"
                + " (SELECT COUNT(*) FROM pe_person WHERE is_deleted=0 AND exam_stage IS NOT NULL AND exam_stage<>'') occPerson"));
        return out;
    }

    /** 台账分页。 */
    public Map<String, Object> page(Map<String, String> q) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        String kw = str(q.get("keyword"));
        if (!kw.isEmpty()) {
            w.append(" AND (name LIKE ? OR pe_no LIKE ? OR unit_name LIKE ? OR disease_name LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        String ct = str(q.get("conclusionType"));
        if (!ct.isEmpty()) {
            w.append(" AND conclusion_type=?");
            args.add(Integer.parseInt(ct));
        }
        String rs = str(q.get("reportState"));
        if (!rs.isEmpty()) {
            w.append(" AND report_state=?");
            args.add(Integer.parseInt(rs));
        }
        String unitId = str(q.get("unitId"));
        if (!unitId.isEmpty()) {
            w.append(" AND unit_id=?");
            args.add(unitId);
        }
        String stage = str(q.get("examStage"));
        if (!stage.isEmpty()) {
            w.append(" AND exam_stage=?");
            args.add(stage);
        }
        String from = str(q.get("dateFrom"));
        if (!from.isEmpty()) {
            w.append(" AND IFNULL(exam_date, DATE(created_at)) >= ?");
            args.add(from);
        }
        String to = str(q.get("dateTo"));
        if (!to.isEmpty()) {
            w.append(" AND IFNULL(exam_date, DATE(created_at)) <= ?");
            args.add(to);
        }
        int page = Math.max(1, intOf(q.get("page"), 1));
        int size = Math.min(200, Math.max(1, intOf(q.get("size"), 20)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", intOf(one("SELECT COUNT(*) n FROM occ_report" + w, args.toArray()).get("n")));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        out.put("list", list("SELECT report_id reportId,report_no reportNo,pe_no peNo,name,sex_name sexName,age,"
                + " id_card_no idCardNo,phone,unit_id unitId,unit_name unitName,dept_name deptName,job_name jobName,"
                + " factor_names factorNames,exam_stage examStage,exam_date examDate,"
                + " conclusion_type conclusionType,disease_name diseaseName,hit_diag hitDiag,"
                + " report_state reportState,batch_no batchNo,report_by reportBy,report_time reportTime,"
                + " export_count exportCount,source_type sourceType,remark,created_at createdAt"
                + " FROM occ_report" + w + " ORDER BY report_id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray()));
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    /** 单条详情（含判定依据、因素原文、诊断原文）。 */
    public Map<String, Object> detail(long id) {
        Map<String, Object> row = one("SELECT report_id reportId,report_no reportNo,pe_no peNo,name,sex_flag sexFlag,"
                + " sex_name sexName,age,id_card_no idCardNo,phone,unit_id unitId,unit_name unitName,dept_name deptName,"
                + " job_name jobName,exposure_years exposureYears,factor_names factorNames,exam_stage examStage,"
                + " conclusion_type conclusionType,disease_name diseaseName,disease_code diseaseCode,hit_diag hitDiag,"
                + " hit_factor hitFactor,evidence,conclusion_text conclusionText,suggestion,source_type sourceType,"
                + " report_state reportState,batch_no batchNo,report_by reportBy,report_time reportTime,"
                + " export_count exportCount,last_export_at lastExportAt,operator,remark,created_at createdAt,"
                + " updated_at updatedAt FROM occ_report WHERE report_id=?", id);
        if (row == null) return null;
        Map<String, Object> out = new LinkedHashMap<>(row);
        String peNo = str(row.get("peNo"));
        out.put("diags", list("SELECT diag_name diagName,star,suggestion,dept_name deptName FROM general_check_diagnosis"
                + " WHERE visit_no=? ORDER BY star DESC, sort_no LIMIT 30", peNo));
        out.put("factors", factorRows(peNo));
        out.put("positive", list("SELECT dept_name deptName,item_name itemName,raw_text rawText,ref_range refRange,"
                + " positive_flag positiveFlag FROM dept_result_record WHERE visit_no=? AND positive_flag<>'正常'"
                + " ORDER BY dept_name LIMIT 20", peNo));
        out.put("batches", list("SELECT batch_no batchNo,batch_date batchDate,file_name fileName,"
                + " created_at createdAt FROM occ_report_batch WHERE batch_no=? AND status<>9"
                + " ORDER BY batch_id DESC", str(row.get("batchNo"))));
        return out;
    }

    // ---------------------------------------------------------------- 扫描生成

    /**
     * 扫描生成台账：对全部职业健康体检人员（exam_stage 非空），按其危害因素取出对应的
     * 疑似职业病 / 职业禁忌证候选病名，与该人总检诊断做核心词匹配，命中即入台账。
     *
     * @param operator 操作人
     * @return 扫描结果统计
     */
    public Map<String, Object> scan(String operator) {
        Map<Long, Map<String, Object>> factorById = new LinkedHashMap<>();
        List<Map<String, Object>> factors = list("SELECT id,factor_code factorCode,factor_name factorName,"
                + " ban_disease banDisease,occ_disease occDisease,judge_std judgeStd,occ_type occType,"
                + " monitor_flag monitorFlag FROM pe_occ_factor WHERE status_flag=1");
        for (Map<String, Object> f : factors) {
            factorById.put(longOf(f.get("id")), f);
        }
        // 病名映射：factorId → [ {kind, code, name, type, diagnoseResult} ]
        Map<Long, List<Map<String, Object>>> mapByFactor = new HashMap<>();
        List<Map<String, Object>> maps = list("SELECT fd.factor_id factorId,fd.disease_kind kind,"
                + " d.id diseaseId,d.disease_code diseaseCode,d.disease_name diseaseName,d.disease_type diseaseType,"
                + " d.diagnose_result diagnoseResult FROM pe_occ_factor_disease fd"
                + " JOIN pe_occ_disease d ON d.id=fd.disease_id"
                + " WHERE d.status_flag=1 AND d.id NOT BETWEEN 116 AND 122 ORDER BY fd.factor_id, d.sort_no");
        for (Map<String, Object> m : maps) {
            Long fid = longOf(m.get("factorId"));
            if (fid == null) continue;
            mapByFactor.computeIfAbsent(fid, k -> new ArrayList<>()).add(m);
        }
        List<Map<String, Object>> persons = list("SELECT p.pe_no peNo,p.name,p.sex_flag sexFlag,p.age,"
                + " p.id_card_no idCardNo,p.phone,p.unit_id unitId,p.work_unit workUnit,p.dept_name deptName,"
                + " p.work_type workType,p.occupation,p.exposure_years exposureYears,p.hazard_factors factorRaw,"
                + " p.exam_stage examStage,p.exam_date examDate,"
                + " GROUP_CONCAT(DISTINCT g.diag_name ORDER BY g.star DESC SEPARATOR '||') diagConcat,"
                + " GROUP_CONCAT(DISTINCT IFNULL(g.suggestion,'') SEPARATOR '||') sugConcat"
                + " FROM pe_person p LEFT JOIN general_check_diagnosis g ON g.visit_no=p.pe_no"
                + " WHERE p.is_deleted=0 AND p.exam_stage IS NOT NULL AND p.exam_stage<>''"
                + " GROUP BY p.pe_no,p.name,p.sex_flag,p.age,p.id_card_no,p.phone,p.unit_id,p.work_unit,"
                + " p.dept_name,p.work_type,p.occupation,p.exposure_years,p.hazard_factors,p.exam_stage,p.exam_date");
        int scanned = 0, noDiag = 0, noFactor = 0, hits = 0, newRows = 0, susCount = 0, banCount = 0;
        for (Map<String, Object> p : persons) {
            scanned++;
            String diagConcat = str(p.get("diagConcat"));
            if (diagConcat.isEmpty()) {
                noDiag++;
                continue;
            }
            List<String> diags = new ArrayList<>(Arrays.asList(diagConcat.split("\\|\\|")));
            diags.removeIf(d -> d.isEmpty());
            List<Map<String, Object>> hz = resolveFactors(str(p.get("factorRaw")), factorById);
            if (hz.isEmpty()) {
                noFactor++;
                continue;
            }
            String peNo = str(p.get("peNo"));
            for (Map<String, Object> f : hz) {
                List<Map<String, Object>> cands = mapByFactor.get(longOf(f.get("id")));
                if (cands == null) continue;
                for (Map<String, Object> c : cands) {
                    String disease = str(c.get("diseaseName"));
                    String kind = str(c.get("kind"));
                    String hit = matchDiag(diags, disease);
                    if (hit == null) continue;
                    hits++;
                    int type = "sus".equals(kind) ? 1 : 2;
                    if (type == 1) {
                        susCount++;
                    } else {
                        banCount++;
                    }
                    String evidence = "依据 " + ("sus".equals(kind) ? "GBZ 职业病目录" : "GBZ 188 职业禁忌证")
                            + "：" + str(f.get("factorName")) + " → " + disease
                            + (str(f.get("judgeStd")).isEmpty() ? "" : "（" + cut(str(f.get("judgeStd")), 160) + "）");
                    Integer ex = jdbc.queryForObject("SELECT COUNT(*) FROM occ_report"
                            + " WHERE pe_no=? AND conclusion_type=? AND disease_name=?", Integer.class, peNo, type, disease);
                    if (ex != null && ex > 0) {
                        continue;
                    }
                    String conclusion = "1".equals(str(p.get("examStage")))
                            ? "上岗前" : str(p.get("examStage"));
                    String sug = type == 1
                            ? "建议到职业病诊断机构进一步诊断，并按规定报告卫生健康行政部门"
                            : "建议调离该危害因素作业岗位，妥善安置并复查";
                    jdbc.update("INSERT INTO occ_report (report_no,pe_no,name,sex_flag,sex_name,age,id_card_no,phone,"
                            + " unit_id,unit_name,dept_name,job_name,exposure_years,factor_names,exam_stage,exam_date,"
                            + " conclusion_type,disease_name,disease_code,hit_diag,hit_factor,evidence,conclusion_text,"
                            + " suggestion,source_type,report_state,operator,remark) VALUES "
                            + " (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,0,?,'扫描生成')",
                            nextReportNo(), peNo, str(p.get("name")), str(p.get("sexFlag")),
                            "1".equals(str(p.get("sexFlag"))) ? "男" : ("2".equals(str(p.get("sexFlag"))) ? "女" : ""),
                            intOf(p.get("age"), null), str(p.get("idCardNo")), str(p.get("phone")),
                            str(p.get("unitId")), str(p.get("workUnit")), str(p.get("deptName")),
                            jobOf(p), p.get("exposureYears"), str(f.get("factorName")), conclusion, p.get("examDate"),
                            type, disease, str(c.get("diseaseCode")), hit, str(f.get("factorName")), evidence,
                            conclusion, sug, operator);
                    newRows++;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scanned", scanned);
        out.put("noDiag", noDiag);
        out.put("noFactor", noFactor);
        out.put("hits", hits);
        out.put("created", newRows);
        out.put("suspected", susCount);
        out.put("contra", banCount);
        out.put("message", newRows > 0
                ? "扫描 " + scanned + " 人，命中 " + hits + " 条，新增台账 " + newRows + " 条"
                : "扫描 " + scanned + " 人（其中 " + noDiag + " 人尚无总检诊断），未发现命中疑似职业病或职业禁忌证目录的结论；"
                + "可在本页按人手工登记");
        log.info("[OCC-REPORT] scan scanned={} noDiag={} hits={} created={}", scanned, noDiag, hits, newRows);
        return out;
    }

    // ---------------------------------------------------------------- 手工登记与状态

    /** 新增或修改一条台账（人工登记）。 */
    public Map<String, Object> save(Map<String, Object> body, String operator) {
        Long id = longOf(body.get("reportId"));
        String peNo = str(body.get("peNo"));
        if (id == null || id == 0) {
            if (peNo.isEmpty()) throw new IllegalArgumentException("请先选择体检号");
            Map<String, Object> person = one("SELECT pe_no peNo,name,sex_flag sexFlag,age,id_card_no idCardNo,"
                    + " phone,unit_id unitId,work_unit workUnit,dept_name deptName,work_type workType,occupation,"
                    + " exposure_years exposureYears,hazard_factors factorRaw,exam_stage examStage,exam_date examDate"
                    + " FROM pe_person WHERE pe_no=? AND is_deleted=0 LIMIT 1", peNo);
            if (person == null) throw new IllegalArgumentException("未找到体检号 " + peNo);
            int type = intOf(body.get("conclusionType"), 1);
            String disease = str(body.get("diseaseName"));
            if (disease.isEmpty()) throw new IllegalArgumentException("请填写疑似职业病或职业禁忌证名称");
            Integer ex = jdbc.queryForObject("SELECT COUNT(*) FROM occ_report"
                    + " WHERE pe_no=? AND conclusion_type=? AND disease_name=?", Integer.class, peNo, type, disease);
            if (ex != null && ex > 0) throw new IllegalArgumentException("该人同一结论已登记过：" + disease);
            jdbc.update("INSERT INTO occ_report (report_no,pe_no,name,sex_flag,sex_name,age,id_card_no,phone,"
                    + " unit_id,unit_name,dept_name,job_name,exposure_years,factor_names,exam_stage,exam_date,"
                    + " conclusion_type,disease_name,disease_code,hit_diag,hit_factor,evidence,conclusion_text,"
                    + " suggestion,source_type,report_state,operator,remark) VALUES "
                    + " (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,2,0,?,?)",
                    nextReportNo(), peNo, str(person.get("name")), str(person.get("sexFlag")),
                    "1".equals(str(person.get("sexFlag"))) ? "男" : ("2".equals(str(person.get("sexFlag"))) ? "女" : ""),
                    person.get("age"), str(person.get("idCardNo")), str(person.get("phone")),
                    str(person.get("unitId")), str(person.get("workUnit")), str(person.get("deptName")),
                    jobOf(person), person.get("exposureYears"),
                    str(body.get("factorNames")).isEmpty() ? str(person.get("factorRaw")) : str(body.get("factorNames")),
                    str(body.get("examStage")).isEmpty() ? str(person.get("examStage")) : str(body.get("examStage")),
                    person.get("examDate"), type, disease, str(body.get("diseaseCode")),
                    str(body.get("hitDiag")), str(body.get("hitFactor")), str(body.get("evidence")),
                    str(body.get("conclusionText")), str(body.get("suggestion")), operator, str(body.get("remark")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("created", 1);
            out.put("message", "台账已登记");
            return out;
        }
        jdbc.update("UPDATE occ_report SET conclusion_type=?,disease_name=?,disease_code=?,hit_diag=?,"
                + " hit_factor=?,factor_names=?,exam_stage=?,evidence=?,conclusion_text=?,suggestion=?,"
                + " remark=?,operator=?,updated_at=NOW() WHERE report_id=?",
                intOf(body.get("conclusionType"), 1), str(body.get("diseaseName")), str(body.get("diseaseCode")),
                str(body.get("hitDiag")), str(body.get("hitFactor")), str(body.get("factorNames")),
                str(body.get("examStage")), str(body.get("evidence")), str(body.get("conclusionText")),
                str(body.get("suggestion")), str(body.get("remark")), operator, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", 1);
        out.put("message", "台账已更新");
        return out;
    }

    /** 状态流转：1 已上报 / 2 退回 / 9 作废 / 0 恢复待上报。 */
    public Map<String, Object> changeState(long id, int state, String remark, String operator) {
        Map<String, Object> row = one("SELECT report_state state FROM occ_report WHERE report_id=?", id);
        if (row == null) throw new IllegalArgumentException("台账不存在");
        if (state == 1) {
            jdbc.update("UPDATE occ_report SET report_state=1,report_by=?,report_time=NOW(),"
                    + " remark=IFNULL(?,remark),operator=?,updated_at=NOW() WHERE report_id=?",
                    operator, blankToNull(remark), operator, id);
        } else {
            jdbc.update("UPDATE occ_report SET report_state=?,remark=IFNULL(?,remark),operator=?,updated_at=NOW()"
                    + " WHERE report_id=?", state, blankToNull(remark), operator, id);
        }
        String name = stateName(state);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state);
        out.put("message", "已" + name);
        return out;
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM occ_report WHERE report_id=?", id);
    }

    // ---------------------------------------------------------------- 上报包导出

    /**
     * 导出一个上报包（ZIP：CSV 台账 + manifest.json），并登记批次。
     *
     * @param ids       勾选的台账 id（scopeType=SELECTED 时必填）
     * @param scopeType ALL 全部待上报 / UNIT 按单位待上报 / SELECTED 勾选
     * @param unitId    单位标识（UNIT 时必填）
     * @param operator  操作人
     * @return 批次信息（含批次号与文件名）
     */
    public Map<String, Object> export(List<Long> ids, String scopeType, String unitId, String remark, String operator) {
        StringBuilder w = new StringBuilder(" WHERE report_state=0");
        List<Object> args = new ArrayList<>();
        if ("SELECTED".equals(scopeType)) {
            if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请先勾选要上报的台账");
            w = new StringBuilder(" WHERE report_state<>9 AND report_id IN (");
            for (int i = 0; i < ids.size(); i++) {
                w.append(i == 0 ? "?" : ",?");
                args.add(ids.get(i));
            }
            w.append(")");
        } else if ("UNIT".equals(scopeType)) {
            if (str(unitId).isEmpty()) throw new IllegalArgumentException("请先选择单位");
            w.append(" AND unit_id=?");
            args.add(unitId);
        }
        List<Map<String, Object>> rows = list("SELECT report_id reportId,report_no reportNo,pe_no peNo,name,"
                + " sex_name sexName,age,id_card_no idCardNo,phone,unit_name unitName,dept_name deptName,"
                + " job_name jobName,exposure_years exposureYears,factor_names factorNames,exam_stage examStage,"
                + " exam_date examDate,conclusion_type conclusionType,disease_name diseaseName,hit_diag hitDiag,"
                + " evidence,suggestion,unit_id unitId,batch_no batchNo FROM occ_report" + w + " ORDER BY unit_name, name",
                args.toArray());
        if (rows.isEmpty()) throw new IllegalArgumentException("范围内没有待上报的台账");

        String batchNo = nextBatchNo();
        LocalDate today = LocalDate.now();
        Set<String> persons = new LinkedHashSet<>();
        int sus = 0, ban = 0;
        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("序号,报告卡编号,姓名,性别,年龄,身份证号,联系电话,工作单位,车间/部门,工种,接触工龄(年),"
                + "接触危害因素,体检类别,体检日期,检查结论,疑似职业病/职业禁忌证名称,命中诊断,判定依据,处理建议,报告日期,报告人\n");
        int idx = 1;
        for (Map<String, Object> r : rows) {
            persons.add(str(r.get("peNo")));
            int type = intOf(r.get("conclusionType"), 1);
            if (type == 1) {
                sus++;
            } else {
                ban++;
            }
            csv.append(idx++).append(',')
                    .append(csvCell(str(r.get("reportNo")))).append(',')
                    .append(csvCell(str(r.get("name")))).append(',')
                    .append(csvCell(str(r.get("sexName")))).append(',')
                    .append(csvCell(str(r.get("age")))).append(',')
                    .append(csvCell(str(r.get("idCardNo")))).append(',')
                    .append(csvCell(str(r.get("phone")))).append(',')
                    .append(csvCell(str(r.get("unitName")))).append(',')
                    .append(csvCell(str(r.get("deptName")))).append(',')
                    .append(csvCell(str(r.get("jobName")))).append(',')
                    .append(csvCell(str(r.get("exposureYears")))).append(',')
                    .append(csvCell(str(r.get("factorNames")))).append(',')
                    .append(csvCell(str(r.get("examStage")))).append(',')
                    .append(csvCell(str(r.get("examDate")))).append(',')
                    .append(csvCell(type == 1 ? "疑似职业病" : "职业禁忌证")).append(',')
                    .append(csvCell(str(r.get("diseaseName")))).append(',')
                    .append(csvCell(str(r.get("hitDiag")))).append(',')
                    .append(csvCell(str(r.get("evidence")))).append(',')
                    .append(csvCell(str(r.get("suggestion")))).append(',')
                    .append(csvCell(today.toString())).append(',')
                    .append(csvCell(operator)).append('\n');
            jdbc.update("UPDATE occ_report SET report_state=1,report_by=?,report_time=NOW(),batch_no=?,"
                    + " export_count=export_count+1,last_export_at=NOW(),updated_at=NOW() WHERE report_id=?",
                    operator, batchNo, longOf(r.get("reportId")));
        }
        String unitName = "UNIT".equals(scopeType) ? str(rows.get(0).get("unitName")) : "";
        String fileName = "职业健康直报-" + batchNo + ".zip";
        byte[] zip = buildZip(batchNo, today, rows.size(), sus, ban, csv.toString(),
                "UNIT".equals(scopeType) ? str(unitId) : "", unitName, operator);
        String savedPath = "";
        try {
            Path dir = Paths.get(System.getProperty("java.io.tmpdir"), "hms-occ-report");
            Files.createDirectories(dir);
            Path f = dir.resolve(fileName);
            Files.write(f, zip);
            savedPath = f.toString();
        } catch (Exception e) {
            log.warn("[OCC-REPORT] 上报包落盘失败: {}", e.getMessage());
        }
        String scopeDesc = "ALL".equals(scopeType) ? "全部待上报"
                : ("UNIT".equals(scopeType) ? ("单位：" + unitName) : ("勾选 " + rows.size() + " 条"));
        jdbc.update("INSERT INTO occ_report_batch (batch_no,batch_date,scope_type,scope_desc,unit_id,unit_name,"
                + " person_count,report_count,suspected_count,contra_count,file_name,file_size,file_path,status,"
                + " operator,remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,1,?,?)",
                batchNo, today, scopeType, scopeDesc, "UNIT".equals(scopeType) ? str(unitId) : null,
                unitName.isEmpty() ? null : unitName, persons.size(), rows.size(), sus, ban,
                fileName, zip.length, savedPath, operator, blankToNull(remark));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNo", batchNo);
        out.put("fileName", fileName);
        out.put("fileSize", zip.length);
        out.put("personCount", persons.size());
        out.put("reportCount", rows.size());
        out.put("suspected", sus);
        out.put("contra", ban);
        out.put("scopeDesc", scopeDesc);
        out.put("message", "已生成上报包：" + fileName + "（" + rows.size() + " 条，疑似 " + sus + " / 禁忌 " + ban + "）");
        return out;
    }

    private byte[] buildZip(String batchNo, LocalDate date, int count, int sus, int ban, String csv,
                            String unitId, String unitName, String operator) {
        String manifest = "{\n"
                + "  \"batchNo\": \"" + batchNo + "\",\n"
                + "  \"generatedAt\": \"" + LocalDateTime.now() + "\",\n"
                + "  \"source\": \"智能体检管理系统 · 职业健康直报\",\n"
                + "  \"scope\": {\"unitId\": \"" + unitId + "\", \"unitName\": \"" + unitName + "\"},\n"
                + "  \"counts\": {\"report\": " + count + ", \"suspected\": " + sus + ", \"contra\": " + ban + "},\n"
                + "  \"files\": [\"疑似职业病与职业禁忌证台账.csv\"],\n"
                + "  \"columns\": [\"序号\", \"报告卡编号\", \"姓名\", \"性别\", \"年龄\", \"身份证号\", \"联系电话\","
                + " \"工作单位\", \"车间/部门\", \"工种\", \"接触工龄(年)\", \"接触危害因素\", \"体检类别\", \"体检日期\","
                + " \"检查结论\", \"疑似职业病/职业禁忌证名称\", \"命中诊断\", \"判定依据\", \"处理建议\", \"报告日期\", \"报告人\"],\n"
                + "  \"encoding\": \"UTF-8 with BOM（Excel 可直接打开）\",\n"
                + "  \"operator\": \"" + operator + "\",\n"
                + "  \"note\": \"本包按《职业健康监护技术规范》(GBZ 188) 与《职业病分类和目录》口径生成；"
                + "疑似职业病应向职业病诊断机构报告，职业禁忌证应调离并妥善安置。\"\n"
                + "}\n";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("疑似职业病与职业禁忌证台账.csv"));
            zos.write(csv.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifest.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        } catch (Exception e) {
            throw new IllegalStateException("上报包生成失败：" + e.getMessage(), e);
        }
        return bos.toByteArray();
    }

    /** 重新下载上报包：优先读留档文件，不存在则按库内台账重算。 */
    public byte[] download(String batchNo) {
        Map<String, Object> b = one("SELECT batch_id batchId,file_name fileName,file_path filePath,scope_type scopeType,"
                + " unit_id unitId,unit_name unitName,batch_date batchDate,operator FROM occ_report_batch"
                + " WHERE batch_no=? AND status<>9", batchNo);
        if (b == null) throw new IllegalArgumentException("上报批次不存在：" + batchNo);
        String path = str(b.get("filePath"));
        if (!path.isEmpty()) {
            try {
                Path f = Paths.get(path);
                if (Files.exists(f)) {
                    jdbc.update("UPDATE occ_report_batch SET status=2 WHERE batch_no=?", batchNo);
                    return Files.readAllBytes(f);
                }
            } catch (Exception e) {
                log.warn("[OCC-REPORT] 读取留档失败，改为重算: {}", e.getMessage());
            }
        }
        StringBuilder w = new StringBuilder(" WHERE batch_no=?");
        List<Map<String, Object>> rows = list("SELECT report_no reportNo,pe_no peNo,name,sex_name sexName,age,"
                + " id_card_no idCardNo,phone,unit_name unitName,dept_name deptName,job_name jobName,"
                + " exposure_years exposureYears,factor_names factorNames,exam_stage examStage,exam_date examDate,"
                + " conclusion_type conclusionType,disease_name diseaseName,hit_diag hitDiag,evidence,suggestion"
                + " FROM occ_report" + w + " ORDER BY unit_name, name", batchNo);
        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("序号,报告卡编号,姓名,性别,年龄,身份证号,联系电话,工作单位,车间/部门,工种,接触工龄(年),"
                + "接触危害因素,体检类别,体检日期,检查结论,疑似职业病/职业禁忌证名称,命中诊断,判定依据,处理建议,报告日期,报告人\n");
        int i = 1, sus = 0, ban = 0;
        for (Map<String, Object> r : rows) {
            int type = intOf(r.get("conclusionType"), 1);
            if (type == 1) {
                sus++;
            } else {
                ban++;
            }
            csv.append(i++).append(',')
                    .append(csvCell(str(r.get("reportNo")))).append(',')
                    .append(csvCell(str(r.get("name")))).append(',')
                    .append(csvCell(str(r.get("sexName")))).append(',')
                    .append(csvCell(str(r.get("age")))).append(',')
                    .append(csvCell(str(r.get("idCardNo")))).append(',')
                    .append(csvCell(str(r.get("phone")))).append(',')
                    .append(csvCell(str(r.get("unitName")))).append(',')
                    .append(csvCell(str(r.get("deptName")))).append(',')
                    .append(csvCell(str(r.get("jobName")))).append(',')
                    .append(csvCell(str(r.get("exposureYears")))).append(',')
                    .append(csvCell(str(r.get("factorNames")))).append(',')
                    .append(csvCell(str(r.get("examStage")))).append(',')
                    .append(csvCell(str(r.get("examDate")))).append(',')
                    .append(csvCell(type == 1 ? "疑似职业病" : "职业禁忌证")).append(',')
                    .append(csvCell(str(r.get("diseaseName")))).append(',')
                    .append(csvCell(str(r.get("hitDiag")))).append(',')
                    .append(csvCell(str(r.get("evidence")))).append(',')
                    .append(csvCell(str(r.get("suggestion")))).append(',')
                    .append(csvCell(str(b.get("batchDate")))).append(',')
                    .append(csvCell(str(b.get("operator")))).append('\n');
        }
        return buildZip(batchNo, LocalDate.now(), rows.size(), sus, ban, csv.toString(),
                str(b.get("unitId")), str(b.get("unitName")), str(b.get("operator")));
    }

    public Map<String, Object> batchPage(Map<String, String> q) {
        int page = Math.max(1, intOf(q.get("page"), 1));
        int size = Math.min(100, Math.max(1, intOf(q.get("size"), 10)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", intOf(one("SELECT COUNT(*) n FROM occ_report_batch WHERE status<>9").get("n")));
        out.put("list", list("SELECT batch_id batchId,batch_no batchNo,batch_date batchDate,scope_type scopeType,"
                + " scope_desc scopeDesc,unit_name unitName,person_count personCount,report_count reportCount,"
                + " suspected_count suspected,contra_count contra,file_name fileName,file_size fileSize,"
                + " status,CASE status WHEN 1 THEN '已生成' WHEN 2 THEN '已下载' WHEN 9 THEN '已作废'"
                + " ELSE '已生成' END statusName,operator,remark,created_at createdAt FROM occ_report_batch WHERE status<>9"
                + " ORDER BY batch_id DESC LIMIT ? OFFSET ?", size, (page - 1) * size));
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    // ---------------------------------------------------------------- 字典与取数

    /** 病名目录：type=1 职业禁忌证 / 2 疑似职业病（排除监护原则方法学条）。 */
    public List<Map<String, Object>> catalog(String type, String keyword) {
        StringBuilder w = new StringBuilder(" WHERE status_flag=1 AND disease_type=?");
        List<Object> args = new ArrayList<>();
        args.add(type);
        String kw = str(keyword);
        if (!kw.isEmpty()) {
            w.append(" AND (disease_name LIKE ? OR disease_code LIKE ? OR pinyin_code LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (!"1".equals(type)) {
            w.append(" AND id NOT BETWEEN 116 AND 122");
        }
        args.add(200);
        return list("SELECT id,disease_code diseaseCode,disease_name diseaseName,disease_type diseaseType,"
                + " diagnose_result diagnoseResult FROM pe_occ_disease" + w + " ORDER BY sort_no,id LIMIT ?",
                args.toArray());
    }

    /** 按体检号带出人员与危害因素（手工登记时回填）。 */
    public Map<String, Object> personOf(String peNo) {
        Map<String, Object> p = one("SELECT p.pe_no peNo,p.name,p.sex_flag sexFlag,p.age,p.id_card_no idCardNo,"
                + " p.phone,p.unit_id unitId,p.work_unit workUnit,p.dept_name deptName,p.work_type workType,"
                + " p.occupation,p.exposure_years exposureYears,p.hazard_factors factorRaw,p.exam_stage examStage,"
                + " p.exam_date examDate,p.person_status personStatus,"
                + " (SELECT COUNT(*) FROM occ_report r WHERE r.pe_no=p.pe_no AND r.report_state<>9) reportCount"
                + " FROM pe_person p WHERE p.pe_no=? AND p.is_deleted=0 LIMIT 1", peNo.trim().toUpperCase());
        if (p == null) return null;
        p.put("factors", factorRows(peNo.trim().toUpperCase()));
        p.put("diags", list("SELECT diag_name diagName,star FROM general_check_diagnosis WHERE visit_no=?"
                + " ORDER BY star DESC, sort_no LIMIT 20", peNo.trim().toUpperCase()));
        return p;
    }

    /** 可选职业体检人员（手工登记选人用）。 */
    public List<Map<String, Object>> occPersons(String keyword) {
        StringBuilder w = new StringBuilder(" WHERE p.is_deleted=0 AND p.exam_stage IS NOT NULL AND p.exam_stage<>''");
        List<Object> args = new ArrayList<>();
        String kw = str(keyword);
        if (!kw.isEmpty()) {
            w.append(" AND (p.name LIKE ? OR p.pe_no LIKE ? OR p.work_unit LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        args.add(30);
        return list("SELECT p.pe_no peNo,p.name,p.work_unit unitName,p.dept_name deptName,p.exam_stage examStage,"
                + " p.hazard_factors factorNames FROM pe_person p" + w + " ORDER BY p.pe_no LIMIT ?", args.toArray());
    }

    /** 危害因素（规范名 + 禁忌/疑似病名条数），供登记表单提示。 */
    public List<Map<String, Object>> factorDict(String keyword) {
        StringBuilder w = new StringBuilder(" WHERE status_flag=1");
        List<Object> args = new ArrayList<>();
        String kw = str(keyword);
        if (!kw.isEmpty()) {
            w.append(" AND (factor_name LIKE ? OR pinyin_code LIKE ? OR factor_code LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        args.add(50);
        return list("SELECT id,factor_code factorCode,factor_name factorName,occ_type occType,"
                + " (SELECT COUNT(*) FROM pe_occ_factor_disease fd WHERE fd.factor_id=pe_occ_factor.id AND fd.disease_kind='ban') banCount,"
                + " (SELECT COUNT(*) FROM pe_occ_factor_disease fd WHERE fd.factor_id=pe_occ_factor.id AND fd.disease_kind='sus') susCount"
                + " FROM pe_occ_factor" + w + " ORDER BY sort_no,id LIMIT ?", args.toArray());
    }

    // ---------------------------------------------------------------- 内部工具

    private List<Map<String, Object>> factorRows(String peNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> p = one("SELECT hazard_factors factorRaw FROM pe_person WHERE pe_no=?", peNo);
        if (p == null) return out;
        List<Map<String, Object>> all = list("SELECT id,factor_code factorCode,factor_name factorName,"
                + " occ_type occType,onjob_cycle onjobCycle,monitor_flag monitorFlag,ban_disease banDisease,"
                + " occ_disease occDisease FROM pe_occ_factor WHERE status_flag=1");
        Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> f : all) byId.put(longOf(f.get("id")), f);
        for (Map<String, Object> f : resolveFactors(str(p.get("factorRaw")), byId)) {
            Map<String, Object> row = new LinkedHashMap<>(f);
            row.put("banCount", intOf(one("SELECT COUNT(*) n FROM pe_occ_factor_disease"
                    + " WHERE factor_id=? AND disease_kind='ban'", longOf(f.get("id"))).get("n")));
            row.put("susCount", intOf(one("SELECT COUNT(*) n FROM pe_occ_factor_disease"
                    + " WHERE factor_id=? AND disease_kind='sus'", longOf(f.get("id"))).get("n")));
            out.add(row);
        }
        return out;
    }

    /**
     * 危害因素文本 → 因素行：精确名 → 忽略括号注释的基名 → 包含关系取最长命中；
     * 两个字以内的词不做模糊匹配（避免「粉尘」套到某个具体粉尘上）。
     */
    private List<Map<String, Object>> resolveFactors(String raw, Map<Long, Map<String, Object>> byId) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        Set<Long> seen = new LinkedHashSet<>();
        for (String token : raw.split("[,，、;；/\\s]+")) {
            String t = norm(token);
            if (t.isEmpty()) continue;
            Map<String, Object> hit = null;
            for (Map<String, Object> f : byId.values()) {
                if (norm(str(f.get("factorName"))).equals(t)) {
                    hit = f;
                    break;
                }
            }
            if (hit == null) {
                for (Map<String, Object> f : byId.values()) {
                    if (norm(baseName(str(f.get("factorName")))).equals(t)) {
                        hit = f;
                        break;
                    }
                }
            }
            if (hit == null && t.length() >= 3) {
                String best = "";
                for (Map<String, Object> f : byId.values()) {
                    String base = norm(baseName(str(f.get("factorName"))));
                    if (base.length() < 2) continue;
                    if ((t.contains(base) || base.contains(t)) && base.length() > best.length()) {
                        hit = f;
                        best = base;
                    }
                }
            }
            if (hit != null) {
                Long id = longOf(hit.get("id"));
                if (seen.add(id)) out.add(hit);
            }
        }
        return out;
    }

    /** 与诊断名做核心词互含匹配，命中返回该诊断原文。 */
    private String matchDiag(List<String> diags, String disease) {
        String dc = core(disease);
        if (dc.length() < 2) return null;
        for (String d : diags) {
            String c = core(d);
            if (c.length() < 2) continue;
            if (c.equals(dc) || c.contains(dc) || dc.contains(c)) {
                return d;
            }
        }
        return null;
    }

    /**
     * 核心词：去空白、去括号注释（含「（按GBZxx）」）、去「职业性」前缀、去「等」收尾，
     * 让「职业性慢性铅中毒」「职业性慢性铅中毒（铅吸收）」归一到同一串。
     */
    static String core(String s) {
        if (s == null) return "";
        String t = s.trim();
        t = t.replaceAll("[（(][^）)]*[）)]", "");
        t = t.replace("职业性", "");
        t = t.replaceAll("[\\s\\u3000]", "");
        t = t.replaceAll("等$", "");
        t = t.replace("：", "").replace(":", "");
        return t;
    }

    static String norm(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("[\\s\\u3000]", "").toLowerCase();
    }

    /** 因素名的基名：去掉括号里的限定（「紫外辐射（紫外线）」→「紫外辐射」）。 */
    static String baseName(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[（(][^）)]*[）)]", "");
        return t.trim();
    }

    private String jobOf(Map<String, Object> p) {
        String a = str(p.get("workType"));
        if (!a.isEmpty()) return a;
        String b = str(p.get("occupation"));
        if (!b.isEmpty()) return b;
        return "";
    }

    private String nextReportNo() {
        String day = LocalDate.now().format(KEY);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM occ_report WHERE report_no LIKE ?", Integer.class,
                "OR" + day + "%");
        return "OR" + day + String.format("%04d", (n == null ? 0 : n) + 1);
    }

    private String nextBatchNo() {
        String day = LocalDate.now().format(KEY);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM occ_report_batch WHERE batch_no LIKE ?", Integer.class,
                "OCB" + day + "%");
        return "OCB" + day + String.format("%03d", (n == null ? 0 : n) + 1);
    }

    private static String stateName(int state) {
        switch (state) {
            case 1: return "标记为已上报";
            case 2: return "退回";
            case 9: return "作废";
            case 0: return "恢复待上报";
            default: return "更新";
        }
    }

    private static String csvCell(String v) {
        if (v == null) return "";
        String s = v.replace("\"", "\"\"");
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s + "\"";
        }
        return s;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        String t = s.replaceAll("[\\r\\n]+", " ").trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    private static String blankToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<Map<String, Object>> list(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    static Long longOf(Object o) {
        if (o == null) return null;
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return null;
        }
    }

    static Integer intOf(Object o) {
        return intOf(o, 0);
    }

    static Integer intOf(Object o, Integer def) {
        if (o == null || "".equals(o)) return def;
        if (o instanceof Number) return ((Number) o).intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }
}

