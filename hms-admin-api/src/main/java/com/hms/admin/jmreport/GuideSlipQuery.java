package com.hms.admin.jmreport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导检单取数：把 pe_order_item 的项目整理成“带序号/位置/楼层/时段”的导检行，
 * 供积木报表五套版式（标准、分区、时段、双栏、卡片）共用。
 */
@Component
public class GuideSlipQuery {

    private static final Logger log = LoggerFactory.getLogger(GuideSlipQuery.class);

    /** 默认楼层归属：科室关键字包含即归入该楼层。可用系统参数 print.guide.floor.map 覆盖。 */
    private static final Map<String, List<String>> DEFAULT_FLOOR_KEYWORDS = new LinkedHashMap<>();

    static {
        DEFAULT_FLOOR_KEYWORDS.put("二楼", List.of("检验", "抽血", "尿检", "心电图", "彩超", "B超", "超声", "功能科", "TCD", "肺功能"));
        DEFAULT_FLOOR_KEYWORDS.put("三楼", List.of("放射", "CT", "核磁", "磁共振", "影像", "X光", "骨密度", "钼靶", "乳腺"));
        DEFAULT_FLOOR_KEYWORDS.put("一楼", List.of("一般", "内科", "外科", "眼科", "视力", "耳鼻", "口腔", "呼气", "身高", "血压", "服务台"));
    }

    private final JdbcTemplate jdbc;
    private final com.hms.service.v2.SysParamService paramService;

    public GuideSlipQuery(JdbcTemplate jdbc, com.hms.service.v2.SysParamService paramService) {
        this.jdbc = jdbc;
        this.paramService = paramService;
    }

    /** 单项目行程行：序号、项目、科室、位置、楼层、时段。 */
    public List<Map<String, Object>> items(String visitNo) {
        List<String[]> raw = rawItems(visitNo);
        List<Map<String, Object>> rows = new ArrayList<>();
        int index = 0;
        for (String[] r : raw) {
            index++;
            String dept = r[1];
            String floor = resolveFloor(dept);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sort_no", String.format("%02d", index));
            row.put("item_name", r[0]);
            row.put("dept", dept);
            row.put("floor", floor);
            row.put("place", ("其他".equals(dept) || dept.isEmpty()) ? floor : floor + " " + dept);
            row.put("time_range", timeRange(index - 1));
            row.put("done", "□");
            row.put("sign", "");
            rows.add(row);
        }
        return rows;
    }

    /** 按楼层筛选后的行程行，供“分区勾选”版式的三个固定色块使用。 */
    public List<Map<String, Object>> itemsOfFloor(String visitNo, String floor) {
        List<Map<String, Object>> all = items(visitNo);
        if (!StringUtils.hasText(floor)) return new ArrayList<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> row : all) {
            if (floor.equals(row.get("floor"))) list.add(row);
        }
        return list;
    }

    /** 双栏/卡片版式用的配对行：每行给左、右两个项目。 */
    public List<Map<String, Object>> pairs(String visitNo) {
        List<Map<String, Object>> all = items(visitNo);
        int half = (all.size() + 1) / 2;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < half; i++) {
            Map<String, Object> left = all.get(i);
            Map<String, Object> right = (i + half < all.size()) ? all.get(i + half) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("left_no", left.get("sort_no"));
            row.put("left_item", left.get("item_name"));
            row.put("left_place", left.get("place"));
            row.put("right_no", right == null ? "" : right.get("sort_no"));
            row.put("right_item", right == null ? "" : right.get("item_name"));
            row.put("right_place", right == null ? "" : right.get("place"));
            rows.add(row);
        }
        return rows;
    }

    public int itemCount(String visitNo) {
        return rawItems(visitNo).size();
    }

    /** 科室位置索引三行，如“一楼 一般检查/内科/外科”。 */
    public Map<String, Object> floorIndex(String visitNo) {
        Map<String, List<String>> byFloor = new LinkedHashMap<>();
        for (Map<String, Object> row : items(visitNo)) {
            String floor = String.valueOf(row.get("floor"));
            String dept = String.valueOf(row.get("dept"));
            List<String> depts = byFloor.computeIfAbsent(floor, k -> new ArrayList<>());
            if (!dept.isEmpty() && !"其他".equals(dept) && !depts.contains(dept)) depts.add(dept);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        int i = 0;
        for (Map.Entry<String, List<String>> e : byFloor.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            i++;
            if (i > 3) break;
            result.put("index_line" + i, e.getKey() + " · " + String.join("、", e.getValue()));
        }
        for (; i < 3; i++) {
            result.put("index_line" + (i + 1), "");
        }
        return result;
    }

    /**
     * 读原始项目行（项目名、科室），已按排序号与项目 ID 排序。
     */
    private List<String[]> rawItems(String visitNo) {
        List<String[]> list = new ArrayList<>();
        if (!StringUtils.hasText(visitNo)) return list;
        String sql = """
                SELECT COALESCE(NULLIF(TRIM(oi.name_snapshot), ''), '-') AS item_name,
                       COALESCE(NULLIF(TRIM(oi.dept_name_snapshot), ''), '其他') AS dept
                FROM pe_order_item oi
                JOIN pe_exam_order o ON oi.order_id = o.order_id
                WHERE o.pe_no = ? AND oi.discard_flag = 0
                ORDER BY oi.sort_no, oi.item_id
                """;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql, visitNo);
            for (Map<String, Object> row : rows) {
                list.add(new String[]{String.valueOf(row.get("item_name")), String.valueOf(row.get("dept"))});
            }
        } catch (Exception e) {
            log.warn("[JIMU-GUIDE] 查询导检项目失败 visitNo={}, error={}", visitNo, e.getMessage());
        }
        return list;
    }

    private String resolveFloor(String dept) {
        if (!StringUtils.hasText(dept) || "其他".equals(dept.trim())) return "其他";
        Map<String, List<String>> map = customFloorMap();
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            for (String keyword : e.getValue()) {
                if (StringUtils.hasText(keyword) && dept.contains(keyword)) return e.getKey();
            }
        }
        return "一楼";
    }

    /** 系统参数 print.guide.floor.map，格式：楼层=关键字,关键字;楼层=关键字。未配置时用默认表。 */
    private Map<String, List<String>> customFloorMap() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        String config = "";
        try {
            if (paramService != null && paramService.knows("print.guide.floor.map")) {
                config = paramService.get(com.hms.service.v2.SysParamService.DEFAULT_INSTITUTION_ID, "print.guide.floor.map");
            }
        } catch (Exception ignore) {
            config = "";
        }
        if (!StringUtils.hasText(config)) return DEFAULT_FLOOR_KEYWORDS;
        for (String block : config.split(";")) {
            String[] pair = block.split("=");
            if (pair.length != 2 || !StringUtils.hasText(pair[0])) continue;
            List<String> keywords = new ArrayList<>();
            for (String keyword : pair[1].split("[,，]")) {
                if (StringUtils.hasText(keyword)) keywords.add(keyword.trim());
            }
            map.put(pair[0].trim(), keywords);
        }
        return map.isEmpty() ? DEFAULT_FLOOR_KEYWORDS : map;
    }

    /** 从 08:00 开始，每项 20 分钟排一段。 */
    private String timeRange(int index) {
        int startMinutes = 8 * 60 + index * 20;
        int endMinutes = startMinutes + 20;
        return clock(startMinutes) + "-" + clock(endMinutes);
    }

    private String clock(int minutes) {
        return String.format("%02d:%02d", (minutes / 60) % 24, minutes % 60);
    }
}
