package com.hms.admin.jmreport;

import org.jeecg.modules.jmreport.api.data.IDataSetFactory;
import org.jeecg.modules.jmreport.desreport.model.JmPage;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 导检单项目明细子表 Bean 数据集：按体检号返回带序号/位置/楼层/时段的项目行。
 */
@Component("hmsGuideSlipItemDataSet")
public class GuideSlipItemDataSet implements IDataSetFactory {

    private final GuideSlipQuery query;

    public GuideSlipItemDataSet(GuideSlipQuery query) {
        this.query = query;
    }

    @Override
    public List<Map<String, Object>> createData(Map<String, Object> param) {
        String visitNo = GuideSlipParam.resolveVisitNo(param);
        if (!StringUtils.hasText(visitNo)) return new ArrayList<>();
        return query.items(visitNo);
    }

    @Override
    public JmPage createPageData(Map<String, Object> param) {
        return GuideSlipParam.page(createData(param));
    }
}
