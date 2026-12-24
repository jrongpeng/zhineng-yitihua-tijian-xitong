package com.hms.service.parse;

import com.hms.dao.entity.ExamItem;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 单位换算服务：按检项配置的换算系数转标准单位，无规则时 std_value = value_decimal。
 * 实际换算系数维护在 exam_item 的扩展配置中，当前按单位一致直接返回。
 *
 * @author hms
 */
@Service
public class UnitConvertService {

    /**
     * 换算为标准单位。
     *
     * @param value 原始数值
     * @param unit  原始单位
     * @param item  检项字典
     * @return 标准值
     */
    public BigDecimal convert(BigDecimal value, String unit, ExamItem item) {
        if (value == null) {
            return null;
        }
        if (unit == null || unit.equals(item.getUnit())) {
            return value.setScale(6, RoundingMode.HALF_UP);
        }
        // 待确认：具体换算系数表尚未在设计文档中定义，默认不换算
        return value.setScale(6, RoundingMode.HALF_UP);
    }
}
