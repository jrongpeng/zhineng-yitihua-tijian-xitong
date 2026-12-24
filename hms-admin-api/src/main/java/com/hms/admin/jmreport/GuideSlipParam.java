package com.hms.admin.jmreport;

import org.jeecg.modules.jmreport.desreport.model.JmPage;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 导检单数据集公共工具：解析体检号参数、包装分页对象。
 */
final class GuideSlipParam {

    private GuideSlipParam() {
    }

    static String resolveVisitNo(Map<String, Object> param) {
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

    static JmPage page(List<Map<String, Object>> records) {
        JmPage page = new JmPage();
        page.setRecords(records);
        page.setTotal(records.size());
        page.setPageNo(1);
        page.setPageSize(records.size());
        page.setPages(1);
        return page;
    }
}
