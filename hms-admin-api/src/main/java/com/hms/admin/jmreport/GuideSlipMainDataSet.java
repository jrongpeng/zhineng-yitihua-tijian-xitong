package com.hms.admin.jmreport;

import org.jeecg.modules.jmreport.api.data.IDataSetFactory;
import org.jeecg.modules.jmreport.desreport.model.JmPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 导检单主表 Bean 数据集：按体检号返回人员档案，作为 JimuReport 套打主表。
 */
@Component("hmsGuideSlipMainDataSet")
public class GuideSlipMainDataSet implements IDataSetFactory {

    private static final Logger log = LoggerFactory.getLogger(GuideSlipMainDataSet.class);

    private final JdbcTemplate jdbc;
    private final com.hms.service.v2.SysParamService paramService;
    private final GuideSlipQuery guideSlipQuery;

    public GuideSlipMainDataSet(JdbcTemplate jdbc, com.hms.service.v2.SysParamService paramService,
                                GuideSlipQuery guideSlipQuery) {
        this.jdbc = jdbc;
        this.paramService = paramService;
        this.guideSlipQuery = guideSlipQuery;
    }

    @Override
    public List<Map<String, Object>> createData(Map<String, Object> param) {
        String visitNo = resolveVisitNo(param);
        if (!StringUtils.hasText(visitNo)) {
            List<Map<String, Object>> empty = new ArrayList<>();
            empty.add(buildEmpty());
            return empty;
        }

        Map<String, Object> person = queryPerson(visitNo);
        if (person.isEmpty()) {
            person = new HashMap<>();
            person.put("visit_no", visitNo);
            person.put("name", "-");
            person.put("gender", "");
            person.put("notice", "未查询到该体检号人员档案");
        }
        person.putAll(centerFields());
        person.putAll(itemSummary(visitNo));
        return List.of(person);
    }

    /**
     * 体检中心抬头字段：让积木报表模板直接绑定参数化的机构名称，不必在报表里写死。
     *
     * <p>参数来自系统参数中心 print.center.name / nameEn / addr / tel，修改后再次取数即生效。</p>
     */
    private Map<String, Object> centerFields() {
        com.hms.admin.service.GuidePrintCenter center = com.hms.admin.service.GuidePrintCenter.from(paramService);
        Map<String, Object> m = new HashMap<>();
        m.put("center_name", center.name());
        m.put("center_name_en", center.nameEn());
        m.put("center_addr", center.address());
        m.put("center_tel", center.phone());
        return m;
    }

    /**
     * 项目汇总字段：项目总数、科室楼层索引三行，供双栏/卡片版式直接绑定。
     */
    private Map<String, Object> itemSummary(String visitNo) {
        Map<String, Object> summary = new HashMap<>();
        try {
            summary.put("item_count", guideSlipQuery.itemCount(visitNo));
            summary.putAll(guideSlipQuery.floorIndex(visitNo));
        } catch (Exception e) {
            summary.put("item_count", 0);
            summary.put("index_line1", "");
            summary.put("index_line2", "");
            summary.put("index_line3", "");
        }
        return summary;
    }

    @Override
    public JmPage createPageData(Map<String, Object> param) {
        JmPage page = new JmPage();
        List<Map<String, Object>> records = createData(param);
        page.setRecords(records);
        page.setTotal(records.size());
        page.setPageNo(1);
        page.setPageSize(records.size());
        page.setPages(1);
        return page;
    }

    private String resolveVisitNo(Map<String, Object> param) {
        if (param == null) return "";
        String[] keys = {"visitNo", "visit_no", "peNo", "pe_no", "archiveNo"};
        for (String key : keys) {
            Object value = param.get(key);
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private Map<String, Object> queryPerson(String visitNo) {
        String sql = """
                SELECT p.pe_no AS visit_no,
                       p.name,
                       p.sex_flag,
                       p.sex_name,
                       p.age,
                       p.phone,
                       p.archive_no,
                       p.work_unit AS company_name,
                       COALESCE(DATE_FORMAT(p.exam_date, '%Y-%m-%d'), DATE_FORMAT(o.register_time, '%Y-%m-%d')) AS exam_date,
                       p.physical_type_flag,
                       p.id_card_no,
                       COALESCE(NULLIF(p.residence_address, ''), NULLIF(p.home_address, ''), '') AS residence_address,
                       p.family_phone,
                       COALESCE(NULLIF(o.package_name, ''), '') AS package_name,
                       o.group_desc,
                       o.use_place AS campus_name
                FROM pe_person p
                LEFT JOIN pe_exam_order o ON p.pe_no = o.pe_no
                WHERE p.pe_no = ? AND p.is_deleted = 0
                ORDER BY p.person_id DESC
                LIMIT 1
                """;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql, visitNo);
            if (rows.isEmpty()) return new HashMap<>();
            Map<String, Object> row = new HashMap<>(rows.get(0));
            normalizePerson(row);
            return row;
        } catch (Exception e) {
            log.warn("[JIMU-GUIDE] 查询导检单人员失败 visitNo={}, error={}", visitNo, e.getMessage());
            Map<String, Object> fallback = new HashMap<>();
            fallback.put("visit_no", visitNo);
            fallback.put("name", "-");
            return fallback;
        }
    }

    private void normalizePerson(Map<String, Object> row) {
        String sexFlag = String.valueOf(row.getOrDefault("sex_flag", ""));
        String sexName = String.valueOf(row.getOrDefault("sex_name", ""));
        if (!StringUtils.hasText(sexName) || "null".equals(sexName)) {
            sexName = switch (sexFlag) {
                case "1" -> "男";
                case "2" -> "女";
                default -> "";
            };
        }
        row.put("gender", sexName);
        row.put("sex_name", sexName);

        String physicalType = String.valueOf(row.getOrDefault("physical_type_flag", ""));
        row.put("exam_type_name", switch (physicalType) {
            case "01" -> "健康体检";
            case "02" -> "职业病体检";
            case "03" -> "健康证体检";
            case "04" -> "学生体检";
            default -> physicalType;
        });
        for (String field : List.of("company_name", "package_name", "exam_date", "id_card_no", "residence_address", "phone")) {
            Object value = row.get(field);
            if (value == null || "null".equals(String.valueOf(value))) {
                row.put(field, "");
            }
        }
    }

    private Map<String, Object> buildEmpty() {
        Map<String, Object> empty = new HashMap<>();
        empty.put("visit_no", "");
        empty.put("name", "");
        empty.put("gender", "");
        empty.put("age", "");
        empty.put("phone", "");
        empty.put("company_name", "");
        empty.put("package_name", "");
        empty.put("exam_date", "");
        empty.put("exam_type_name", "");
        empty.put("id_card_no", "");
        empty.put("residence_address", "");
        return empty;
    }
}
