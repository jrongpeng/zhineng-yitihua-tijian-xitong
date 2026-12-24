package com.hms.service.checksheet.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 打印参数视图对象。
 *
 * @author hms
 */
@Data
public class CheckSheetPrintConfigVO {

    private String configId;
    private String checkSheetTemplateId;
    private String paperSize;
    private Integer orientation;
    private String orientationName;
    private BigDecimal marginTop;
    private BigDecimal marginBottom;
    private BigDecimal marginLeft;
    private BigDecimal marginRight;
    private Integer titleFontSize;
    private Integer bodyFontSize;
    private String headerText;
    private String footerText;
    private Integer showLogoFlag;
    private Integer showBarcodeFlag;
    private Integer showQrFlag;
    private Integer printCopies;
    private Integer duplexFlag;
    private String duplexFlagName;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
