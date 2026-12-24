package com.hms.admin.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 体检日期统一入口。
 *
 * 规则：登记时 exam_date 为空；来检确认、首个组合项目由未检转已检、
 * 自助机刷身份证打印导检单/条码单时，才把当天日期回填为体检日期。
 * 回填幂等：已有体检日期不再修改。
 */
@Component
public class ExamDateService {

    private final JdbcTemplate jdbc;

    public ExamDateService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 仅回填体检日期，不改变人员状态。 */
    public String ensureToday(String visitNo) {
        return ensureToday(visitNo, false);
    }

    /**
     * 回填体检日期。
     *
     * @param visitNo        体检号
     * @param markInspecting 是否同时把人员状态推进到「在检」（来检确认）
     * @return 当前体检日期 yyyy-MM-dd；找不到人员时返回空串
     */
    public String ensureToday(String visitNo, boolean markInspecting) {
        if (visitNo == null || visitNo.isBlank()) return "";
        String no = visitNo.trim();
        try {
            List<Map<String, Object>> ps = jdbc.queryForList(
                    "SELECT person_id, exam_date FROM pe_person WHERE pe_no=? ORDER BY person_id DESC LIMIT 1", no);
            if (ps.isEmpty()) {
                ps = jdbc.queryForList(
                        "SELECT p.person_id, p.exam_date FROM pe_person p "
                                + "JOIN pe_exam_order o ON o.person_id=p.person_id "
                                + "WHERE o.pe_no=? ORDER BY p.person_id DESC LIMIT 1", no);
            }
            if (ps.isEmpty()) return "";
            long personId = ((Number) ps.get(0).get("person_id")).longValue();
            if (markInspecting) {
                jdbc.update("UPDATE pe_person SET person_status='20', exam_date=CURDATE() "
                        + "WHERE person_id=? AND (exam_date IS NULL OR person_status='10')", personId);
            } else {
                jdbc.update("UPDATE pe_person SET exam_date=CURDATE() WHERE person_id=? AND exam_date IS NULL", personId);
            }
            List<Map<String, Object>> after = jdbc.queryForList(
                    "SELECT DATE_FORMAT(exam_date,'%Y-%m-%d') examDate FROM pe_person WHERE person_id=?", personId);
            return after.isEmpty() || after.get(0).get("examDate") == null ? "" : String.valueOf(after.get(0).get("examDate"));
        } catch (Exception e) {
            return "";
        }
    }

    /** 自助机场景：优先体检号，其次证件号。 */
    public String ensureTodayByIdCardOrVisitNo(String visitNo, String idCard) {
        String date = ensureToday(visitNo, false);
        if (!date.isEmpty()) return date;
        if (idCard == null || idCard.isBlank()) return "";
        try {
            List<Map<String, Object>> ps = jdbc.queryForList(
                    "SELECT pe_no FROM pe_person WHERE id_card_no=? ORDER BY person_id DESC LIMIT 1", idCard.trim());
            if (!ps.isEmpty()) return ensureToday(String.valueOf(ps.get(0).get("pe_no")), false);
        } catch (Exception ignore) { /* 表未就绪时不阻断打印 */ }
        return "";
    }
}
