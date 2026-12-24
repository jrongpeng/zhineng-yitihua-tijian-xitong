package com.hms.admin.jmreport;

import org.jeecg.modules.jmreport.api.data.IDataSetFactory;
import org.jeecg.modules.jmreport.desreport.model.JmPage;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 导检单“分区勾选”“双栏紧凑”“卡片清单”版式所需的附加 Bean 数据集。
 *
 * <p>积木报表是栅格报表，双栏/分区无法用一条循环行完成，因此按版式预先把数据切好：
 * 楼层数据集（guideFloor1/2/3/9）用于分段固定色块，配对数据集（guidePair）用于一行两项。</p>
 */
@Configuration
public class GuideSlipDataSetConfig {

    @Bean("hmsGuideSlipFloor1DataSet")
    public IDataSetFactory floor1(GuideSlipQuery query) {
        return new FloorDataSet(query, "一楼");
    }

    @Bean("hmsGuideSlipFloor2DataSet")
    public IDataSetFactory floor2(GuideSlipQuery query) {
        return new FloorDataSet(query, "二楼");
    }

    @Bean("hmsGuideSlipFloor3DataSet")
    public IDataSetFactory floor3(GuideSlipQuery query) {
        return new FloorDataSet(query, "三楼");
    }

    @Bean("hmsGuideSlipFloor9DataSet")
    public IDataSetFactory floor9(GuideSlipQuery query) {
        return new FloorDataSet(query, "其他");
    }

    @Bean("hmsGuideSlipPairDataSet")
    public IDataSetFactory pair(GuideSlipQuery query) {
        return new PairDataSet(query);
    }

    /** 按楼层过滤的导检行。 */
    record FloorDataSet(GuideSlipQuery query, String floor) implements IDataSetFactory {

        @Override
        public List<Map<String, Object>> createData(Map<String, Object> param) {
            String visitNo = GuideSlipParam.resolveVisitNo(param);
            if (!StringUtils.hasText(visitNo)) return new ArrayList<>();
            return query.itemsOfFloor(visitNo, floor);
        }

        @Override
        public JmPage createPageData(Map<String, Object> param) {
            return GuideSlipParam.page(createData(param));
        }
    }

    /** 左右配对行，供双栏 / 卡片版式一行两项。 */
    record PairDataSet(GuideSlipQuery query) implements IDataSetFactory {

        @Override
        public List<Map<String, Object>> createData(Map<String, Object> param) {
            String visitNo = GuideSlipParam.resolveVisitNo(param);
            if (!StringUtils.hasText(visitNo)) return new ArrayList<>();
            return query.pairs(visitNo);
        }

        @Override
        public JmPage createPageData(Map<String, Object> param) {
            return GuideSlipParam.page(createData(param));
        }
    }
}
