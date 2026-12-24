package com.hms.service.parse;

import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.OperatorType;
import com.hms.common.enums.ParseStatus;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 结果解析输出对象。
 *
 * @author hms
 */
@Data
@Builder
public class ParseResult {

    /** 解析状态 */
    private ParseStatus parseStatus;
    /** 操作符类型 */
    private OperatorType operatorType;
    /** 解析出的数值（科学计数法已转 BigDecimal） */
    private BigDecimal valueDecimal;
    /** BETWEEN 上限 */
    private BigDecimal valueHigh;
    /** 标准化定性值 */
    private String valueText;
    /** 是否数值型结果 */
    private boolean numeric;
    /** 异常标志 */
    private AbnormalFlag abnormalFlag;
    /** 失败原因 */
    private String failReason;
}
