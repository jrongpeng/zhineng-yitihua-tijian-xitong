package com.hms.admin.jmreport;

import com.hms.admin.service.GuideSlipLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 导检单 JimuReport 报表与 Java Bean 数据集初始化（五套版式）。
 *
 * <p>版式与报表编码：</p>
 * <ul>
 *   <li>STD 标准表格 —— {@code HMS_GUIDE_SLIP}</li>
 *   <li>ZONE 分区勾选 —— {@code HMS_GUIDE_SLIP_ZONE}</li>
 *   <li>TIMELINE 时段行程 —— {@code HMS_GUIDE_SLIP_TIMELINE}</li>
 *   <li>COMPACT 双栏紧凑 —— {@code HMS_GUIDE_SLIP_COMPACT}</li>
 *   <li>CARD 卡片清单 —— {@code HMS_GUIDE_SLIP_CARD}</li>
 * </ul>
 *
 * <p>报表 JSON 放在 classpath {@code jmreport/guide/} 下，启动时按编码幂等写入；
 * 数据集统一指向导检单 Bean 数据集，按 visitNo 取数，抬头机构名走系统参数。</p>
 */
@Component
public class GuideSlipReportInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(GuideSlipReportInitializer.class);

    private static final String ITEM_BEAN = "hmsGuideSlipItemDataSet";
    private static final String PAIR_BEAN = "hmsGuideSlipPairDataSet";

    private static final List<Map<String, String>> ITEM_FIELDS = List.of(
            Map.of("name", "sort_no", "text", "序号"),
            Map.of("name", "item_name", "text", "检查项目"),
            Map.of("name", "dept", "text", "科室"),
            Map.of("name", "place", "text", "科室/位置"),
            Map.of("name", "floor", "text", "楼层"),
            Map.of("name", "time_range", "text", "时段"),
            Map.of("name", "done", "text", "完成勾选"),
            Map.of("name", "sign", "text", "签名")
    );

    private static final List<Map<String, String>> PAIR_FIELDS = List.of(
            Map.of("name", "left_no", "text", "左-序号"),
            Map.of("name", "left_item", "text", "左-项目"),
            Map.of("name", "left_place", "text", "左-位置"),
            Map.of("name", "right_no", "text", "右-序号"),
            Map.of("name", "right_item", "text", "右-项目"),
            Map.of("name", "right_place", "text", "右-位置")
    );

    private static final List<Map<String, String>> MAIN_FIELDS = List.of(
            Map.of("name", "visit_no", "text", "体检号"),
            Map.of("name", "name", "text", "姓名"),
            Map.of("name", "gender", "text", "性别"),
            Map.of("name", "age", "text", "年龄"),
            Map.of("name", "phone", "text", "联系电话"),
            Map.of("name", "company_name", "text", "团体单位"),
            Map.of("name", "package_name", "text", "体检套餐"),
            Map.of("name", "exam_date", "text", "体检日期"),
            Map.of("name", "exam_type_name", "text", "体检类型"),
            Map.of("name", "id_card_no", "text", "证件号码"),
            Map.of("name", "group_desc", "text", "指引牌"),
            Map.of("name", "center_name", "text", "体检中心名称"),
            Map.of("name", "center_name_en", "text", "体检中心英文名"),
            Map.of("name", "center_addr", "text", "体检中心地址"),
            Map.of("name", "center_tel", "text", "体检中心电话"),
            Map.of("name", "item_count", "text", "项目总数"),
            Map.of("name", "index_line1", "text", "位置索引1"),
            Map.of("name", "index_line2", "text", "位置索引2"),
            Map.of("name", "index_line3", "text", "位置索引3")
    );

    private final JdbcTemplate jdbc;

    public GuideSlipReportInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(String... args) {
        for (GuideSlipLayout layout : GuideSlipLayout.values()) {
            if (layout == GuideSlipLayout.CUSTOM) continue;
            try {
                ensureReport(layout);
            } catch (Exception e) {
                log.warn("[JIMU-GUIDE] 版式 {} 初始化失败：{}", layout, e.getMessage());
            }
        }        log.info("[JIMU-GUIDE] 导检单五套版式的积木报表已就绪");
    }

    private void ensureReport(GuideSlipLayout layout) throws Exception {
        String reportId = GuideSlipLayout.reportId(layout);
        String code = GuideSlipLayout.reportCode(layout);
        String name = "体检导检单-" + layout.getLabel();
        String json = loadTemplate(layout);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM jimu_report WHERE id=?", Integer.class, reportId);
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO jimu_report (id, code, name, note, status, type, json_str, create_by, create_time,
                        update_by, update_time, del_flag, api_method, api_code, template)
                    VALUES (?, ?, ?, '按体检号加载人员与项目明细，供导检单套打使用', '1', '0', ?, 'admin', ?, 'admin', ?, 0, '', '', 0)
                    """, reportId, code, name, json, LocalDateTime.now(), LocalDateTime.now());
        } else {
            jdbc.update("UPDATE jimu_report SET code=?, name=?, json_str=?, update_time=? WHERE id=?",
                    code, name, json, LocalDateTime.now(), reportId);
        }
        ensureSheet(reportId, json);

        List<Dataset> datasets = datasetsOf(layout);
        for (Dataset ds : datasets) {
            ensureDataSet(reportId, ds);
        }
    }

    private String loadTemplate(GuideSlipLayout layout) throws Exception {
        ClassPathResource resource = new ClassPathResource("jmreport/guide/" + layout.jsonFile());
        if (!resource.exists()) {
            throw new IllegalStateException("缺少版式模板：" + layout.jsonFile());
        }
        return StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
    }

    private void ensureSheet(String reportId, String json) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jimu_report_sheet WHERE report_id=?", Integer.class, reportId);
        if (count != null && count > 0) {
            jdbc.update("UPDATE jimu_report_sheet SET json_str=?, update_time=? WHERE report_id=?",
                    json, LocalDateTime.now(), reportId);
            return;
        }
        jdbc.update("""
                INSERT INTO jimu_report_sheet (id, report_id, sheet_name, sheet_order, json_str, create_time, update_time, create_by, update_by)
                VALUES (?, ?, 'Sheet1', 1, ?, ?, ?, 'admin', 'admin')
                """, shortId("sheet|" + reportId), reportId, json, LocalDateTime.now(), LocalDateTime.now());
    }

    private void ensureDataSet(String reportId, Dataset ds) {
        String dataId = shortId("db|" + reportId + "|" + ds.key);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jimu_report_db WHERE id=?", Integer.class, dataId);
        LocalDateTime now = LocalDateTime.now();
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO jimu_report_db (id, jimu_report_id, create_by, update_by, create_time, update_time,
                        db_code, db_ch_name, db_type, db_table_name, db_dyn_sql, db_key, tb_db_key, tb_db_table_name,
                        java_type, java_value, api_url, api_method, is_list, is_page, db_source, db_source_type,
                        json_data, iz_shared_source)
                    VALUES (?, ?, 'admin', 'admin', ?, ?, ?, ?, '2', '', '', ?, '', '', 'spring-key', ?, '', '0', ?, '0', '', '', '', 0)
                    """, dataId, reportId, now, now, ds.key, ds.chName, ds.key, ds.bean, ds.list);
        } else {
            jdbc.update("UPDATE jimu_report_db SET db_code=?, db_ch_name=?, db_key=?, java_type='spring-key', java_value=?, is_list=? WHERE id=?",
                    ds.key, ds.chName, ds.key, ds.bean, ds.list, dataId);
        }
        ensureParam(dataId, now);
        for (Map<String, String> field : ds.fields) {
            ensureField(dataId, field, now);
        }
    }

    private void ensureParam(String dataId, LocalDateTime now) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jimu_report_db_param WHERE id=?", Integer.class, shortId("pm|" + dataId));
        if (exists != null && exists > 0) return;
        jdbc.update("""
                INSERT INTO jimu_report_db_param (id, jimu_report_head_id, create_by, update_by, create_time, update_time,
                    param_name, param_txt, param_value, order_num, search_flag, widget_type, search_mode, dict_code, search_format)
                VALUES (?, ?, 'admin', 'admin', ?, ?, 'visitNo', '体检号', 'TJ202612210001', 1, 1, 'String', 1, '', '')
                """, shortId("pm|" + dataId), dataId, now, now);
    }

    private void ensureField(String dataId, Map<String, String> field, LocalDateTime now) {
        String fieldId = shortId("fd|" + dataId + "|" + field.get("name"));
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jimu_report_db_field WHERE id=?", Integer.class, fieldId);
        if (exists != null && exists > 0) return;
        jdbc.update("""
                INSERT INTO jimu_report_db_field (id, create_by, update_by, create_time, update_time,
                    jimu_report_db_id, field_name, field_name_physics, field_text, widget_type, widget_width, order_num, search_flag)
                VALUES (?, 'admin', 'admin', ?, ?, ?, ?, ?, ?, 'input', 120, 1, 0)
                """, fieldId, now, now, dataId, field.get("name"), field.get("name"), field.get("text"));
    }

    private List<Dataset> datasetsOf(GuideSlipLayout layout) {
        List<Dataset> list = new ArrayList<>();
        list.add(new Dataset("guideMain", "导检单主表", "hmsGuideSlipMainDataSet", "0", MAIN_FIELDS));
        switch (layout) {
            case ZONE -> {
                list.add(new Dataset("guideFloor1", "一楼项目", "hmsGuideSlipFloor1DataSet", "1", ITEM_FIELDS));
                list.add(new Dataset("guideFloor2", "二楼项目", "hmsGuideSlipFloor2DataSet", "1", ITEM_FIELDS));
                list.add(new Dataset("guideFloor3", "三楼项目", "hmsGuideSlipFloor3DataSet", "1", ITEM_FIELDS));
                list.add(new Dataset("guideFloor9", "其他项目", "hmsGuideSlipFloor9DataSet", "1", ITEM_FIELDS));
            }
            case COMPACT, CARD -> list.add(new Dataset("guidePair", "项目配对行", PAIR_BEAN, "1", PAIR_FIELDS));
            default -> list.add(new Dataset("guideItem", "导检单项目明细", ITEM_BEAN, "1", ITEM_FIELDS));
        }
        return list;
    }

    private String shortId(String seed) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("hgs");
            for (int i = 0; i < 10; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "hgs" + Integer.toHexString(seed.hashCode());
        }
    }

    private record Dataset(String key, String chName, String bean, String list, List<Map<String, String>> fields) {
    }
}
