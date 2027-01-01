package com.hms.admin.service.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 能力中心（P2-5）第三块：智能排班建议。
 *
 * <p>只做「按历史接待量 + 时段曲线算出建议号源」，不替人拍板：生成的建议落在
 * {@code ai_schedule_plan}（草稿），点「采纳」才写 {@code exam_schedule}。
 * 每日总量取 {@code pe_person.exam_date} 的同星期日均；时段分配优先用
 * {@code pe_person.create_time} 的半小时分箱，检测到数据是批量导入（单箱占比过半或分箱太少）时
 * 自动改用标准体检时段曲线，并在 {@code basis} 里写明依据，避免拿假分布糊人。</p>
 *
 * @author hms
 */
@Service
public class AiScheduleService {

    private static final Logger log = LoggerFactory.getLogger(AiScheduleService.class);

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final String[] WEEK = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};

    /** 标准体检时段曲线：早上高峰、下午少量（合计 1.00） */
    private static final String[][] STD_CURVE = {
            {"07:30-08:00", "0.06"}, {"08:00-08:30", "0.14"}, {"08:30-09:00", "0.16"},
            {"09:00-09:30", "0.14"}, {"09:30-10:00", "0.12"}, {"10:00-10:30", "0.10"},
            {"10:30-11:00", "0.08"}, {"11:00-11:30", "0.05"},
            {"13:30-14:00", "0.05"}, {"14:00-14:30", "0.05"}, {"14:30-15:00", "0.03"},
            {"15:00-15:30", "0.02"}
    };

    private final JdbcTemplate jdbc;

    public AiScheduleService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void initTables() {
        jdbc.update("CREATE TABLE IF NOT EXISTS ai_schedule_plan ("
                + " plan_id BIGINT NOT NULL AUTO_INCREMENT,"
                + " plan_no VARCHAR(32) NOT NULL COMMENT '建议编号 AP+yyyyMMdd+4位',"
                + " plan_date DATE NOT NULL, time_slot VARCHAR(16) NOT NULL,"
                + " weekday_name VARCHAR(8) NULL,"
                + " hist_avg DECIMAL(8,1) NOT NULL DEFAULT 0 COMMENT '该星期历史日均',"
                + " suggest_capacity INT NOT NULL DEFAULT 0,"
                + " basis VARCHAR(200) NULL COMMENT '建议依据',"
                + " status_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0草稿 1已采纳 9已废弃',"
                + " operator VARCHAR(64) NULL,"
                + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " PRIMARY KEY (plan_id), UNIQUE KEY uk_ai_plan (plan_no, plan_date, time_slot),"
                + " KEY idx_ai_plan_date (plan_date, status_flag)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 智能排班建议'");
    }

    /* ===================== 历史分布 ===================== */

    /** 历史分布：按星期的日均 + 时段占比（时段数据不可信时给标准曲线并说明）。 */
    public Map<String, Object> history() {
        List<Map<String, Object>> byDow = jdbc.queryForList(
                "SELECT DAYOFWEEK(exam_date) AS dow, COUNT(DISTINCT exam_date) AS days, COUNT(*) AS n,"
                        + " ROUND(COUNT(*) / COUNT(DISTINCT exam_date), 1) AS perDay"
                        + " FROM pe_person WHERE is_deleted = 0 AND exam_date IS NOT NULL"
                        + " GROUP BY DAYOFWEEK(exam_date) ORDER BY dow");
        Integer totalDays = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT exam_date) FROM pe_person WHERE is_deleted = 0 AND exam_date IS NOT NULL",
                Integer.class);
        Integer totalPerson = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pe_person WHERE is_deleted = 0 AND exam_date IS NOT NULL", Integer.class);
        double avgDay = (totalDays == null || totalDays == 0) ? 0
                : Math.round((totalPerson == null ? 0 : totalPerson) * 10.0 / totalDays) / 10.0;

        List<Map<String, Object>> slotRows = jdbc.queryForList(
                "SELECT DATE_FORMAT(create_time, '%H:%i') AS hm, COUNT(*) AS n FROM pe_person"
                        + " WHERE is_deleted = 0 GROUP BY hm ORDER BY hm");
        int totalSlot = 0;
        int maxSlot = 0;
        for (Map<String, Object> r : slotRows) {
            int n = toInt(r.get("n"));
            totalSlot += n;
            maxSlot = Math.max(maxSlot, n);
        }
        boolean slotUsable = totalSlot > 0 && slotRows.size() >= 4 && maxSlot * 1.0 / totalSlot < 0.5;

        List<Map<String, Object>> curve = new ArrayList<>();
        if (slotUsable) {
            // 把 create_time 的分钟箱合并到 30 分钟段
            Map<String, Integer> bucket = new LinkedHashMap<>();
            for (Map<String, Object> r : slotRows) {
                String hm = String.valueOf(r.get("hm"));
                int h = Integer.parseInt(hm.substring(0, 2));
                int m = Integer.parseInt(hm.substring(3, 5)) < 30 ? 0 : 30;
                String key = String.format("%02d:%02d", h, m);
                bucket.merge(key, toInt(r.get("n")), Integer::sum);
            }
            for (Map.Entry<String, Integer> e : bucket.entrySet()) {
                String from = e.getKey();
                String to = String.format("%02d:%02d", Integer.parseInt(from.substring(0, 2)) + (from.endsWith("30") ? 1 : 0),
                        from.endsWith("30") ? 0 : 30);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("slot", from + "-" + to);
                row.put("ratio", Math.round(e.getValue() * 1000.0 / totalSlot) / 1000.0);
                row.put("n", e.getValue());
                curve.add(row);
            }
        } else {
            for (String[] s : STD_CURVE) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("slot", s[0]);
                row.put("ratio", Double.parseDouble(s[1]));
                row.put("n", null);
                curve.add(row);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byDow", byDow);
        out.put("totalDays", totalDays == null ? 0 : totalDays);
        out.put("avgPerDay", avgDay);
        out.put("curve", curve);
        out.put("curveSource", slotUsable ? "SELF" : "STD");
        out.put("curveNote", slotUsable
                ? "时段占比取自历史登记时间的半小时分布。"
                : "历史登记时间集中在少数几笔（批量导入），无法反映真实到院节奏，时段分配改用标准体检时段曲线。");
        return out;
    }

    /* ===================== 生成建议 ===================== */

    public Map<String, Object> generate(String dateFrom, String dateTo, Integer target, double factor, String operator) {
        LocalDate from = parseDay(dateFrom, LocalDate.now().plusDays(1));
        LocalDate to = parseDay(dateTo, from.plusDays(13));
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("结束日期不能早于开始日期");
        }
        if (from.plusDays(120).isBefore(to)) {
            throw new IllegalArgumentException("一次最多生成 120 天，请缩短日期区间");
        }
        double f = factor <= 0 ? 1.10 : factor;
        Map<String, Object> hist = history();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> curve = (List<Map<String, Object>>) hist.get("curve");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byDow = (List<Map<String, Object>>) hist.get("byDow");
        double avgDay = (Double) hist.get("avgPerDay");
        String curveSource = String.valueOf(hist.get("curveSource"));

        // 先清掉同区间的草稿，避免重复叠加
        jdbc.update("DELETE FROM ai_schedule_plan WHERE status_flag = 0 AND plan_date BETWEEN ? AND ?", from, to);

        String prefix = "AP" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        Integer exist = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ai_schedule_plan WHERE plan_no LIKE ?", Integer.class, prefix + "%");
        int seq = (exist == null ? 0 : exist);

        int planCnt = 0;
        int personTotal = 0;
        LocalDate d = from;
        while (!d.isAfter(to)) {
            int dow = d.getDayOfWeek().getValue() % 7; // 0=周日
            String week = WEEK[dow];
            double dayAvg = 0;
            for (Map<String, Object> r : byDow) {
                // MySQL DAYOFWEEK：1=周日 … 7=周六
                int mysqlDow = dow == 0 ? 1 : dow + 1;
                if (toInt(r.get("dow")) == mysqlDow) {
                    dayAvg = toDouble(r.get("perDay"));
                }
            }
            if (dayAvg <= 0) {
                dayAvg = avgDay;
            }
            double dayTotal = target != null && target > 0 ? target : dayAvg * f;
            if (dow == 0) {
                dayTotal = dayTotal * 0.5; // 周日按半天算
            }
            String basisDay = (target != null && target > 0)
                    ? "总量按设定目标 " + target + " 人"
                    : "总量按" + week + "历史日均 " + fmt(dayAvg) + " 人 × " + fmt(f) + " 缓冲";
            if (dow == 0) {
                basisDay += "，周日按半天计";
            }
            int daySum = 0;
            for (Map<String, Object> c : curve) {
                double ratio = toDouble(c.get("ratio"));
                int cap = (int) Math.round(dayTotal * ratio);
                if (cap < 1) {
                    continue;
                }
                String slot = String.valueOf(c.get("slot"));
                String basis = basisDay + "，时段占比 " + Math.round(ratio * 100) + "%"
                        + ("STD".equals(curveSource) ? "（标准曲线）" : "（历史时段）");
                seq++;
                String planNo = prefix + String.format("%04d", seq);
                try {
                    jdbc.update("INSERT INTO ai_schedule_plan (plan_no, plan_date, time_slot, weekday_name,"
                                    + " hist_avg, suggest_capacity, basis, status_flag, operator)"
                                    + " VALUES (?,?,?,?,?,?,?,0,?)",
                            planNo, d, slot, week, dayAvg, cap, cut(basis, 200), operator);
                    planCnt++;
                    daySum += cap;
                } catch (Exception e) {
                    log.warn("写入排班建议失败 {} {}：{}", d, slot, e.getMessage());
                }
            }
            personTotal += daySum;
            d = d.plusDays(1);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dateFrom", from.format(DAY_FMT));
        out.put("dateTo", to.format(DAY_FMT));
        out.put("planCnt", planCnt);
        out.put("personTotal", personTotal);
        out.put("curveSource", curveSource);
        out.put("curveNote", hist.get("curveNote"));
        out.put("rows", plans(from.format(DAY_FMT), to.format(DAY_FMT), null));
        log.info("AI 排班建议生成：{} ~ {} 共 {} 段，总量 {} 人", from, to, planCnt, personTotal);
        return out;
    }

    public List<Map<String, Object>> plans(String dateFrom, String dateTo, Integer statusFlag) {
        StringBuilder sql = new StringBuilder(
                "SELECT plan_id AS planId, plan_no AS planNo, DATE_FORMAT(plan_date, '%Y-%m-%d') AS planDate,"
                        + " time_slot AS timeSlot, weekday_name AS weekdayName, hist_avg AS histAvg,"
                        + " suggest_capacity AS suggestCapacity, basis, status_flag AS statusFlag, operator"
                        + " FROM ai_schedule_plan WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (dateFrom != null && !dateFrom.isEmpty()) {
            sql.append(" AND plan_date >= ?");
            args.add(dateFrom);
        }
        if (dateTo != null && !dateTo.isEmpty()) {
            sql.append(" AND plan_date <= ?");
            args.add(dateTo);
        }
        if (statusFlag != null && statusFlag >= 0) {
            sql.append(" AND status_flag = ?");
            args.add(statusFlag);
        }
        sql.append(" ORDER BY plan_date, time_slot");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** 采纳：把草稿写进 exam_schedule（同日期同时段已存在的改成建议容量，状态置开放）。 */
    public Map<String, Object> apply(String dateFrom, String dateTo, String operator) {
        List<Map<String, Object>> rows = plans(dateFrom, dateTo, 0);
        int inserted = 0;
        int updated = 0;
        for (Map<String, Object> r : rows) {
            Object date = r.get("planDate");
            Object slot = r.get("timeSlot");
            int cap = toInt(r.get("suggestCapacity"));
            List<Map<String, Object>> exist = jdbc.queryForList(
                    "SELECT id FROM exam_schedule WHERE campus_id = 0 AND schedule_date = ? AND time_slot = ?",
                    date, slot);
            if (exist.isEmpty()) {
                jdbc.update("INSERT INTO exam_schedule (institution_id, campus_id, schedule_date, time_slot,"
                                + " capacity, used_count, status, remark, created_by) VALUES (0,0,?,?,?,0,1,?,?)",
                        date, slot, cap, "AI 排班建议采纳", operator);
                inserted++;
            } else {
                jdbc.update("UPDATE exam_schedule SET capacity = ?, status = 1, remark = ? WHERE id = ?",
                        cap, "AI 排班建议采纳", exist.get(0).get("id"));
                updated++;
            }
        }
        if (!rows.isEmpty()) {
            StringBuilder ids = new StringBuilder();
            for (Map<String, Object> r : rows) {
                if (ids.length() > 0) {
                    ids.append(",");
                }
                ids.append(r.get("planId"));
            }
            jdbc.update("UPDATE ai_schedule_plan SET status_flag = 1 WHERE plan_id IN (" + ids + ")");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inserted", inserted);
        out.put("updated", updated);
        out.put("applied", rows.size());
        log.info("AI 排班建议采纳：新增 {} 段、更新 {} 段", inserted, updated);
        return out;
    }

    public boolean discard(Long planId) {
        return jdbc.update("UPDATE ai_schedule_plan SET status_flag = 9 WHERE plan_id = ?", planId) > 0;
    }

    /* ===================== 工具 ===================== */

    private LocalDate parseDay(String s, LocalDate dft) {
        if (s == null || s.trim().isEmpty()) {
            return dft;
        }
        try {
            return LocalDate.parse(s.trim().substring(0, 10));
        } catch (Exception e) {
            throw new IllegalArgumentException("日期格式应为 yyyy-MM-dd：" + s);
        }
    }

    private int toInt(Object o) {
        if (o == null) {
            return 0;
        }
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return (int) Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private double toDouble(Object o) {
        if (o == null) {
            return 0;
        }
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private String fmt(double v) {
        return String.valueOf(Math.round(v * 10) / 10.0);
    }

    private String cut(String s, int max) {
        return s == null ? null : (s.length() > max ? s.substring(0, max) : s);
    }
}
