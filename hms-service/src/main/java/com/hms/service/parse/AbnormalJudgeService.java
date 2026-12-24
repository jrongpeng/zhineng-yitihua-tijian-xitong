package com.hms.service.parse;

import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.OperatorType;
import com.hms.dao.entity.ExamItem;
import com.hms.dao.entity.ExamResult;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 异常判定服务：用 exam_item 参考区间对 std_value 比对，BETWEEN 取区间交集判断。
 *
 * @author hms
 */
@Service
public class AbnormalJudgeService {

    /**
     * 判定异常标志。
     *
     * @param item      检项字典（含参考上下限）
     * @param stdValue  标准值
     * @param parsed    解析结果
     * @param result    结果对象（用于读取上限）
     * @return 异常标志
     */
    public AbnormalFlag judge(ExamItem item, BigDecimal stdValue, ParseResult parsed, ExamResult result) {
        if (!parsed.isNumeric() || stdValue == null) {
            if (parsed.getValueText() != null && "阳性".equals(parsed.getValueText())) {
                return AbnormalFlag.POSITIVE;
            }
            return AbnormalFlag.NORMAL;
        }
        BigDecimal lower = item.getRefLower();
        BigDecimal upper = item.getRefUpper();

        if (parsed.getOperatorType() == OperatorType.BETWEEN) {
            // 区间结果：与参考区间取交集，完全在参考范围内为正常
            BigDecimal valueLow = stdValue;
            BigDecimal valueHigh = result.getValueHigh();
            if (valueHigh == null) {
                return AbnormalFlag.NORMAL;
            }
            if (lower != null && upper != null) {
                if (valueLow.compareTo(lower) >= 0 && valueHigh.compareTo(upper) <= 0) {
                    return AbnormalFlag.NORMAL;
                }
                return AbnormalFlag.HIGH;
            }
            return AbnormalFlag.NORMAL;
        }

        if (lower != null && stdValue.compareTo(lower) < 0) {
            return AbnormalFlag.LOW;
        }
        if (upper != null && stdValue.compareTo(upper) > 0) {
            return AbnormalFlag.HIGH;
        }
        return AbnormalFlag.NORMAL;
    }
}
