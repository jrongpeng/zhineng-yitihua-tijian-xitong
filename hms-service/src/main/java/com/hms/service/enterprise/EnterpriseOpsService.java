package com.hms.service.enterprise;

import com.hms.service.v2.MessageGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 企业健康运营端（P2-2）。
 *
 * <p>四块能力，主体键统一取 {@code pe_person.unit_id}（现场登记/导入的真实单位），
 * 有单位档案的再 LEFT JOIN {@code organization_archives} 补行业与联系人，
 * 合同维度取 {@code grp_contract}（{@code company_id} 与 {@code unit_id} 同值）：</p>
 * <ol>
 *   <li><b>团体健康年报</b>：{@link #annual} 按单位 × 年度聚合应检/实检/完成率、异常检出率、
 *       性别与年龄段分布、诊断 Top 榜、科室异常分布、月份参检分布、上年同比，
 *       {@link #annualSave} 落 {@code ent_annual_report} 快照可回溯；</li>
 *   <li><b>异常率趋势</b>：{@link #trend} 按月给出参检、异常人数、异常率、高危（星标≥2）人数、
 *       人均诊断数；</li>
 *   <li><b>职业健康合规（GBZ 口径）</b>：{@link #occCompliance} 按单位算应检/实检/缺检、
 *       阶段覆盖（上岗前/在岗/离岗/应急）、危害因素、复查到期，并按
 *       {@code pe_occ_disease} 职业病名与 GBZ 188 禁忌证词库比对总检诊断，分出
 *       「疑似职业病相关异常」「职业禁忌证相关异常」；</li>
 *   <li><b>续约预警</b>：{@link #renewalScan} 按合同到期天数分级（正常/关注/紧急/已到期），
 *       落 {@code ent_renewal_alert} 并对紧急与已到期推站内消息（模板 {@code RENEWAL_ALERT}），
 *       {@link #renewalHandle} 记跟进状态。</li>
 * </ol>
 *
 * <p>注意：本库 {@code ent_annual_report} / {@code ent_renewal_alert} 的 id 不走自增，
 * 由 {@link #nextId} 在应用侧生成并显式写入。</p>
 *
 * @author hms
 */
@Service
public class EnterpriseOpsService {

    private static final Logger log = LoggerFactory.getLogger(EnterpriseOpsService.class);

    public static final String TPL_RENEWAL = "RENEWAL_ALERT";
    public static final int CH_SITE = 4;

    /** GBZ 188 常见职业禁忌证关键词（用于把总检诊断归到「禁忌证相关异常」）。 */
    private static final List<String> CONTRA_WORDS = List.of(
            "贫血", "高血压", "糖尿病", "听力损失", "听力下降", "听力减退", "肺结核", "活动性肝炎",
            "肝功能异常", "肾功能不全", "心脏病", "冠心病", "血液病", "白细胞减少", "癫痫", "精神",
            "白内障", "哮喘", "慢性阻塞性肺", "周围神经", "甲状腺功能", "重度视力", "色盲", "心律失常");

    /** 低于该长度的高频词不参与职业病名匹配，避免「皮炎」这类词误命中一大片。 */
    private static final int MIN_OCC_WORD = 3;

    private final JdbcTemplate jdbc;
    private final MessageGateway gateway;

    public EnterpriseOpsService(JdbcTemplate jdbc, MessageGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    /* ==================================================================== 1. 总览 */

    public Map<String, Object> overview(int year) {
        Map<String, Object> out = new LinkedHashMap<>();
        int y = year <= 0 ? LocalDate.now().getYear() : year;

        Map<String, Map<String, Object>> units = unitBase(y);
        long personTotal = 0, examinedTotal = 0, finishedTotal = 0, occTotal = 0;
        for (Map<String, Object> u : units.values()) {
            personTotal += l(u.get("personTotal"));
            examinedTotal += l(u.get("examinedTotal"));
            finishedTotal += l(u.get("finishedTotal"));
            occTotal += l(u.get("occTotal"));
        }
        Map<String, Map<String, Object>> diag = diagByUnit(y);
        long diagTotal = 0, diagPerson = 0, highPerson = 0;
        for (Map<String, Object> d : diag.values()) {
            diagTotal += l(d.get("diagTotal"));
            diagPerson += l(d.get("diagPerson"));
            highPerson += l(d.get("highPerson"));
        }

        List<Map<String, Object>> contracts = contracts();
        long active = 0, expireSoon = 0, expired = 0, amount = 0;
        for (Map<String, Object> c : contracts) {
            int dl = i(c.get("daysLeft"), 0);
            if (dl < 0) expired++;
            else if (dl <= 30) expireSoon++;
            else active++;
            amount += l(c.get("contractAmount"));
        }
        Long pending = queryLong("SELECT COUNT(*) FROM ent_renewal_alert WHERE institution_id=1"
                + " AND alert_level>=3 AND handle_status=1", 0L);

        out.put("year", y);
        out.put("unitTotal", units.size());
        out.put("personTotal", personTotal);
        out.put("examinedTotal", examinedTotal);
        out.put("finishedTotal", finishedTotal);
        out.put("completeRate", pct(examinedTotal, personTotal));
        out.put("diagTotal", diagTotal);
        out.put("diagPerson", diagPerson);
        out.put("abnormalRate", pct(diagPerson, examinedTotal));
        out.put("highPerson", highPerson);
        out.put("highRate", pct(highPerson, examinedTotal));
        out.put("occTotal", occTotal);
        out.put("occExamined", queryLong("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0"
                + " AND (IFNULL(exam_stage,'')<>'' OR IFNULL(hazard_factors,'')<>'')"
                + " AND exam_date IS NOT NULL AND YEAR(exam_date)=?", 0L, y));
        out.put("contractActive", active);
        out.put("contractExpireSoon", expireSoon);
        out.put("contractExpired", expired);
        out.put("contractAmount", amount);
        out.put("renewalPending", pending == null ? 0 : pending);
        out.put("reportTotal", queryLong("SELECT COUNT(*) FROM ent_annual_report WHERE status=1", 0L));
        return out;
    }

    /* ==================================================================== 2. 团体运营列表 */

    public Map<String, Object> units(String keyword, int year, int current, int size) {
        return units(keyword, year, current, size, "examined");
    }

    /**
     * 团体运营单位列表。
     *
     * @param sort examined=按已检人数（默认） person=按应检人数 rate=按异常率 days=按合同剩余天数
     */
    public Map<String, Object> units(String keyword, int year, int current, int size, String sort) {
        int y = year <= 0 ? LocalDate.now().getYear() : year;
        Map<String, Map<String, Object>> base = unitBase(y);
        Map<String, Map<String, Object>> diag = diagByUnit(y);
        Map<String, Map<String, Object>> contractByUnit = contractByUnit(contracts());

        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : base.entrySet()) {
            String unitId = e.getKey();
            Map<String, Object> u = new LinkedHashMap<>(e.getValue());
            u.put("unitId", unitId);

            Map<String, Object> d = diag.get(unitId);
            long diagTotal = d == null ? 0 : l(d.get("diagTotal"));
            long diagPerson = d == null ? 0 : l(d.get("diagPerson"));
            long highPerson = d == null ? 0 : l(d.get("highPerson"));
            long personTotal = l(u.get("personTotal"));
            long examined = l(u.get("examinedTotal"));

            u.put("diagTotal", diagTotal);
            u.put("diagPerson", diagPerson);
            u.put("highPerson", highPerson);
            u.put("completeRate", pct(examined, personTotal));
            u.put("abnormalRate", pct(diagPerson, examined));
            u.put("highRate", pct(highPerson, examined));
            u.put("avgDiag", examined == 0 ? 0D : Math.round(diagTotal * 100D / examined) / 100D);

            Map<String, Object> c = contractByUnit.get(unitId);
            if (c != null) {
                u.putAll(c);
                int dl = i(c.get("daysLeft"), 0);
                u.put("renewalLevel", dl < 0 ? 4 : (dl <= 30 ? 3 : (dl <= 90 ? 2 : 1)));
            } else {
                u.put("contractId", "");
                u.put("contractNo", "");
                u.put("contractName", "");
                u.put("startDate", "");
                u.put("endDate", "");
                u.put("daysLeft", null);
                u.put("contractAmount", 0D);
                u.put("renewalLevel", 0);
            }
            enrichUnitProfile(u, unitId);
            u.putAll(annualMeta(unitId, y));
            list.add(u);
        }

        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            List<Map<String, Object>> keep = new ArrayList<>();
            for (Map<String, Object> u : list) {
                String joined = s(u.get("unitId")) + s(u.get("unitCode")) + s(u.get("unitName")) + s(u.get("contractNo"));
                if (joined.contains(kw)) keep.add(u);
            }
            list = keep;
        }
        String st = sort == null ? "examined" : sort.trim();
        if ("person".equals(st)) {
            list.sort(Comparator.comparingLong((Map<String, Object> m) -> l(m.get("personTotal"))).reversed()
                    .thenComparing(m -> s(m.get("unitName"))));
        } else if ("rate".equals(st)) {
            list.sort(Comparator.comparingDouble((Map<String, Object> m) -> num(m.get("abnormalRate"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> m) -> l(m.get("examinedTotal"))).reversed())
                    .thenComparing(m -> s(m.get("unitName"))));
        } else if ("days".equals(st)) {
            list.sort(Comparator.comparingLong((Map<String, Object> m) ->
                            m.get("daysLeft") == null ? Long.MAX_VALUE / 2 : l(m.get("daysLeft")))
                    .thenComparing(m -> s(m.get("unitName"))));
        } else {
            list.sort(Comparator.comparingLong((Map<String, Object> m) -> l(m.get("examinedTotal"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> m) -> l(m.get("personTotal"))).reversed())
                    .thenComparing(m -> s(m.get("unitName"))));
        }
        return page(list, current, size);
    }

    /* ==================================================================== 3. 团体健康年报 */

    public Map<String, Object> annual(String unitId, int year) {
        int y = year <= 0 ? LocalDate.now().getYear() : year;
        List<Map<String, Object>> ps = rows("SELECT p.person_id AS personId, p.pe_no AS peNo, p.name, p.sex_flag AS sexFlag,"
                + " p.age, IFNULL(p.dept_name,'') AS dept, IFNULL(p.exam_stage,'') AS stage,"
                + " IFNULL(p.hazard_factors,'') AS hazards, IFNULL(p.hazard_factor,'') AS hazard,"
                + " p.exam_date AS examDate, p.person_status AS personStatus, IFNULL(p.sex_name,'') AS sexName"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND p.unit_id=? AND p.exam_date IS NOT NULL"
                + " AND YEAR(p.exam_date)=?", unitId, y);
        List<Map<String, Object>> diags = rows("SELECT d.visit_no AS visitNo, d.diag_name AS diagName, d.star,"
                + " IFNULL(d.dept_name,'') AS dept, d.suggestion" + " FROM general_check_diagnosis d"
                + " JOIN pe_person p ON p.pe_no=d.visit_no AND IFNULL(p.is_deleted,0)=0"
                + " WHERE p.unit_id=? AND YEAR(p.exam_date)=? AND IFNULL(d.report_flag,1)=1"
                + " ORDER BY d.star DESC, d.sort_no", unitId, y);
        long personTotal = queryLong("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND unit_id=?", 0L, unitId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unitId", unitId);
        out.put("year", y);
        out.put("unitName", queryString("SELECT IFNULL(MAX(work_unit),'') FROM pe_person WHERE unit_id=?", unitId));
        out.put("unitCode", queryString("SELECT IFNULL(MAX(unit_code),'') FROM pe_person WHERE unit_id=?", unitId));
        enrichUnitProfile(out, unitId);

        Map<String, Object> contract = contractByUnit(contracts()).get(unitId);
        out.put("contractNo", contract == null ? "" : s(contract.get("contractNo")));
        out.put("contractName", contract == null ? "" : s(contract.get("contractName")));
        out.put("contractEnd", contract == null ? "" : s(contract.get("endDate")));
        out.put("contractAmount", contract == null ? 0D : l(contract.get("contractAmount")));

        int examined = ps.size();
        long diagPerson = diags.stream().map(d -> s(d.get("visitNo"))).distinct().count();
        out.put("personTotal", personTotal);
        out.put("examinedTotal", examined);
        out.put("completeRate", pct(examined, personTotal));
        out.put("diagTotal", diags.size());
        out.put("diagPerson", diagPerson);
        out.put("abnormalRate", pct(diagPerson, examined));
        out.put("avgDiag", examined == 0 ? 0D : Math.round(diags.size() * 100D / examined) / 100D);

        Map<String, Integer> sex = new LinkedHashMap<>();
        sex.put("男", 0);
        sex.put("女", 0);
        Map<String, Integer> ageBand = new LinkedHashMap<>();
        for (String k : List.of("29 岁以下", "30-39 岁", "40-49 岁", "50-59 岁", "60 岁以上")) ageBand.put(k, 0);
        int male = 0, female = 0;
        for (Map<String, Object> p : ps) {
            if ("2".equals(s(p.get("sexFlag")))) {
                female++;
                sex.put("女", sex.get("女") + 1);
            } else {
                male++;
                sex.put("男", sex.get("男") + 1);
            }
            int age = i(p.get("age"), 0);
            String band = age < 30 ? "29 岁以下" : (age < 40 ? "30-39 岁" : (age < 50 ? "40-49 岁" : (age < 60 ? "50-59 岁" : "60 岁以上")));
            ageBand.put(band, ageBand.get(band) + 1);
        }
        out.put("male", male);
        out.put("female", female);
        out.put("genderDist", mapList(sex));
        out.put("ageDist", mapList(ageBand));

        Map<String, Integer> starBand = new LinkedHashMap<>();
        starBand.put("无异常", 0);
        starBand.put("1 星", 0);
        starBand.put("2 星", 0);
        starBand.put("3 星", 0);
        Map<String, Integer> maxStar = new LinkedHashMap<>();
        for (Map<String, Object> d : diags) {
            String no = s(d.get("visitNo"));
            int st = i(d.get("star"), 1);
            maxStar.merge(no, st, Math::max);
        }
        for (int st : maxStar.values()) starBand.put(st >= 3 ? "3 星" : (st == 2 ? "2 星" : "1 星"), starBand.get(st >= 3 ? "3 星" : (st == 2 ? "2 星" : "1 星")) + 1);
        starBand.put("无异常", Math.max(0, examined - maxStar.size()));
        out.put("starDist", mapList(starBand));
        out.put("highPerson", maxStar.values().stream().filter(st -> st >= 2).count());
        out.put("highRate", pct(maxStar.values().stream().filter(st -> st >= 2).count(), examined));

        Map<String, Integer> diagCount = new LinkedHashMap<>();
        Map<String, Integer> deptCount = new LinkedHashMap<>();
        for (Map<String, Object> d : diags) {
            diagCount.merge(s(d.get("diagName")), 1, Integer::sum);
            String dept = s(d.get("dept"));
            if (!dept.isEmpty()) deptCount.merge(dept, 1, Integer::sum);
        }
        out.put("diagTop", topList(diagCount, 15, examined, "name", "personCount", "rate"));
        out.put("deptTop", topList(deptCount, 10, examined, "name", "count", "rate"));

        Map<String, Integer> monthCount = new LinkedHashMap<>();
        for (int m = 1; m <= 12; m++) monthCount.put(m < 10 ? "0" + m : String.valueOf(m), 0);
        for (Map<String, Object> p : ps) {
            String md = s(p.get("examDate"));
            if (md.length() >= 7) {
                String mm = md.substring(5, 7);
                monthCount.computeIfPresent(mm, (k, v) -> v + 1);
            }
        }
        out.put("monthDist", mapList(monthCount));

        out.putAll(occBlock(unitId, y));
        out.put("suspectedList", occSuspected(unitId, y, 20));

        Map<String, Object> prev = new LinkedHashMap<>();
        long prevExamined = queryLong("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND unit_id=?"
                + " AND exam_date IS NOT NULL AND YEAR(exam_date)=?", 0L, unitId, y - 1);
        long prevPerson = queryLong("SELECT COUNT(*) FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no"
                + " WHERE p.unit_id=? AND YEAR(p.exam_date)=? AND IFNULL(d.report_flag,1)=1", 0L, unitId, y - 1);
        long prevDiagPerson = queryLong("SELECT COUNT(DISTINCT d.visit_no) FROM general_check_diagnosis d"
                + " JOIN pe_person p ON p.pe_no=d.visit_no WHERE p.unit_id=? AND YEAR(p.exam_date)=?"
                + " AND IFNULL(d.report_flag,1)=1", 0L, unitId, y - 1);
        prev.put("year", y - 1);
        prev.put("examinedTotal", prevExamined);
        prev.put("diagTotal", prevPerson);
        prev.put("diagPerson", prevDiagPerson);
        prev.put("abnormalRate", pct(prevDiagPerson, prevExamined));
        prev.put("examinedDelta", examined - prevExamined);
        prev.put("rateDelta", round2(pct(diagPerson, examined) - pct(prevDiagPerson, prevExamined)));
        out.put("prevYear", prev);

        out.put("generatedAt", java.time.LocalDateTime.now().toString().substring(0, 19).replace('T', ' '));
        return out;
    }

    /** 保存（或覆盖）单位年度年报快照，返回快照 id 与是否新建。 */
    public Map<String, Object> annualSave(String unitId, int year, long userId) {
        Map<String, Object> data = annual(unitId, year);
        int y = i(data.get("year"), LocalDate.now().getYear());
        String json = toJson(data);

        List<Map<String, Object>> ex = rows("SELECT id FROM ent_annual_report WHERE institution_id=1"
                + " AND unit_id=? AND report_year=?", unitId, y);
        boolean created = ex.isEmpty();
        long id;
        if (created) {
            id = nextId("ent_annual_report");
            final long fid = id;
            final String fJson = json;
            final Map<String, Object> d = data;
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO ent_annual_report(id, institution_id, unit_id,"
                        + " unit_code, unit_name, report_year, contract_id, contract_no, person_total, examined_total,"
                        + " complete_rate, abnormal_total, abnormal_rate, high_risk_total, occ_total, occ_examined,"
                        + " occ_abnormal, data_json, status, generated_at, generated_by, created_at, updated_at)"
                        + " VALUES(?,1,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,NOW(),?,NOW(),NOW())",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, fid);
                ps.setString(2, unitId);
                ps.setString(3, s(d.get("unitCode")));
                ps.setString(4, s(d.get("unitName")));
                ps.setInt(5, y);
                ps.setString(6, s(d.get("contractId")));
                ps.setString(7, s(d.get("contractNo")));
                ps.setInt(8, i(d.get("personTotal"), 0));
                ps.setInt(9, i(d.get("examinedTotal"), 0));
                ps.setBigDecimal(10, big(pct(i(d.get("examinedTotal"), 0), i(d.get("personTotal"), 0))));
                ps.setInt(11, i(d.get("diagPerson"), 0));
                ps.setBigDecimal(12, big(num(d.get("abnormalRate"))));
                ps.setInt(13, i(d.get("highPerson"), 0));
                ps.setInt(14, i(d.get("occTotal"), 0));
                ps.setInt(15, i(d.get("occExamined"), 0));
                ps.setInt(16, i(d.get("occAbnormal"), 0));
                ps.setString(17, fJson);
                ps.setLong(18, userId);
                return ps;
            }, new GeneratedKeyHolder());
        } else {
            id = l(ex.get(0).get("id"));
            final String fJson = json;
            final Map<String, Object> d = data;
            jdbc.update("UPDATE ent_annual_report SET unit_code=?, unit_name=?, contract_id=?, contract_no=?,"
                            + " person_total=?, examined_total=?, complete_rate=?, abnormal_total=?, abnormal_rate=?,"
                            + " high_risk_total=?, occ_total=?, occ_examined=?, occ_abnormal=?, data_json=?, status=1,"
                            + " generated_at=NOW(), generated_by=?, updated_at=NOW() WHERE id=?",
                    s(d.get("unitCode")), s(d.get("unitName")), s(d.get("contractId")), s(d.get("contractNo")),
                    i(d.get("personTotal"), 0), i(d.get("examinedTotal"), 0),
                    big(pct(i(d.get("examinedTotal"), 0), i(d.get("personTotal"), 0))),
                    i(d.get("diagPerson"), 0), big(num(d.get("abnormalRate"))), i(d.get("highPerson"), 0),
                    i(d.get("occTotal"), 0), i(d.get("occExamined"), 0), i(d.get("occAbnormal"), 0), fJson,
                    userId, id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("created", created);
        out.put("unitName", data.get("unitName"));
        out.put("year", y);
        out.put("examinedTotal", data.get("examinedTotal"));
        out.put("abnormalRate", data.get("abnormalRate"));
        return out;
    }

    public Map<String, Object> annualPage(int year, String keyword, int current, int size) {
        StringBuilder where = new StringBuilder(" WHERE r.status=1");
        List<Object> args = new ArrayList<>();
        if (year > 0) {
            where.append(" AND r.report_year=?");
            args.add(year);
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (IFNULL(r.unit_name,'') LIKE ? OR IFNULL(r.unit_code,'') LIKE ? OR IFNULL(r.contract_no,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long total = queryLong("SELECT COUNT(*) FROM ent_annual_report r" + where, 0L, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (Math.max(1, current) - 1) * Math.max(1, size)));
        pageArgs.add(Math.min(200, Math.max(1, size)));
        List<Map<String, Object>> list = rows("SELECT r.id, IFNULL(r.unit_code,'') AS unitCode,"
                + " IFNULL(r.unit_name,'') AS unitName, r.report_year AS reportYear, IFNULL(r.contract_no,'') AS contractNo,"
                + " r.person_total AS personTotal, r.examined_total AS examinedTotal, r.complete_rate AS completeRate,"
                + " r.abnormal_total AS abnormalTotal, r.abnormal_rate AS abnormalRate, r.high_risk_total AS highRiskTotal,"
                + " r.occ_total AS occTotal, r.occ_examined AS occExamined, r.occ_abnormal AS occAbnormal,"
                + " DATE_FORMAT(r.generated_at,'%Y-%m-%d %H:%i') AS generatedAt"
                + " FROM ent_annual_report r" + where + " ORDER BY r.report_year DESC, r.id DESC LIMIT ?,?", pageArgs.toArray());
        for (Map<String, Object> m : list) m.put("id", String.valueOf(l(m.get("id"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", current);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> annualDetail(long id) {
        Map<String, Object> row = one("SELECT id, IFNULL(data_json,'') AS dataJson FROM ent_annual_report WHERE id=?", id);
        if (row == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("data", fromJson(s(row.get("dataJson"))));
        return out;
    }

    public int annualDelete(long id) {
        return jdbc.update("UPDATE ent_annual_report SET status=9, updated_at=NOW() WHERE id=?", id);
    }

    /* ==================================================================== 4. 异常率趋势 */

    public Map<String, Object> trend(int year) {
        int y = year <= 0 ? LocalDate.now().getYear() : year;
        Map<String, Map<String, Object>> byMonth = new LinkedHashMap<>();
        for (int m = 1; m <= 12; m++) {
            String key = y + "-" + (m < 10 ? "0" + m : String.valueOf(m));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", key);
            row.put("examined", 0L);
            row.put("finished", 0L);
            row.put("diagPerson", 0L);
            row.put("diagTotal", 0L);
            row.put("highPerson", 0L);
            byMonth.put(key, row);
        }
        List<Map<String, Object>> exam = rows("SELECT DATE_FORMAT(p.exam_date,'%Y-%m') AS month, COUNT(*) AS examined,"
                + " SUM(CASE WHEN p.person_status>=30 THEN 1 ELSE 0 END) AS finished"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND p.exam_date IS NOT NULL"
                + " AND YEAR(p.exam_date)=? GROUP BY month", y);
        for (Map<String, Object> e : exam) {
            Map<String, Object> row = byMonth.get(s(e.get("month")));
            if (row != null) {
                row.put("examined", l(e.get("examined")));
                row.put("finished", l(e.get("finished")));
            }
        }
        List<Map<String, Object>> diag = rows("SELECT DATE_FORMAT(p.exam_date,'%Y-%m') AS month,"
                + " COUNT(DISTINCT d.visit_no) AS diagPerson, COUNT(*) AS diagTotal,"
                + " COUNT(DISTINCT CASE WHEN d.star>=2 THEN d.visit_no END) AS highPerson"
                + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no AND IFNULL(p.is_deleted,0)=0"
                + " WHERE IFNULL(d.report_flag,1)=1 AND YEAR(p.exam_date)=? GROUP BY month", y);
        for (Map<String, Object> d : diag) {
            Map<String, Object> row = byMonth.get(s(d.get("month")));
            if (row != null) {
                row.put("diagPerson", l(d.get("diagPerson")));
                row.put("diagTotal", l(d.get("diagTotal")));
                row.put("highPerson", l(d.get("highPerson")));
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        long sumExam = 0, sumDiag = 0, sumHigh = 0;
        for (Map<String, Object> row : byMonth.values()) {
            long ex = l(row.get("examined"));
            long dp = l(row.get("diagPerson"));
            long hp = l(row.get("highPerson"));
            row.put("abnormalRate", pct(dp, ex));
            row.put("highRate", pct(hp, ex));
            row.put("avgDiag", ex == 0 ? 0D : round2(l(row.get("diagTotal")) * 1D / ex));
            list.add(row);
            sumExam += ex;
            sumDiag += dp;
            sumHigh += hp;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("year", y);
        out.put("months", list);
        out.put("examinedTotal", sumExam);
        out.put("diagPerson", sumDiag);
        out.put("highPerson", sumHigh);
        out.put("abnormalRate", pct(sumDiag, sumExam));
        out.put("years", queryList("SELECT DISTINCT YEAR(exam_date) AS y FROM pe_person WHERE exam_date IS NOT NULL"
                + " AND IFNULL(is_deleted,0)=0 ORDER BY y DESC"));
        return out;
    }

    /* ==================================================================== 5. 职业健康合规（GBZ） */

    public Map<String, Object> occCompliance(int year, String keyword, int current, int size) {
        int y = year <= 0 ? LocalDate.now().getYear() : year;
        List<Map<String, Object>> units = rows("SELECT p.unit_id AS unitId, IFNULL(MAX(p.unit_code),'') AS unitCode,"
                + " IFNULL(MAX(p.work_unit),'') AS unitName, COUNT(*) AS occTotal,"
                + " SUM(CASE WHEN p.exam_date IS NOT NULL THEN 1 ELSE 0 END) AS occExamined,"
                + " COUNT(DISTINCT IFNULL(p.exam_stage,'')) AS stageCount"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND IFNULL(p.unit_id,'')<>''"
                + " AND (IFNULL(p.exam_stage,'')<>'' OR IFNULL(p.hazard_factors,'')<>'')"
                + " AND (p.exam_date IS NULL OR YEAR(p.exam_date)=?) GROUP BY p.unit_id", y);
        String kw = keyword == null ? "" : keyword.trim();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> u : units) {
            String unitId = s(u.get("unitId"));
            Map<String, Object> row = new LinkedHashMap<>(u);
            row.put("unitId", unitId);
            enrichUnitProfile(row, unitId);
            long occTotal = l(u.get("occTotal"));
            long occExamined = l(u.get("occExamined"));
            Map<String, Object> occ = occBlock(unitId, y);
            row.put("occMissing", Math.max(0, occTotal - occExamined));
            row.put("completeRate", pct(occExamined, occTotal));
            row.put("stageCount", l(u.get("stageCount")));
            row.put("stageCover", Math.min(4, l(u.get("stageCount"))));
            row.put("factorCount", occ.get("factorCount"));
            row.put("suspected", occ.get("suspected"));
            row.put("contraindication", occ.get("contraindication"));
            row.put("occAbnormal", occ.get("occAbnormal"));
            row.put("reexamDue", occ.get("reexamDue"));
            row.put("reviewOverdue", occ.get("reviewOverdue"));
            row.put("factorTop", occ.get("factorTop"));
            row.put("stageDist", occ.get("stageDist"));
            long risk = 0;
            if (occTotal > 0) risk += Math.round((occTotal - occExamined) * 40.0 / occTotal);
            risk += Math.min(30, l(occ.get("suspected")) * 10);
            risk += Math.min(30, l(occ.get("reviewOverdue")) * 2);
            row.put("riskScore", risk);
            row.put("riskLevel", risk >= 60 ? 3 : (risk >= 30 ? 2 : (risk > 0 ? 1 : 0)));
            if (!kw.isEmpty()) {
                String joined = unitId + s(row.get("unitCode")) + s(row.get("unitName"));
                if (!joined.contains(kw)) continue;
            }
            list.add(row);
        }
        list.sort(Comparator.comparingLong((Map<String, Object> m) -> l(m.get("riskScore"))).reversed()
                .thenComparing(m -> s(m.get("unitName"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.putAll(page(list, current, size));
        out.put("year", y);
        out.put("summary", occSummaryAll(y));
        return out;
    }

    /** 缺检/待复查名单（单位维度）。 */
    public Map<String, Object> occMissing(String unitId, int year, String scope, int current, int size) {
        int y = year <= 0 ? LocalDate.now().getYear() : year;
        List<Map<String, Object>> persons = occPersons(unitId, y);
        List<Map<String, Object>> list = new ArrayList<>();
        String sc = scope == null ? "" : scope;
        for (Map<String, Object> p : persons) {
            boolean missing = !"1".equals(s(p.get("examined")));
            if ("missing".equals(sc) && !missing) continue;
            if ("review".equals(sc) && !"1".equals(s(p.get("reviewDue")))) continue;
            if ("suspected".equals(sc) && !"1".equals(s(p.get("suspected")))) continue;
            list.add(p);
        }
        Map<String, Object> out = page(list, current, size);
        out.put("unitId", unitId);
        out.put("year", y);
        out.put("scope", sc);
        return out;
    }

    /* ==================================================================== 6. 续约预警 */

    public Map<String, Object> renewalPage(String keyword, int level, int handleStatus, int current, int size) {
        StringBuilder where = new StringBuilder(" WHERE institution_id=1");
        List<Object> args = new ArrayList<>();
        if (level > 0) {
            where.append(" AND alert_level=?");
            args.add(level);
        }
        if (handleStatus > 0) {
            where.append(" AND handle_status=?");
            args.add(handleStatus);
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (IFNULL(unit_name,'') LIKE ? OR IFNULL(contract_no,'') LIKE ? OR IFNULL(contract_name,'') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long total = queryLong("SELECT COUNT(*) FROM ent_renewal_alert" + where, 0L, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(Math.max(0, (Math.max(1, current) - 1) * Math.max(1, size)));
        pageArgs.add(Math.min(200, Math.max(1, size)));
        List<Map<String, Object>> list = rows("SELECT id, contract_id AS contractId, IFNULL(contract_no,'') AS contractNo,"
                + " IFNULL(contract_name,'') AS contractName, IFNULL(unit_name,'') AS unitName, IFNULL(unit_id,'') AS unitId,"
                + " DATE_FORMAT(start_date,'%Y-%m-%d') AS startDate, DATE_FORMAT(end_date,'%Y-%m-%d') AS endDate,"
                + " days_left AS daysLeft, alert_level AS alertLevel, person_total AS personTotal,"
                + " examined_total AS examinedTotal, complete_rate AS completeRate, amount, received_amount AS receivedAmount,"
                + " handle_status AS handleStatus, IFNULL(remark,'') AS remark,"
                + " DATE_FORMAT(handle_time,'%Y-%m-%d %H:%i') AS handleTime,"
                + " DATE_FORMAT(last_push_time,'%Y-%m-%d %H:%i') AS lastPushTime,"
                + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS createdAt"
                + " FROM ent_renewal_alert" + where + " ORDER BY alert_level DESC, days_left ASC LIMIT ?,?",
                pageArgs.toArray());
        for (Map<String, Object> m : list) m.put("id", String.valueOf(l(m.get("id"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", current);
        out.put("size", size);
        out.put("summary", renewalSummary());
        return out;
    }

    /** 刷新续约预警：扫未删合同算到期天数与分级，紧急/已到期推站内消息（当天只推一次）。 */
    public Map<String, Object> renewalScan(int warnDays) {
        int warn = warnDays <= 0 ? 90 : warnDays;
        List<Map<String, Object>> contracts = contracts();
        int inserted = 0, updated = 0, pushed = 0;
        for (Map<String, Object> c : contracts) {
            String contractId = s(c.get("contractId"));
            if (contractId.isEmpty()) continue;
            int daysLeft = i(c.get("daysLeft"), 0);
            int level = daysLeft < 0 ? 4 : (daysLeft <= 30 ? 3 : (daysLeft <= warn ? 2 : 1));
            long companyId = l(c.get("companyId"));
            Map<String, Object> stat = one("SELECT COUNT(*) AS personTotal,"
                    + " SUM(CASE WHEN exam_date IS NOT NULL THEN 1 ELSE 0 END) AS examinedTotal"
                    + " FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND contract_id=?", contractId);
            long personTotal = stat == null ? 0 : l(stat.get("personTotal"));
            long examinedTotal = stat == null ? 0 : l(stat.get("examinedTotal"));
            if (personTotal == 0) {
                /* 名单未挂合同时按单位回退统计，避免把整个单位的重复算到每份合同上。 */
                Map<String, Object> byUnit = one("SELECT COUNT(*) AS personTotal,"
                        + " SUM(CASE WHEN exam_date IS NOT NULL THEN 1 ELSE 0 END) AS examinedTotal"
                        + " FROM pe_person WHERE IFNULL(is_deleted,0)=0 AND unit_id=?", String.valueOf(companyId));
                personTotal = byUnit == null ? 0 : l(byUnit.get("personTotal"));
                examinedTotal = byUnit == null ? 0 : l(byUnit.get("examinedTotal"));
            }
            String unitId = String.valueOf(companyId);
            String unitName = queryString("SELECT IFNULL(MAX(work_unit),'') FROM pe_person WHERE unit_id=?", unitId);
            if (unitName.isEmpty()) unitName = s(c.get("contractName"));

            List<Map<String, Object>> ex = rows("SELECT id FROM ent_renewal_alert WHERE institution_id=1 AND contract_id=?", contractId);
            final String fUnitId = unitId;
            final String fUnitName = unitName;
            final long fPerson = personTotal;
            final long fExamined = examinedTotal;
            final long fCompany = companyId;
            final int fDays = daysLeft;
            final int fLevel = level;
            final Map<String, Object> fc = c;
            if (ex.isEmpty()) {
                long id = nextId("ent_renewal_alert");
                jdbc.update("INSERT INTO ent_renewal_alert(id, institution_id, contract_id, contract_no, contract_name,"
                                + " company_id, unit_id, unit_name, start_date, end_date, days_left, alert_level,"
                                + " person_total, examined_total, complete_rate, amount, received_amount, handle_status,"
                                + " created_at, updated_at) VALUES(?,1,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,NOW(),NOW())",
                        id, contractId, s(fc.get("contractNo")), s(fc.get("contractName")), fCompany, fUnitId, fUnitName,
                        sqlDate(s(fc.get("startDate"))), sqlDate(s(fc.get("endDate"))), fDays, fLevel,
                        fPerson, fExamined, big(pct(fExamined, fPerson)), big(num(fc.get("contractAmount"))),
                        big(num(fc.get("receivedAmount"))));
                inserted++;
            } else {
                jdbc.update("UPDATE ent_renewal_alert SET contract_no=?, contract_name=?, company_id=?, unit_id=?,"
                                + " unit_name=?, start_date=?, end_date=?, days_left=?, alert_level=?, person_total=?,"
                                + " examined_total=?, complete_rate=?, amount=?, received_amount=?, updated_at=NOW()"
                                + " WHERE institution_id=1 AND contract_id=?",
                        s(fc.get("contractNo")), s(fc.get("contractName")), fCompany, fUnitId, fUnitName,
                        sqlDate(s(fc.get("startDate"))), sqlDate(s(fc.get("endDate"))), fDays, fLevel,
                        fPerson, fExamined, big(pct(fExamined, fPerson)), big(num(fc.get("contractAmount"))),
                        big(num(fc.get("receivedAmount"))), contractId);
                updated++;
            }
            if (level >= 3) {
                Map<String, Object> alert = one("SELECT * FROM ent_renewal_alert WHERE institution_id=1 AND contract_id=?", contractId);
                if (alert != null) {
                    String today = LocalDate.now().toString();
                    String lastPush = s(alert.get("last_push_time"));
                    if (!lastPush.startsWith(today)) {
                        if (pushAlert(alert) > 0) pushed++;
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scanned", contracts.size());
        out.put("inserted", inserted);
        out.put("updated", updated);
        out.put("pushed", pushed);
        out.put("summary", renewalSummary());
        return out;
    }

    public Map<String, Object> renewalHandle(String id, int status, String remark, long userId) {
        long aid = parseLong(id);
        if (aid <= 0) return null;
        if (status < 1 || status > 5) status = 1;
        int n = jdbc.update("UPDATE ent_renewal_alert SET handle_status=?, remark=?, handle_by=?, handle_time=NOW(),"
                + " updated_at=NOW() WHERE id=?", status, remark, userId, aid);
        if (n == 0) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(aid));
        out.put("handleStatus", status);
        return out;
    }

    public Map<String, Object> renewalPush(String id) {
        long aid = parseLong(id);
        Map<String, Object> alert = one("SELECT * FROM ent_renewal_alert WHERE id=?", aid);
        if (alert == null) return null;
        int pushed = pushAlert(alert);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(aid));
        out.put("pushed", pushed);
        return out;
    }

    /* ==================================================================== 7. 职业健康内部块 */

    private Map<String, Object> occBlock(String unitId, int year) {
        List<Map<String, Object>> persons = occPersons(unitId, year);
        long total = persons.size();
        long examined = 0, suspected = 0, contra = 0, abnormal = 0, reviewDue = 0, reviewOverdue = 0;
        Map<String, Integer> stage = new LinkedHashMap<>();
        for (String k : List.of("上岗前", "在岗期间", "离岗时", "应急")) stage.put(k, 0);
        Map<String, Integer> factors = new LinkedHashMap<>();
        for (Map<String, Object> p : persons) {
            if ("1".equals(s(p.get("examined")))) examined++;
            if ("1".equals(s(p.get("suspected")))) suspected++;
            if ("1".equals(s(p.get("contra")))) contra++;
            if ("1".equals(s(p.get("abnormal")))) abnormal++;
            if ("1".equals(s(p.get("reviewDue")))) reviewDue++;
            int od = i(p.get("overdueDays"), 0);
            if (od > 0) reviewOverdue++;
            String st = s(p.get("stage"));
            if (!st.isEmpty()) stage.merge(st, 1, Integer::sum);
            for (String f : s(p.get("hazards")).split("[,，、;；]")) {
                String name = f.trim();
                if (!name.isEmpty()) factors.merge(name, 1, Integer::sum);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("occTotal", total);
        out.put("occExamined", examined);
        out.put("occMissing", Math.max(0, total - examined));
        out.put("occAbnormal", abnormal);
        out.put("suspected", suspected);
        out.put("contraindication", contra);
        out.put("reviewDue", reviewDue);
        out.put("reviewOverdue", reviewOverdue);
        out.put("stageDist", mapList(stage));
        out.put("factorCount", factors.size());
        out.put("factorTop", topList(factors, 10, total, "name", "personCount", "rate"));
        return out;
    }

    private List<Map<String, Object>> occSuspected(String unitId, int year, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> p : occPersons(unitId, year)) {
            if ("1".equals(s(p.get("suspected"))) || "1".equals(s(p.get("contra")))) {
                out.add(p);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    /** 职业人群明细：应检/实检、阶段、危害因素、复查到期、疑似职业病/禁忌证判定。 */
    private List<Map<String, Object>> occPersons(String unitId, int year) {
        List<Map<String, Object>> persons = rows("SELECT p.pe_no AS peNo, p.name, p.sex_flag AS sexFlag, p.age,"
                + " IFNULL(p.dept_name,'') AS dept, IFNULL(p.exam_stage,'') AS stage,"
                + " IFNULL(p.hazard_factors,'') AS hazards, p.exam_date AS examDate, p.person_status AS personStatus,"
                + " IFNULL(p.phone,'') AS phone"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND p.unit_id=?"
                + " AND (IFNULL(p.exam_stage,'')<>'' OR IFNULL(p.hazard_factors,'')<>'')"
                + " AND (p.exam_date IS NULL OR YEAR(p.exam_date)=?) ORDER BY p.person_id", unitId, year);
        if (persons.isEmpty()) return persons;

        Map<String, List<String>> diagByNo = new LinkedHashMap<>();
        List<Map<String, Object>> diags = rows("SELECT d.visit_no AS visitNo, d.diag_name AS diagName, d.star"
                + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no"
                + " WHERE p.unit_id=? AND IFNULL(d.report_flag,1)=1", unitId);
        Map<String, Integer> maxStar = new LinkedHashMap<>();
        for (Map<String, Object> d : diags) {
            diagByNo.computeIfAbsent(s(d.get("visitNo")), k -> new ArrayList<>()).add(s(d.get("diagName")));
            maxStar.merge(s(d.get("visitNo")), i(d.get("star"), 1), Math::max);
        }
        List<String> occWords = occDiseaseWords();
        Map<String, Integer> cycleByFactor = factorCycle();
        Map<String, String> banByFactor = factorBanText();

        LocalDate today = LocalDate.now();
        for (Map<String, Object> p : persons) {
            String no = s(p.get("peNo"));
            List<String> names = diagByNo.getOrDefault(no, List.of());
            boolean sus = false, con = false;
            String hit = "";
            for (String dn : names) {
                for (String w : occWords) {
                    if (dn.contains(w)) {
                        sus = true;
                        hit = dn;
                        break;
                    }
                }
                if (sus) break;
                for (String w : CONTRA_WORDS) {
                    if (dn.contains(w)) {
                        con = true;
                        hit = dn;
                        break;
                    }
                }
            }
            /* GBZ 口径补充：把诊断核心词（如「血常规」「甲状腺」）反向去查该人危害因素的禁忌证原文，
               原文里出现该词即视为与所接触危害因素相关的禁忌证线索（如苯的「血常规检出有如下异常者」）。 */
            if (!sus && !con) {
                for (String dn : names) {
                    String core = diagCore(dn);
                    if (core.length() < 2) continue;
                    for (String f : s(p.get("hazards")).split("[,，、;；]")) {
                        String text = banByFactor.get(f.trim());
                        if (text != null && text.contains(core)) {
                            con = true;
                            hit = dn + "（" + f.trim() + "）";
                            break;
                        }
                    }
                    if (con) break;
                }
            }
            boolean examined = p.get("examDate") != null;
            p.put("examined", examined ? "1" : "0");
            p.put("abnormal", maxStar.getOrDefault(no, 0) >= 2 ? "1" : "0");
            p.put("maxStar", maxStar.getOrDefault(no, 0));
            p.put("suspected", sus ? "1" : "0");
            p.put("contra", con ? "1" : "0");
            p.put("hitDiagnosis", hit);
            p.put("diagNames", String.join("、", names));
            p.put("sexName", "2".equals(s(p.get("sexFlag"))) ? "女" : "男");

            int cycle = 1;
            for (String f : s(p.get("hazards")).split("[,，、;；]")) {
                Integer c = cycleByFactor.get(f.trim());
                if (c != null) cycle = Math.max(cycle, c);
            }
            p.put("cycleYears", cycle);
            String nextDue = "";
            int overdue = 0;
            if (examined) {
                String ed = s(p.get("examDate"));
                if (ed.length() >= 10) {
                    LocalDate exam = LocalDate.parse(ed.substring(0, 10));
                    LocalDate due = exam.plusMonths(cycle * 12L);
                    nextDue = due.toString();
                    overdue = (int) Math.max(0, ChronoUnit.DAYS.between(due, today));
                }
            }
            p.put("nextDue", nextDue);
            p.put("overdueDays", overdue);
            p.put("reviewDue", examined && !nextDue.isEmpty() ? "1" : "0");
            String status = !examined ? "未检" : (overdue > 0 ? "复查逾期" : (sus ? "疑似职业病" : (con ? "禁忌证相关" : "已检")));
            p.put("statusText", status);
        }
        return persons;
    }

    private List<String> occDiseaseWords() {
        List<Map<String, Object>> rows = rows("SELECT DISTINCT disease_name AS name FROM pe_occ_disease"
                + " WHERE IFNULL(disease_name,'')<>'' AND LENGTH(disease_name)<=20"
                + " AND disease_name NOT LIKE '%检查%' AND disease_name NOT LIKE '%考虑%'"
                + " AND disease_name NOT LIKE '%定期%' AND disease_name NOT LIKE '%应%'");
        List<String> words = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String n = s(r.get("name")).replace("职业性", "").replace("职业", "").trim();
            if (n.length() >= MIN_OCC_WORD && !words.contains(n)) words.add(n);
        }
        return words;
    }

    /** 危害因素 → 在岗期间复查周期（年，取文本里出现的最大年数；「3 个月」按 1 年保底）。 */
    private Map<String, Integer> factorCycle() {
        Map<String, Integer> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = rows("SELECT factor_name AS name, IFNULL(onjob_cycle,'') AS cycle"
                + " FROM pe_occ_factor WHERE IFNULL(status_flag,1)=1 AND IFNULL(factor_name,'')<>''");
        for (Map<String, Object> r : rows) {
            int years = parseCycleYears(s(r.get("cycle")));
            out.put(s(r.get("name")), years);
        }
        return out;
    }

    /** 危害因素 → 禁忌证 + 职业病名原文（GBZ 188 条款文本），用于诊断核心词反向匹配。 */
    private Map<String, String> factorBanText() {
        Map<String, String> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = rows("SELECT factor_name AS name, IFNULL(ban_disease,'') AS ban,"
                + " IFNULL(occ_disease,'') AS occ FROM pe_occ_factor WHERE IFNULL(status_flag,1)=1"
                + " AND IFNULL(factor_name,'')<>''");
        for (Map<String, Object> r : rows) {
            out.put(s(r.get("name")), s(r.get("ban")) + " " + s(r.get("occ")));
        }
        return out;
    }

    /** 诊断名 → 核心词（去掉「异常 / 所见异常 / 增高 / 升高」这类后缀），用于禁忌证原文反向匹配。 */
    private String diagCore(String diagName) {
        String core = s(diagName);
        String[] tails = {"所见异常", "异常", "增高", "升高", "偏低", "降低", "改变", "结节", "肿大"};
        for (String t : tails) {
            if (core.endsWith(t)) {
                core = core.substring(0, core.length() - t.length());
                break;
            }
        }
        return core.trim();
    }

    private int parseCycleYears(String text) {        int best = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*(年|个月|月)").matcher(text);
        while (m.find()) {
            int v = Integer.parseInt(m.group(1));
            String unit = m.group(2);
            int years = unit.equals("年") ? v : Math.max(1, Math.round(v / 12f));
            if (years > best) best = years;
        }
        return best == 0 ? 1 : Math.min(best, 5);
    }

    private Map<String, Object> occSummaryAll(int year) {
        long total = queryLong("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0"
                + " AND (IFNULL(exam_stage,'')<>'' OR IFNULL(hazard_factors,'')<>'')"
                + " AND (exam_date IS NULL OR YEAR(exam_date)=?)", 0L, year);
        long examined = queryLong("SELECT COUNT(*) FROM pe_person WHERE IFNULL(is_deleted,0)=0"
                + " AND (IFNULL(exam_stage,'')<>'' OR IFNULL(hazard_factors,'')<>'')"
                + " AND exam_date IS NOT NULL AND YEAR(exam_date)=?", 0L, year);
        Map<String, Integer> stage = new LinkedHashMap<>();
        for (Map<String, Object> r : rows("SELECT IFNULL(exam_stage,'未填') AS stage, COUNT(*) AS n FROM pe_person"
                + " WHERE IFNULL(is_deleted,0)=0 AND (IFNULL(exam_stage,'')<>'' OR IFNULL(hazard_factors,'')<>'')"
                + " AND (exam_date IS NULL OR YEAR(exam_date)=?) GROUP BY stage ORDER BY n DESC", year)) {
            stage.put(s(r.get("stage")), i(r.get("n"), 0));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("occTotal", total);
        out.put("occExamined", examined);
        out.put("occMissing", Math.max(0, total - examined));
        out.put("completeRate", pct(examined, total));
        out.put("stageDist", mapList(stage));
        return out;
    }

    /* ==================================================================== 8. 基础聚合 */

    private Map<String, Map<String, Object>> unitBase(int year) {
        List<Map<String, Object>> rows = rows("SELECT p.unit_id AS unitId, IFNULL(MAX(p.unit_code),'') AS unitCode,"
                + " IFNULL(MAX(p.work_unit),'') AS unitName, COUNT(*) AS personTotal,"
                + " SUM(CASE WHEN p.exam_date IS NOT NULL THEN 1 ELSE 0 END) AS examinedTotal,"
                + " SUM(CASE WHEN p.person_status>=30 THEN 1 ELSE 0 END) AS finishedTotal,"
                + " SUM(CASE WHEN p.sex_flag='1' THEN 1 ELSE 0 END) AS maleTotal,"
                + " SUM(CASE WHEN p.sex_flag='2' THEN 1 ELSE 0 END) AS femaleTotal,"
                + " SUM(CASE WHEN IFNULL(p.exam_stage,'')<>'' OR IFNULL(p.hazard_factors,'')<>'' THEN 1 ELSE 0 END) AS occTotal,"
                + " DATE_FORMAT(MAX(p.exam_date),'%Y-%m-%d') AS lastExamDate,"
                + " MAX(YEAR(p.exam_date)) AS lastExamYear"
                + " FROM pe_person p WHERE IFNULL(p.is_deleted,0)=0 AND IFNULL(p.unit_id,'')<>''"
                + (year > 0 ? " AND (p.exam_date IS NULL OR YEAR(p.exam_date)=?)" : "")
                + " GROUP BY p.unit_id", year > 0 ? new Object[]{year} : new Object[]{});
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) out.put(s(r.get("unitId")), r);
        return out;
    }

    private Map<String, Map<String, Object>> diagByUnit(int year) {
        List<Map<String, Object>> rows = rows("SELECT p.unit_id AS unitId, COUNT(*) AS diagTotal,"
                + " COUNT(DISTINCT d.visit_no) AS diagPerson,"
                + " COUNT(DISTINCT CASE WHEN d.star>=2 THEN d.visit_no END) AS highPerson,"
                + " SUM(CASE WHEN d.star>=2 THEN 1 ELSE 0 END) AS highStar"
                + " FROM general_check_diagnosis d JOIN pe_person p ON p.pe_no=d.visit_no AND IFNULL(p.is_deleted,0)=0"
                + " WHERE IFNULL(d.report_flag,1)=1 AND IFNULL(p.unit_id,'')<>''"
                + (year > 0 ? " AND YEAR(p.exam_date)=?" : "")
                + " GROUP BY p.unit_id", year > 0 ? new Object[]{year} : new Object[]{});
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) out.put(s(r.get("unitId")), r);
        return out;
    }

    private List<Map<String, Object>> contracts() {
        return rows("SELECT c.id AS contractId, c.company_id AS companyId, c.contract_no AS contractNo,"
                + " c.contract_name AS contractName, DATE_FORMAT(c.start_date,'%Y-%m-%d') AS startDate,"
                + " DATE_FORMAT(c.end_date,'%Y-%m-%d') AS endDate, DATEDIFF(c.end_date, CURDATE()) AS daysLeft,"
                + " c.contract_people AS contractPeople, c.contract_amount AS contractAmount,"
                + " c.received_amount AS receivedAmount, IFNULL(c.exam_type,'') AS examType, IFNULL(c.status,0) AS status"
                + " FROM grp_contract c WHERE IFNULL(c.is_deleted,0)=0");
    }

    private Map<String, Map<String, Object>> contractByUnit(List<Map<String, Object>> contracts) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> c : contracts) {
            String unitId = String.valueOf(l(c.get("companyId")));
            Map<String, Object> exist = out.get(unitId);
            if (exist == null || l(c.get("contractId")) > l(exist.get("contractId"))) out.put(unitId, c);
        }
        return out;
    }

    private void enrichUnitProfile(Map<String, Object> row, String unitId) {
        Map<String, Object> a = one("SELECT IFNULL(name,'') AS orgName, IFNULL(organization_code,'') AS orgCode,"
                + " IFNULL(industry_category,'') AS industry, IFNULL(area,'') AS area,"
                + " IFNULL(contact_name,'') AS contactName, IFNULL(contact_phone,'') AS contactPhone,"
                + " IFNULL(customer_manager,'') AS manager FROM organization_archives WHERE organization_archives_id=?",
                parseLong(unitId));
        if (a == null) {
            row.put("industry", "");
            row.put("area", "");
            row.put("contactName", "");
            row.put("contactPhone", "");
            row.put("manager", "");
            row.put("archived", 0);
            return;
        }
        row.put("industry", s(a.get("industry")));
        row.put("area", s(a.get("area")));
        row.put("contactName", s(a.get("contactName")));
        row.put("contactPhone", s(a.get("contactPhone")));
        row.put("manager", s(a.get("manager")));
        row.put("archived", 1);
    }

    private Map<String, Object> annualMeta(String unitId, int year) {
        Map<String, Object> r = one("SELECT IFNULL(MAX(id),0) AS reportId, MAX(report_year) AS reportYear"
                + " FROM ent_annual_report WHERE institution_id=1 AND unit_id=? AND report_year=? AND status=1", unitId, year);
        Map<String, Object> out = new LinkedHashMap<>();
        long reportId = r == null ? 0 : l(r.get("reportId"));
        out.put("reportId", reportId > 0 ? String.valueOf(reportId) : "");
        out.put("reported", reportId > 0);
        return out;
    }

    private Map<String, Object> renewalSummary() {
        List<Map<String, Object>> rows = rows("SELECT alert_level AS level, COUNT(*) AS n FROM ent_renewal_alert"
                + " WHERE institution_id=1 GROUP BY alert_level");
        long l1 = 0, l2 = 0, l3 = 0, l4 = 0;
        for (Map<String, Object> r : rows) {
            int lv = i(r.get("level"), 0);
            long n = l(r.get("n"));
            if (lv == 1) l1 = n;
            else if (lv == 2) l2 = n;
            else if (lv == 3) l3 = n;
            else if (lv == 4) l4 = n;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("normal", l1);
        out.put("attention", l2);
        out.put("urgent", l3);
        out.put("expired", l4);
        out.put("total", l1 + l2 + l3 + l4);
        out.put("pending", queryLong("SELECT COUNT(*) FROM ent_renewal_alert WHERE institution_id=1"
                + " AND alert_level>=3 AND handle_status=1", 0L));
        return out;
    }

    /* ==================================================================== 9. 推送与写入 */

    private int pushAlert(Map<String, Object> alert) {
        Map<String, Object> tpl = one("SELECT content, title FROM sys_message_template WHERE template_code=?"
                + " AND channel=? AND status=1", TPL_RENEWAL, CH_SITE);
        if (tpl == null) {
            log.warn("续约预警模板 {} 未就绪，跳过推送", TPL_RENEWAL);
            return 0;
        }
        int daysLeft = i(alert.get("days_left"), 0);
        long id = l(alert.get("id"));
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("unitName", s(alert.get("unit_name")));
        vars.put("contractNo", s(alert.get("contract_no")));
        vars.put("endDate", s(alert.get("end_date")));
        vars.put("daysLeft", daysLeft < 0 ? ("已逾期 " + Math.abs(daysLeft) + " 天") : ("剩余 " + daysLeft + " 天"));
        vars.put("personTotal", s(alert.get("person_total")));
        vars.put("examinedTotal", s(alert.get("examined_total")));
        String rendered = render(s(tpl.get("content"), ""), vars);
        final String fVars = MessageGateway.toJson(vars);

        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code=?", "SITE");
        MessageGateway.Result r = cfg == null
                ? MessageGateway.Result.fail("站内通道未初始化", "NONE")
                : gateway.send(cfg, "SITE", "enterprise-ops", rendered, vars);
        final int status = r.ok() ? 1 : 2;
        final String reason = r.ok() ? null : r.message();
        final String third = r.thirdId();
        final String fRendered = rendered;
        final String bizId = String.valueOf(id);
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO sys_message_log(institution_id, template_code,"
                    + " channel, provider, receiver_type, receiver_id, receiver_addr, biz_type, biz_id,"
                    + " content_snapshot, variables, send_by, bill_count, send_status, retry_count, fail_reason,"
                    + " third_msg_id, sent_at, manual_retry_count, created_at, updated_at)"
                    + " VALUES(0,?,?,?,3,NULL,?,?,?,?,?,?,1,?,0,?,?,NOW(),0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, TPL_RENEWAL);
            ps.setInt(2, CH_SITE);
            ps.setString(3, cfg == null ? "NONE" : s(cfg.get("provider")));
            ps.setString(4, "site:enterprise-ops");
            ps.setString(5, "RENEWAL");
            ps.setString(6, bizId);
            ps.setString(7, fRendered);
            ps.setString(8, fVars);
            ps.setString(9, "system");
            ps.setInt(10, status);
            ps.setString(11, reason);
            ps.setString(12, third);
            return ps;
        }, new GeneratedKeyHolder());
        jdbc.update("UPDATE ent_renewal_alert SET last_push_time=NOW(), updated_at=NOW() WHERE id=?", id);
        return status == 1 ? 1 : 0;
    }

    private String render(String tpl, Map<String, String> vars) {
        String out = tpl;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    private synchronized long nextId(String table) {
        Long max = jdbc.queryForObject("SELECT IFNULL(MAX(id),0) FROM " + table, Long.class);
        long base = System.currentTimeMillis() * 1000L;
        long cand = (max == null ? 0L : max + 1L);
        return Math.max(cand, base);
    }

    /* ==================================================================== 10. 通用工具 */

    private List<Map<String, Object>> topList(Map<String, Integer> counter, int limit, long base,
                                              String nameKey, String countKey, String rateKey) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counter.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : entries) {
            if (out.size() >= limit) break;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(nameKey, e.getKey());
            row.put(countKey, e.getValue());
            row.put(rateKey, pct(e.getValue(), base));
            out.add(row);
        }
        return out;
    }

    private List<Map<String, Object>> mapList(Map<String, Integer> map) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", e.getKey());
            row.put("value", e.getValue());
            out.add(row);
        }
        return out;
    }

    private Map<String, Object> page(List<Map<String, Object>> list, int current, int size) {
        int cur = Math.max(1, current);
        int sz = Math.min(200, Math.max(1, size));
        int from = Math.min(list.size(), (cur - 1) * sz);
        int to = Math.min(list.size(), from + sz);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list.subList(from, to));
        out.put("total", (long) list.size());
        out.put("current", cur);
        out.put("size", sz);
        return out;
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("SQL 执行失败: {} | {}", e.getMessage(), sql);
            return new ArrayList<>();
        }
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = rows(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> queryList(String sql, Object... args) {
        return rows(sql, args);
    }

    private Long queryLong(String sql, long def, Object... args) {
        try {
            Long v = jdbc.queryForObject(sql, Long.class, args);
            return v == null ? def : v;
        } catch (Exception e) {
            log.warn("统计失败: {} | {}", e.getMessage(), sql);
            return def;
        }
    }

    private String queryString(String sql, Object... args) {
        Map<String, Object> r = one(sql, args);
        if (r == null) return "";
        Object v = r.values().iterator().next();
        return v == null ? "" : String.valueOf(v);
    }

    private double pct(double part, double base) {
        if (base <= 0) return 0D;
        return Math.round(part * 10000D / base) / 100D;
    }

    private double round2(double v) {
        return Math.round(v * 100D) / 100D;
    }

    private long l(Object o) {
        return parseLong(o);
    }

    private long parseLong(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            String s = String.valueOf(o).trim();
            if (s.isEmpty()) return 0L;
            return Long.parseLong(s.contains(".") ? s.substring(0, s.indexOf('.')) : s);
        } catch (Exception e) {
            return 0L;
        }
    }

    private int i(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Number) return ((Number) o).intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private double num(Object o) {
        if (o == null) return 0D;
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0D;
        }
    }

    private java.math.BigDecimal big(double v) {
        return java.math.BigDecimal.valueOf(round2(v));
    }

    private String s(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private String s(Object o, String def) {
        String v = o == null ? "" : String.valueOf(o);
        return v.isEmpty() ? def : v;
    }

    private java.sql.Date sqlDate(String text) {
        if (text == null || text.length() < 10) return null;
        try {
            return java.sql.Date.valueOf(text.substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }

    /** 极简 JSON 序列化（仅用于年报快照，避免额外依赖）。 */
    @SuppressWarnings("unchecked")
    private String toJson(Object v) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, v);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private void writeJson(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof Number || v instanceof Boolean) {
            sb.append(v);
        } else if (v instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                appendStr(sb, e.getKey());
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object o : (Iterable<Object>) v) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, o);
            }
            sb.append(']');
        } else {
            appendStr(sb, String.valueOf(v));
        }
    }

    private void appendStr(StringBuilder sb, String text) {
        sb.append('"');
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    private Object fromJson(String json) {
        if (json == null || json.trim().isEmpty()) return new LinkedHashMap<String, Object>();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
        } catch (Exception e) {
            log.warn("年报快照解析失败: {}", e.getMessage());
            return new LinkedHashMap<String, Object>();
        }
    }
}
