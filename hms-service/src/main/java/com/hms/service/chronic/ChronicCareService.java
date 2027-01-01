package com.hms.service.chronic;

import com.hms.service.v2.MessageGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 健康管理与慢病随访（P2-1）。
 *
 * <p>三块能力：</p>
 * <ol>
 *   <li><b>风险分层</b>：{@link #assess} 从总检诊断（{@code general_check_diagnosis}）按内置慢病关键词
 *       识别命中人员，同步/新建客户档案 {@code cust_archive}，并按「命中疾病数 + 诊断星标」算风险等级
 *       1 低 / 2 中 / 3 高，落 {@code chronic_risk}；也可人工登记风险；</li>
 *   <li><b>干预计划</b>：{@code chronic_plan} 带随访间隔、责任健康管理师、下次随访日，随访后回填
 *       {@code last_follow_date / next_follow_date}；可用 {@link #genTask} 生成 {@code fu_task} 随访工单；</li>
 *   <li><b>随访与提醒</b>：{@code chronic_follow_log} 记随访；{@link #remindScan} 把到期计划推成站内消息
 *       （模板 {@code CHRONIC_FOLLOW}，通道 SITE 本地投递），{@code last_remind_date} 防重复推。</li>
 * </ol>
 *
 * <p>状态口径：风险 status 1 有效 9 作废；计划 plan_status 1 随访中 2 已暂停 3 已结束；
 * 随访结果 依从 / 部分依从 / 不依从 / 失联 / 已复查。</p>
 *
 * @author hms
 */
@Service
public class ChronicCareService {

    private static final Logger log = LoggerFactory.getLogger(ChronicCareService.class);

    public static final String TPL_FOLLOW = "CHRONIC_FOLLOW";
    public static final int CH_SITE = 4;

    /** 内置慢病类别：编码 / 名称 / 诊断关键词 / 默认干预建议。 */
    public record Disease(String code, String name, String[] keywords, String advice) { }

    private static final List<Disease> DISEASES = List.of(
            new Disease("HYPERTENSION", "高血压", new String[]{"高血压", "血压升高", "血压增高", "收缩压", "舒张压"},
                    "限盐＜5g/日、规律有氧运动、每周固定测压、按医嘱服药不擅自停"),
            new Disease("DM2", "2 型糖尿病", new String[]{"糖尿病", "血糖升高", "血糖增高", "糖耐量", "空腹血糖受损"},
                    "控制碳水总量、餐后 30 分钟运动、每 3 个月查糖化血红蛋白、足部护理"),
            new Disease("HYPER_LIPID", "高脂血症", new String[]{"血脂", "胆固醇", "甘油三酯", "低密度脂蛋白"},
                    "减少动物脂肪与油炸、增加膳食纤维、每周 150 分钟中等强度运动"),
            new Disease("HYPER_URIC", "高尿酸血症", new String[]{"尿酸"},
                    "限高嘌呤（内脏/浓汤/海鲜）、禁酒、每日饮水 2000ml 以上"),
            new Disease("FATTY_LIVER", "脂肪肝", new String[]{"脂肪肝"},
                    "控体重（减 5%-10%）、严格戒酒、每 6 个月复查肝功与腹部超声"),
            new Disease("THYROID", "甲状腺疾病", new String[]{"甲状腺"},
                    "每 6-12 个月复查甲功与甲状腺超声，遵内分泌专科意见"),
            new Disease("ABNORMAL_LIVER", "肝功能异常", new String[]{"肝功能", "转氨酶", "胆红素"},
                    "查肝炎病毒标志物、戒酒、停可疑肝损药物、1-3 个月复查肝功"),
            new Disease("OBESITY", "超重/肥胖", new String[]{"肥胖", "超重", "体重超标", "体重指数"},
                    "控制总能量摄入、增肌减脂、每周 300 分钟有氧、每月固定称重记录")
    );

    private static final String RISK_SEL = "SELECT r.id AS riskId, r.archive_id AS archiveId, r.visit_id AS visitId,"
            + " r.disease_code AS diseaseCode, r.disease_name AS diseaseName, r.risk_level AS riskLevel,"
            + " r.risk_score AS riskScore, r.risk_factors AS riskFactors, r.assess_time AS assessTime,"
            + " r.assess_by AS assessBy, r.assess_source AS assessSource, r.status, r.remark, r.create_time AS createTime,"
            + " a.name AS personName, a.archive_no AS archiveNo FROM chronic_risk r"
            + " LEFT JOIN cust_archive a ON a.id = r.archive_id ";

    private static final String PLAN_SEL = "SELECT p.id AS planId, p.plan_no AS planNo, p.archive_id AS archiveId,"
            + " p.disease_code AS diseaseCode, p.disease_name AS diseaseName, p.risk_id AS riskId,"
            + " p.intervention_json AS intervention, p.follow_interval_days AS followIntervalDays,"
            + " p.manager_id AS managerId, p.manager_name AS managerName, p.follow_type AS followType,"
            + " p.plan_status AS planStatus, p.start_time AS startTime, p.end_time AS endTime,"
            + " p.last_follow_date AS lastFollowDate, p.next_follow_date AS nextFollowDate,"
            + " p.last_remind_date AS lastRemindDate, p.remark, p.create_time AS createTime,"
            + " a.name AS personName, a.archive_no AS archiveNo, a.phone,"
            + " r.risk_level AS riskLevel,"
            + " DATEDIFF(p.next_follow_date, CURDATE()) AS daysLeft,"
            + " (SELECT COUNT(*) FROM chronic_follow_log l WHERE l.plan_id = p.id) AS followCount"
            + " FROM chronic_plan p LEFT JOIN cust_archive a ON a.id = p.archive_id"
            + " LEFT JOIN chronic_risk r ON r.id = p.risk_id ";

    private final JdbcTemplate jdbc;
    private final MessageGateway gateway;

    public ChronicCareService(JdbcTemplate jdbc, MessageGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    /* ===================== 概览 ===================== */

    public Map<String, Object> overview(int warnDays) {
        int w = warnDays <= 0 ? 7 : warnDays;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("archiveTotal", count("SELECT COUNT(*) FROM cust_archive WHERE is_deleted = 0"));
        out.put("riskTotal", count("SELECT COUNT(*) FROM chronic_risk WHERE status = 1"));
        out.put("riskHigh", count("SELECT COUNT(*) FROM chronic_risk WHERE status = 1 AND risk_level = 3"));
        out.put("riskMid", count("SELECT COUNT(*) FROM chronic_risk WHERE status = 1 AND risk_level = 2"));
        out.put("planActive", count("SELECT COUNT(*) FROM chronic_plan WHERE plan_status = 1"));
        out.put("planDue", count("SELECT COUNT(*) FROM chronic_plan WHERE plan_status = 1 AND next_follow_date IS NOT NULL"
                + " AND next_follow_date <= DATE_ADD(CURDATE(), INTERVAL " + w + " DAY)"));
        out.put("planOverdue", count("SELECT COUNT(*) FROM chronic_plan WHERE plan_status = 1 AND next_follow_date IS NOT NULL"
                + " AND next_follow_date < CURDATE()"));
        out.put("followMonth", count("SELECT COUNT(*) FROM chronic_follow_log WHERE follow_date >="
                + " DATE_FORMAT(CURDATE(), '%Y-%m-01')"));
        out.put("followTotal", count("SELECT COUNT(*) FROM chronic_follow_log"));
        out.put("taskOpen", count("SELECT COUNT(*) FROM fu_task WHERE task_status IN (1, 2)"));
        List<Map<String, Object>> dist = jdbc.queryForList(
                "SELECT disease_code AS diseaseCode, disease_name AS diseaseName, COUNT(*) AS cnt FROM chronic_risk"
                        + " WHERE status = 1 GROUP BY disease_code, disease_name ORDER BY cnt DESC");
        out.put("diseaseDist", dist);
        out.put("warnDays", w);
        return out;
    }

    public List<Map<String, Object>> diseaseOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Disease d : DISEASES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("name", d.name());
            m.put("advice", d.advice());
            m.put("riskCount", count("SELECT COUNT(*) FROM chronic_risk WHERE status = 1 AND disease_code = '" + d.code() + "'"));
            out.add(m);
        }
        return out;
    }

    /* ===================== 档案 ===================== */

    public Map<String, Object> archivePage(String keyword, Integer minLevel, String due, int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE a.is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (a.name LIKE ? OR a.archive_no LIKE ? OR a.phone LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (minLevel != null && minLevel > 0) {
            where.append(" AND EXISTS (SELECT 1 FROM chronic_risk r WHERE r.archive_id = a.id AND r.status = 1"
                    + " AND r.risk_level >= ?) ");
            args.add(minLevel);
        }
        if ("due".equalsIgnoreCase(due)) {
            where.append(" AND EXISTS (SELECT 1 FROM chronic_plan p WHERE p.archive_id = a.id AND p.plan_status = 1"
                    + " AND p.next_follow_date IS NOT NULL AND p.next_follow_date <= CURDATE()) ");
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM cust_archive a" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        String sql = "SELECT a.id AS archiveId, a.archive_no AS archiveNo, a.name, a.gender, a.birthday,"
                + " TIMESTAMPDIFF(YEAR, a.birthday, CURDATE()) AS age, a.id_card_no AS idCardNo, a.phone,"
                + " a.first_visit_at AS firstVisitAt, a.created_at AS createTime,"
                + " (SELECT COUNT(*) FROM chronic_risk r WHERE r.archive_id = a.id AND r.status = 1) AS riskCount,"
                + " (SELECT IFNULL(MAX(r.risk_level), 0) FROM chronic_risk r WHERE r.archive_id = a.id AND r.status = 1) AS maxLevel,"
                + " (SELECT COUNT(*) FROM chronic_plan p WHERE p.archive_id = a.id AND p.plan_status = 1) AS planCount,"
                + " (SELECT MIN(p.next_follow_date) FROM chronic_plan p WHERE p.archive_id = a.id AND p.plan_status = 1) AS nextFollowDate,"
                + " (SELECT COUNT(*) FROM chronic_follow_log l WHERE l.archive_id = a.id) AS followCount"
                + " FROM cust_archive a" + where + " ORDER BY maxLevel DESC, a.id DESC LIMIT ? OFFSET ? ";
        List<Map<String, Object>> list = strIds(jdbc.queryForList(sql, pageArgs.toArray()), "archiveId");
        for (Map<String, Object> r : list) {
            r.put("genderName", num(r.get("gender")) == 1 ? "男" : num(r.get("gender")) == 2 ? "女" : "—");
            r.put("levelName", riskLevelName(num(r.get("maxLevel"))));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> archiveDetail(long archiveId) {
        List<Map<String, Object>> a = jdbc.queryForList(
                "SELECT id AS archiveId, archive_no AS archiveNo, name, gender, birthday,"
                        + " TIMESTAMPDIFF(YEAR, birthday, CURDATE()) AS age, id_card_no AS idCardNo, phone,"
                        + " first_visit_at AS firstVisitAt, created_at AS createTime FROM cust_archive WHERE id = ?", archiveId);
        if (a.isEmpty()) throw new IllegalArgumentException("档案不存在：" + archiveId);
        Map<String, Object> d = a.get(0);
        putStrId(d, "archiveId");
        d.put("genderName", num(d.get("gender")) == 1 ? "男" : num(d.get("gender")) == 2 ? "女" : "—");
        d.put("risks", risks(archiveId));
        d.put("plans", plans(archiveId));
        d.put("medications", medications(archiveId));
        d.put("follows", follows(archiveId, 50));
        d.put("diseaseHistory", jdbc.queryForList("SELECT disease_name AS diseaseName, onset_date AS onsetDate,"
                + " state, remark FROM pe_health_disease WHERE pe_no = (SELECT archive_no FROM cust_archive WHERE id = ?)"
                + " AND is_deleted = 0 ORDER BY id DESC", archiveId));
        return d;
    }

    public List<Map<String, Object>> risks(long archiveId) {
        List<Map<String, Object>> list = strIds(jdbc.queryForList(RISK_SEL + " WHERE r.archive_id = ? AND r.status = 1"
                + " ORDER BY r.risk_level DESC, r.id DESC", archiveId), "riskId", "archiveId");
        for (Map<String, Object> r : list) {
            r.put("levelName", riskLevelName(num(r.get("riskLevel"))));
            r.put("sourceName", num(r.get("assessSource")) == 1 ? "体检自动" : "人工登记");
        }
        return list;
    }

    public List<Map<String, Object>> plans(long archiveId) {
        List<Map<String, Object>> list = strIds(jdbc.queryForList(PLAN_SEL + " WHERE p.archive_id = ?"
                + " ORDER BY p.plan_status ASC, p.next_follow_date ASC", archiveId), "planId", "archiveId", "riskId");
        for (Map<String, Object> r : list) r.put("planStatusName", planStatusName(num(r.get("planStatus"))));
        return list;
    }

    public List<Map<String, Object>> medications(long archiveId) {
        return strIds(jdbc.queryForList("SELECT id AS medicationId, drug_name AS drugName, dosage, frequency,"
                + " start_date AS startDate, end_date AS endDate, record_by AS recordBy, record_time AS recordTime"
                + " FROM chronic_medication WHERE archive_id = ? ORDER BY id DESC", archiveId), "medicationId", "archiveId");
    }

    public List<Map<String, Object>> follows(long archiveId, int limit) {
        return strIds(jdbc.queryForList("SELECT l.log_id AS logId, l.plan_id AS planId, l.risk_id AS riskId,"
                + " l.archive_id AS archiveId, l.follow_date AS followDate, l.follow_type AS followType,"
                + " l.content, l.result, l.next_date AS nextDate, l.operator, l.msg_id AS msgId,"
                + " l.create_time AS createTime, p.plan_no AS planNo, p.disease_name AS diseaseName"
                + " FROM chronic_follow_log l LEFT JOIN chronic_plan p ON p.id = l.plan_id"
                + " WHERE l.archive_id = ? ORDER BY l.follow_date DESC, l.log_id DESC LIMIT " + Math.max(1, limit),
                archiveId), "logId", "planId", "riskId", "archiveId", "msgId");
    }

    /* ===================== 风险分层 ===================== */

    public Map<String, Object> riskPage(String keyword, Integer level, String disease, int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE r.status = 1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (a.name LIKE ? OR a.archive_no LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k);
        }
        if (level != null && level > 0) {
            where.append(" AND r.risk_level = ? ");
            args.add(level);
        }
        if (has(disease)) {
            where.append(" AND r.disease_code = ? ");
            args.add(disease.trim());
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM chronic_risk r"
                + " LEFT JOIN cust_archive a ON a.id = r.archive_id" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = strIds(jdbc.queryForList(RISK_SEL + where
                + " ORDER BY r.risk_level DESC, r.assess_time DESC LIMIT ? OFFSET ? ", pageArgs.toArray()),
                "riskId", "archiveId");
        for (Map<String, Object> r : list) {
            r.put("levelName", riskLevelName(num(r.get("riskLevel"))));
            r.put("sourceName", num(r.get("assessSource")) == 1 ? "体检自动" : "人工登记");
            r.put("planCount", count("SELECT COUNT(*) FROM chronic_plan WHERE risk_id = " + lng(r.get("riskId"), 0)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    /**
     * 体检结果 → 慢病风险：扫总检诊断命中内置疾病关键词，同步客户档案并 upsert 风险。
     *
     * @param months   回溯月数（体检日期在此之后才纳入）
     * @param operator 操作人
     */
    public Map<String, Object> assess(int months, String operator) {
        int m = months <= 0 ? 24 : months;
        List<Map<String, Object>> diags = jdbc.queryForList(
                "SELECT p.person_id AS personId, p.pe_no AS peNo, p.name, p.sex_flag AS sexFlag, p.birthday,"
                        + " p.id_card_no AS idCardNo, p.phone, p.exam_date AS examDate, p.unit_code AS unitCode,"
                        + " d.diag_name AS diagName, d.star AS star"
                        + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no = d.visit_no"
                        + " WHERE p.is_deleted = 0 AND (p.exam_date IS NULL OR p.exam_date >= DATE_SUB(CURDATE(), INTERVAL " + m + " MONTH))");

        // personId -> 命中疾病（保序）+ 最高星标
        Map<Long, Map<String, Object>> persons = new LinkedHashMap<>();
        Map<Long, Set<String>> hits = new LinkedHashMap<>();
        Map<Long, Integer> maxStar = new LinkedHashMap<>();
        for (Map<String, Object> d : diags) {
            long pid = lng(d.get("personId"), 0);
            if (pid <= 0) continue;
            persons.putIfAbsent(pid, d);
            String name = str(d.get("diagName"), "");
            int star = num(d.get("star"));
            maxStar.merge(pid, star, Math::max);
            Set<String> set = hits.computeIfAbsent(pid, k -> new LinkedHashSet<>());
            for (Disease dis : DISEASES) {
                for (String kw : dis.keywords()) {
                    if (name.contains(kw)) { set.add(dis.code()); break; }
                }
            }
        }

        int matched = 0, newArchive = 0, newRisk = 0, updRisk = 0;
        for (Map.Entry<Long, Set<String>> e : hits.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            matched++;
            Map<String, Object> p = persons.get(e.getKey());
            String peNo = str(p.get("peNo"), "");
            if (peNo.isEmpty()) continue;
            ArchiveResult ar = upsertArchive(peNo, p, operator);
            if (ar.created) newArchive++;
            int level = riskLevelOf(e.getValue().size(), maxStar.getOrDefault(e.getKey(), 0));
            int score = Math.min(100, e.getValue().size() * 20 + maxStar.getOrDefault(e.getKey(), 0) * 15);
            for (String code : e.getValue()) {
                Disease dis = diseaseOf(code);
                if (dis == null) continue;
                String factors = "{\"diagHits\":" + e.getValue().size() + ",\"maxStar\":" + maxStar.getOrDefault(e.getKey(), 0) + "}";
                int n = upsertRisk(ar.archiveId, code, dis.name(), level, score, factors, operator);
                if (n == 1) newRisk++; else updRisk++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("months", m);
        out.put("scannedDiag", diags.size());
        out.put("matchedPerson", matched);
        out.put("newArchive", newArchive);
        out.put("newRisk", newRisk);
        out.put("updatedRisk", updRisk);
        if (newRisk + updRisk > 0) {
            out.put("message", "识别 " + matched + " 人，新建档案 " + newArchive + " 份，新增风险 " + newRisk
                    + " 条，更新 " + updRisk + " 条");
        } else {
            out.put("message", "回溯 " + m + " 个月的总检诊断，未发现可归类的慢病诊断；可人工登记风险");
        }
        return out;
    }

    public long riskSave(Map<String, Object> b, String operator) {
        long id = lng(b.get("riskId"), 0);
        long archiveId = lng(b.get("archiveId"), 0);
        String code = str(b.get("diseaseCode"), "").trim();
        if (archiveId <= 0) throw new IllegalArgumentException("请选择健康档案");
        if (code.isEmpty()) throw new IllegalArgumentException("请选择慢病类别");
        Disease dis = diseaseOf(code);
        String name = dis == null ? str(b.get("diseaseName"), code) : dis.name();
        int level = integer(b.get("riskLevel"), 2);
        if (level < 1 || level > 3) level = 2;
        int score = integer(b.get("riskScore"), 0);
        String factors = str(b.get("riskFactors"), null);
        if (factors != null && !factors.trim().startsWith("{")) factors = null;
        String remark = str(b.get("remark"), null);
        if (id > 0) {
            jdbc.update("UPDATE chronic_risk SET disease_code = ?, disease_name = ?, risk_level = ?, risk_score = ?,"
                            + " risk_factors = ?, remark = ?, assess_by = ?, assess_source = 2, assess_time = NOW()"
                            + " WHERE id = ?",
                    code, name, level, score, factors, remark, operator, id);
            return id;
        }
        KeyHolder kh = new GeneratedKeyHolder();
        final String fCode = code;
        final String fName = name;
        final String fFactors = factors;
        final String fRemark = remark;
        final int fLevel = level;
        final int fScore = score;
        final long newRiskId = nextId("chronic_risk");
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO chronic_risk(id, archive_id, disease_code, risk_level,"
                    + " risk_score, risk_factors, assess_time, disease_name, assess_by, assess_source, status, remark)"
                    + " VALUES(?,?,?,?,?,?,NOW(),?,?,2,1,?)", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, newRiskId);
            ps.setLong(2, archiveId);
            ps.setString(3, fCode);
            ps.setInt(4, fLevel);
            ps.setInt(5, fScore);
            ps.setString(6, fFactors);
            ps.setString(7, fName);
            ps.setString(8, operator);
            ps.setString(9, fRemark);
            return ps;
        }, kh);
        return newRiskId;
    }

    public int riskDelete(long riskId) {
        return jdbc.update("UPDATE chronic_risk SET status = 9 WHERE id = ?", riskId);
    }

    /* ===================== 干预计划 ===================== */

    public Map<String, Object> planPage(String keyword, Integer status, String due, int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (a.name LIKE ? OR p.plan_no LIKE ? OR p.disease_name LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k); args.add(k);
        }
        if (status != null && status > 0) {
            where.append(" AND p.plan_status = ? ");
            args.add(status);
        }
        if ("due".equalsIgnoreCase(due)) {
            where.append(" AND p.plan_status = 1 AND p.next_follow_date IS NOT NULL AND p.next_follow_date <= CURDATE() ");
        } else if ("soon".equalsIgnoreCase(due)) {
            where.append(" AND p.plan_status = 1 AND p.next_follow_date IS NOT NULL"
                    + " AND p.next_follow_date <= DATE_ADD(CURDATE(), INTERVAL 7 DAY) ");
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM chronic_plan p"
                + " LEFT JOIN cust_archive a ON a.id = p.archive_id" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = strIds(jdbc.queryForList(PLAN_SEL + where
                + " ORDER BY p.plan_status ASC, p.next_follow_date ASC, p.id DESC LIMIT ? OFFSET ? ", pageArgs.toArray()),
                "planId", "archiveId", "riskId");
        for (Map<String, Object> r : list) {
            r.put("planStatusName", planStatusName(num(r.get("planStatus"))));
            r.put("levelName", riskLevelName(num(r.get("riskLevel"))));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> planSave(Map<String, Object> b, String operator) {
        long id = lng(b.get("planId"), 0);
        long archiveId = lng(b.get("archiveId"), 0);
        String code = str(b.get("diseaseCode"), "").trim();
        if (archiveId <= 0) throw new IllegalArgumentException("请选择健康档案");
        if (code.isEmpty()) throw new IllegalArgumentException("请选择慢病类别");
        Disease dis = diseaseOf(code);
        String diseaseName = str(b.get("diseaseName"), dis == null ? code : dis.name());
        long riskId = lng(b.get("riskId"), 0);
        String intervention = str(b.get("interventionJson"),
                dis == null ? "{}" : "{\"advice\":\"" + dis.advice() + "\"}");
        if (intervention != null && !intervention.trim().startsWith("{")) {
            intervention = "{\"advice\":\"" + intervention.replace("\"", "\\\"") + "\"}";
        }
        int interval = integer(b.get("followIntervalDays"), 90);
        if (interval <= 0) interval = 90;
        String managerName = str(b.get("managerName"), operator);
        String followType = str(b.get("followType"), "电话");
        int planStatus = integer(b.get("planStatus"), 1);
        LocalDate start = date(b.get("startTime"));
        if (start == null) start = LocalDate.now();
        LocalDate next = date(b.get("nextFollowDate"));
        if (next == null) next = start.plusDays(interval);
        String remark = str(b.get("remark"), null);
        if (id > 0) {
            jdbc.update("UPDATE chronic_plan SET disease_code = ?, disease_name = ?, risk_id = ?, intervention_json = ?,"
                            + " follow_interval_days = ?, manager_name = ?, follow_type = ?, plan_status = ?,"
                            + " start_time = ?, next_follow_date = ?, remark = ? WHERE id = ?",
                    code, diseaseName, riskId > 0 ? riskId : null, intervention, interval, managerName, followType,
                    planStatus, sqlDate(start), sqlDate(next), remark, id);
            return planOf(id);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        final String fCode = code;
        final String fName = diseaseName;
        final long fRisk = riskId;
        final String fIv = intervention;
        final String fMgr = managerName;
        final String fType = followType;
        final String fRemark = remark;
        final int fInterval = interval;
        final int fStatus = planStatus;
        final LocalDate fStart = start;
        final LocalDate fNext = next;
        final String fPlanNo = nextPlanNo();
        final long newPlanId = nextId("chronic_plan");
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO chronic_plan(id, archive_id, disease_code, risk_id,"
                    + " intervention_json, follow_interval_days, manager_id, manager_name, follow_type, plan_status,"
                    + " start_time, next_follow_date, plan_no, disease_name, remark)"
                    + " VALUES(?,?,?,?,?,?,NULL,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, newPlanId);
            ps.setLong(2, archiveId);
            ps.setString(3, fCode);
            if (fRisk > 0) ps.setLong(4, fRisk); else ps.setNull(4, java.sql.Types.BIGINT);
            ps.setString(5, fIv);
            ps.setInt(6, fInterval);
            ps.setString(7, fMgr);
            ps.setString(8, fType);
            ps.setInt(9, fStatus);
            ps.setDate(10, sqlDate(fStart));
            ps.setDate(11, sqlDate(fNext));
            ps.setString(12, fPlanNo);
            ps.setString(13, fName);
            ps.setString(14, fRemark);
            return ps;
        }, kh);
        return planOf(newPlanId);
    }

    public int planStatus(List<Long> ids, int status) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择计划");
        if (status != 1 && status != 2 && status != 3) throw new IllegalArgumentException("状态取值不对");
        String in = marks(ids.size());
        List<Object> args = new ArrayList<>();
        args.add(status);
        if (status == 3) args.add(Date.valueOf(LocalDate.now()));
        for (Long id : ids) args.add(id);
        if (status == 3) {
            return jdbc.update("UPDATE chronic_plan SET plan_status = ?, end_time = ? WHERE id IN (" + in + ")", args.toArray());
        }
        return jdbc.update("UPDATE chronic_plan SET plan_status = ? WHERE id IN (" + in + ")", args.toArray());
    }

    public int planDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择计划");
        return jdbc.update("DELETE FROM chronic_plan WHERE id IN (" + marks(ids.size()) + ")", ids.toArray());
    }

    /** 干预计划 → 随访工单（fu_task，task_type=2 慢病随访）；同计划已有未完成工单则跳过。 */
    public Map<String, Object> genTask(List<Long> ids, String operator) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择计划");
        int created = 0, skipped = 0;
        List<String> skipReasons = new ArrayList<>();
        for (Long id : ids) {
            Map<String, Object> p = one(PLAN_SEL + " WHERE p.id = ?", id);
            if (p == null) { skipped++; skipReasons.add("#" + id + " 计划不存在"); continue; }
            if (num(p.get("planStatus")) != 1) { skipped++; skipReasons.add(str(p.get("planNo"), "#" + id) + " 非随访中"); continue; }
            Integer open = jdbc.queryForObject("SELECT COUNT(*) FROM fu_task WHERE chronic_id = ? AND task_status IN (1,2)",
                    Integer.class, id);
            if (open != null && open > 0) { skipped++; skipReasons.add(str(p.get("planNo"), "#" + id) + " 已有未完成工单"); continue; }
            long archiveId = lng(p.get("archiveId"), 0);
            Map<String, Object> arch = one("SELECT institution_id, name FROM cust_archive WHERE id = ?", archiveId);
            int inst = arch == null ? 0 : num(arch.get("institution_id"));
            int campus = 0;
            LocalDate due = date(p.get("nextFollowDate"));
            if (due == null) due = LocalDate.now();
            int level = Math.min(3, Math.max(1, num(p.get("riskLevel"))));
            final LocalDate fDue = due;
            final int fLevel = level;
            final int fInst = inst;
            final int fCampus = campus;
            final long taskId = nextId("fu_task");
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO fu_task(id, institution_id, campus_id, task_type,"
                        + " chronic_id, archive_id, assign_rule, owner_id, plan_time, due_time, task_status,"
                        + " overdue_days, overdue_level, created_by, close_result, created_at, updated_at)"
                        + " VALUES(?,?,?,3,?,?,1,NULL,NOW(),?,1,0,?,0,NULL,NOW(),NOW())", Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, taskId);
                ps.setInt(2, fInst);
                ps.setInt(3, fCampus);
                ps.setLong(4, id);
                ps.setLong(5, archiveId);
                ps.setDate(6, sqlDate(fDue));
                ps.setInt(7, fLevel);
                return ps;
            }, new GeneratedKeyHolder());
            created++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("skipped", skipped);
        out.put("reasons", skipReasons);
        out.put("message", created == 0 ? "未生成新工单：" + String.join("；", skipReasons)
                : "已生成 " + created + " 张随访工单" + (skipped > 0 ? "，跳过 " + skipped + " 张" : ""));
        return out;
    }

    /* ===================== 随访 ===================== */

    public Map<String, Object> followPage(String keyword, Long planId, Long archiveId, String dateFrom, String dateTo,
                                          int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (has(keyword)) {
            where.append(" AND (a.name LIKE ? OR l.content LIKE ?) ");
            String k = "%" + keyword.trim() + "%";
            args.add(k); args.add(k);
        }
        if (planId != null && planId > 0) { where.append(" AND l.plan_id = ? "); args.add(planId); }
        if (archiveId != null && archiveId > 0) { where.append(" AND l.archive_id = ? "); args.add(archiveId); }
        if (has(dateFrom)) { where.append(" AND l.follow_date >= ? "); args.add(dateFrom.trim()); }
        if (has(dateTo)) { where.append(" AND l.follow_date <= ? "); args.add(dateTo.trim()); }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM chronic_follow_log l"
                + " LEFT JOIN cust_archive a ON a.id = l.archive_id" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        String sql = "SELECT l.log_id AS logId, l.plan_id AS planId, l.risk_id AS riskId, l.archive_id AS archiveId,"
                + " l.follow_date AS followDate, l.follow_type AS followType, l.content, l.result,"
                + " l.next_date AS nextDate, l.operator, l.msg_id AS msgId, l.create_time AS createTime,"
                + " p.plan_no AS planNo, p.disease_name AS diseaseName, a.name AS personName, a.archive_no AS archiveNo"
                + " FROM chronic_follow_log l LEFT JOIN chronic_plan p ON p.id = l.plan_id"
                + " LEFT JOIN cust_archive a ON a.id = l.archive_id" + where
                + " ORDER BY l.follow_date DESC, l.log_id DESC LIMIT ? OFFSET ? ";
        List<Map<String, Object>> list = strIds(jdbc.queryForList(sql, pageArgs.toArray()),
                "logId", "planId", "archiveId", "riskId", "msgId");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public long followSave(Map<String, Object> b, String operator) {
        long planId = lng(b.get("planId"), 0);
        long archiveId = lng(b.get("archiveId"), 0);
        long riskId = lng(b.get("riskId"), 0);
        if (planId <= 0 && archiveId <= 0) throw new IllegalArgumentException("请选择计划或档案");
        if (planId > 0) {
            Map<String, Object> p = one("SELECT archive_id, disease_code, disease_name, follow_interval_days,"
                    + " risk_id FROM chronic_plan WHERE id = ?", planId);
            if (p == null) throw new IllegalArgumentException("计划不存在：" + planId);
            archiveId = lng(p.get("archive_id"), archiveId);
            if (riskId <= 0) riskId = lng(p.get("risk_id"), 0);
        }
        LocalDate fd = date(b.get("followDate"));
        if (fd == null) fd = LocalDate.now();
        String type = str(b.get("followType"), "电话");
        String content = str(b.get("content"), "").trim();
        if (content.isEmpty()) throw new IllegalArgumentException("随访内容必填");
        String result = str(b.get("result"), "依从");
        LocalDate next = date(b.get("nextDate"));
        if (next == null && planId > 0) {
            Map<String, Object> p = one("SELECT follow_interval_days FROM chronic_plan WHERE id = ?", planId);
            int iv = p == null ? 90 : integer(p.get("follow_interval_days"), 90);
            next = fd.plusDays(iv);
        }
        final LocalDate fFd = fd;
        final LocalDate fNext = next;
        final long fPlan = planId;
        final long fRisk = riskId;
        final long fArchive = archiveId;
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO chronic_follow_log(plan_id, risk_id, archive_id,"
                    + " follow_date, follow_type, content, result, next_date, operator) VALUES(?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, fPlan > 0 ? fPlan : null);
            ps.setObject(2, fRisk > 0 ? fRisk : null);
            ps.setLong(3, fArchive);
            ps.setDate(4, sqlDate(fFd));
            ps.setString(5, type);
            ps.setString(6, content);
            ps.setString(7, result);
            ps.setDate(8, sqlDate(fNext));
            ps.setString(9, operator);
            return ps;
        }, kh);
        long logId = kh.getKey() == null ? 0L : kh.getKey().longValue();
        if (planId > 0) {
            jdbc.update("UPDATE chronic_plan SET last_follow_date = ?, next_follow_date = ?, last_remind_date = NULL"
                    + " WHERE id = ?", sqlDate(fFd), sqlDate(fNext), planId);
        }
        return logId;
    }

    /**
     * 到期随访提醒：把「随访中 + 下次随访日 <= 今日 + 窗口」的计划推成站内消息。
     * {@code last_remind_date} 当天只推一次。
     */
    public Map<String, Object> remindScan(int warnDays, String operator) {
        int w = warnDays <= 0 ? 7 : warnDays;
        List<Map<String, Object>> due = jdbc.queryForList(PLAN_SEL + " WHERE p.plan_status = 1"
                + " AND p.next_follow_date IS NOT NULL AND p.next_follow_date <= DATE_ADD(CURDATE(), INTERVAL " + w + " DAY)"
                + " AND (p.last_remind_date IS NULL OR p.last_remind_date < CURDATE())"
                + " ORDER BY p.next_follow_date ASC LIMIT 200");
        int pushed = 0, failed = 0;
        List<String> fails = new ArrayList<>();
        for (Map<String, Object> p : due) {
            long msgId = pushSite(p, operator);
            if (msgId > 0) {
                pushed++;
                jdbc.update("UPDATE chronic_plan SET last_remind_date = CURDATE() WHERE id = ?", lng(p.get("planId"), 0));
            } else {
                failed++;
                fails.add(str(p.get("planNo"), "") + " 推送失败");
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("due", due.size());
        out.put("pushed", pushed);
        out.put("failed", failed);
        out.put("reasons", fails);
        out.put("warnDays", w);
        out.put("message", due.isEmpty() ? "未来 " + w + " 天没有到期的随访计划"
                : "到期 " + due.size() + " 条，推送成功 " + pushed + " 条" + (failed > 0 ? "，失败 " + failed + " 条" : ""));
        return out;
    }

    /** 站内消息：模板渲染 → 通道投递 → sys_message_log 留痕，返回消息流水 ID。 */
    private long pushSite(Map<String, Object> plan, String operator) {
        Map<String, Object> tpl = one("SELECT content, title FROM sys_message_template WHERE template_code = ?"
                + " AND channel = ? AND status = 1", TPL_FOLLOW, CH_SITE);
        if (tpl == null) {
            log.warn("慢病随访模板 {} 未就绪，跳过推送", TPL_FOLLOW);
            return 0;
        }
        int days = num(plan.get("daysLeft"));
        Object dueObj = plan.get("nextFollowDate");
        String dueInfo = dueObj == null ? "随访已到期"
                : (days < 0 ? "nextDate " + String.valueOf(dueObj).substring(0, Math.min(10, String.valueOf(dueObj).length()))
                + "，已逾期 " + Math.abs(days) + " 天"
                : "nextDate " + String.valueOf(dueObj).substring(0, Math.min(10, String.valueOf(dueObj).length()))
                + "，剩余 " + days + " 天");
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("name", str(plan.get("personName"), "客户"));
        vars.put("diseaseName", str(plan.get("diseaseName"), ""));
        vars.put("dueInfo", dueInfo.replace("nextDate", "下次随访"));
        vars.put("followType", str(plan.get("followType"), "电话"));
        vars.put("managerName", str(plan.get("managerName"), "—"));
        String rendered = render(str(tpl.get("content"), ""), vars);

        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code = ?", "SITE");
        MessageGateway.Result r = cfg == null
                ? MessageGateway.Result.fail("站内通道未初始化", "NONE")
                : gateway.send(cfg, "SITE", "chronic-admin", rendered, vars);
        final int status = r.ok() ? 1 : 2;
        final String provider = cfg == null ? "NONE" : str(cfg.get("provider"), "NONE");
        final String reason = r.ok() ? null : r.message();
        final String third = r.thirdId();
        final String fRendered = rendered;
        final String bizId = String.valueOf(lng(plan.get("planId"), 0));
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO sys_message_log(institution_id, template_code,"
                    + " channel, provider, receiver_type, receiver_id, receiver_addr, biz_type, biz_id,"
                    + " content_snapshot, variables, send_by, bill_count, send_status, retry_count, fail_reason,"
                    + " third_msg_id, sent_at, manual_retry_count, created_at, updated_at)"
                    + " VALUES(0,?,?,?,3,NULL,?,?,?,?,?,?,1,?,0,?,?,NOW(),0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setString(i++, TPL_FOLLOW);
            ps.setInt(i++, CH_SITE);
            ps.setString(i++, provider);
            ps.setString(i++, str(plan.get("phone"), ""));
            ps.setString(i++, "CHRONIC_PLAN");
            ps.setString(i++, bizId);
            ps.setString(i++, fRendered);
            ps.setString(i++, MessageGateway.toJson(vars));
            ps.setString(i++, operator);
            ps.setInt(i++, status);
            ps.setString(i++, reason);
            ps.setString(i++, third);
            return ps;
        }, kh);
        return kh.getKey() == null ? 0L : kh.getKey().longValue();
    }

    /* ===================== 内部 ===================== */

    private record ArchiveResult(long archiveId, boolean created) { }

    /**
     * 主键生成：本库 {@code cust_archive / chronic_risk / chronic_plan / fu_task} 的 id 都不是
     * AUTO_INCREMENT（全局统一由应用侧生成），这里取「表内 MAX(id)+1 与 当前毫秒*1000 取大」，
     * 单机体检系统足够且不会与既有雪花 id 冲突。
     */
    private synchronized long nextId(String table) {
        Long max = jdbc.queryForObject("SELECT IFNULL(MAX(id), 0) FROM " + table, Long.class);
        long base = System.currentTimeMillis() * 1000L;
        long cand = (max == null ? 0L : max + 1L);
        return Math.max(cand, base);
    }

    private ArchiveResult upsertArchive(String peNo, Map<String, Object> p, String operator) {
        List<Map<String, Object>> ex = jdbc.queryForList("SELECT id FROM cust_archive WHERE archive_no = ?", peNo);
        int gender = genderOf(str(p.get("sexFlag"), ""));
        if (!ex.isEmpty()) {
            long id = lng(ex.get(0).get("id"), 0);
            jdbc.update("UPDATE cust_archive SET name = ?, gender = ?, birthday = IFNULL(birthday, ?),"
                    + " id_card_no = IFNULL(id_card_no, ?), phone = IFNULL(phone, ?), updated_at = NOW() WHERE id = ?",
                    str(p.get("name"), ""), gender, sqlDate(date(p.get("birthday"))), str(p.get("idCardNo"), null),
                    str(p.get("phone"), null), id);
            return new ArchiveResult(id, false);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        final int fGender = gender;
        final LocalDate fBirth = date(p.get("birthday"));
        final long newArchiveId = nextId("cust_archive");
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO cust_archive(id, institution_id, archive_no, name,"
                    + " gender, birthday, id_card_no, phone, first_visit_at, merge_status, created_by, is_deleted,"
                    + " created_at, updated_at) VALUES(?,0,?,?,?,?,?,?,?,0,0,0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, newArchiveId);
            ps.setString(2, peNo);
            ps.setString(3, str(p.get("name"), ""));
            ps.setInt(4, fGender);
            ps.setDate(5, sqlDate(fBirth));
            ps.setString(6, str(p.get("idCardNo"), null));
            ps.setString(7, str(p.get("phone"), null));
            ps.setDate(8, sqlDate(date(p.get("examDate"))));
            return ps;
        }, kh);
        return new ArchiveResult(newArchiveId, true);
    }

    /** 返回 1 = 新增，0 = 更新。 */
    private int upsertRisk(long archiveId, String code, String disName, int level, int score, String factors,
                           String operator) {
        List<Map<String, Object>> ex = jdbc.queryForList("SELECT id, risk_level AS riskLevel FROM chronic_risk"
                + " WHERE archive_id = ? AND disease_code = ? AND status = 1 ORDER BY id DESC LIMIT 1", archiveId, code);
        if (!ex.isEmpty()) {
            long id = lng(ex.get(0).get("id"), 0);
            jdbc.update("UPDATE chronic_risk SET risk_level = ?, risk_score = ?, risk_factors = ?, disease_name = ?,"
                    + " assess_time = NOW(), assess_by = ?, assess_source = 1 WHERE id = ?",
                    level, score, factors, disName, operator, id);
            return 0;
        }
        final String fFactors = factors;
        final long newRiskId = nextId("chronic_risk");
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO chronic_risk(id, archive_id, disease_code, risk_level,"
                    + " risk_score, risk_factors, assess_time, disease_name, assess_by, assess_source, status)"
                    + " VALUES(?,?,?,?,?,?,NOW(),?,?,1,1)");
            ps.setLong(1, newRiskId);
            ps.setLong(2, archiveId);
            ps.setString(3, code);
            ps.setInt(4, level);
            ps.setInt(5, score);
            ps.setString(6, fFactors);
            ps.setString(7, disName);
            ps.setString(8, operator);
            return ps;
        });
        return 1;
    }

    private Map<String, Object> planOf(long planId) {
        Map<String, Object> p = one(PLAN_SEL + " WHERE p.id = ?", planId);
        if (p == null) throw new IllegalArgumentException("计划不存在：" + planId);
        putStrId(p, "planId", "archiveId", "riskId");
        p.put("planStatusName", planStatusName(num(p.get("planStatus"))));
        p.put("levelName", riskLevelName(num(p.get("riskLevel"))));
        return p;
    }

    private String nextPlanNo() {
        Integer max = jdbc.queryForObject("SELECT IFNULL(MAX(CAST(SUBSTRING(plan_no, 3) AS UNSIGNED)), 0)"
                + " FROM chronic_plan WHERE plan_no LIKE 'PL%'", Integer.class);
        return String.format("PL%06d", (max == null ? 0 : max) + 1);
    }

    private static Disease diseaseOf(String code) {
        for (Disease d : DISEASES) if (d.code().equals(code)) return d;
        return null;
    }

    private static int riskLevelOf(int diseaseCount, int maxStar) {
        int level = diseaseCount >= 3 ? 3 : diseaseCount == 2 ? 2 : 1;
        if (maxStar >= 2 && level < 2) level = 2;
        if (maxStar >= 3) level = 3;
        return level;
    }

    private static int genderOf(String sexFlag) {
        String s = sexFlag == null ? "" : sexFlag.trim();
        if ("1".equals(s) || "男".equals(s) || "M".equalsIgnoreCase(s)) return 1;
        if ("2".equals(s) || "女".equals(s) || "F".equalsIgnoreCase(s)) return 2;
        return 0;
    }

    public static String riskLevelName(int level) {
        return switch (level) {
            case 3 -> "高";
            case 2 -> "中";
            case 1 -> "低";
            default -> "—";
        };
    }

    public static String planStatusName(int s) {
        return switch (s) {
            case 1 -> "随访中";
            case 2 -> "已暂停";
            case 3 -> "已结束";
            default -> "—";
        };
    }

    private static String render(String tpl, Map<String, String> vars) {
        if (tpl == null) return "";
        String out = tpl;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    private static String marks(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(i == 0 ? "?" : ",?");
        return sb.toString();
    }

    /** 主键统一转字符串下发：既有档案 id 是 19 位雪花，前端 JS 按 number 解析会丢精度。 */
    private static List<Map<String, Object>> strIds(List<Map<String, Object>> list, String... keys) {
        for (Map<String, Object> r : list) putStrId(r, keys);
        return list;
    }

    private static void putStrId(Map<String, Object> r, String... keys) {
        if (r == null) return;
        for (String k : keys) {
            Object v = r.get(k);
            if (v != null) {
                try {
                    r.put(k, String.valueOf(v));
                } catch (UnsupportedOperationException ignore) {
                    // 不可变 map 忽略
                }
            }
        }
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbc.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private int count(String sql) {
        try {
            Integer n = jdbc.queryForObject(sql, Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("count 失败: {} — {}", sql, e.getMessage());
            return 0;
        }
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o);
        return s.isEmpty() || "null".equals(s) ? def : s;
    }

    private static int num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static int integer(Object o, int def) {
        if (o == null || "".equals(o)) return def;
        int v = num(o);
        return v == 0 && !"0".equals(String.valueOf(o).trim()) ? def : v;
    }

    private static long lng(Object o, long def) {
        if (o == null) return def;
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static LocalDate date(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof java.util.Date d) return new java.sql.Date(d.getTime()).toLocalDate();
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equals(s)) return null;
        if (s.length() > 10) s = s.substring(0, 10);
        s = s.replace('/', '-');
        try {
            return LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }
}
