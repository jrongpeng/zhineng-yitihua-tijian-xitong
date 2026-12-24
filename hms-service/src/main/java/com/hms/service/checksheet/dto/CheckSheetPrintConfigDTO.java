package com.hms.service.checksheet.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 检查单打印参数入参。
 *
 * @author hms
 */
@Data
public class CheckSheetPrintConfigDTO {

    /** 打印参数ID */
    private String configId;

    /** 纸张：A4 / A5 / A4-2 */
    private String paperSize;

    /** 方向：1纵向 / 2横向 */
    private Integer orientation;

    /** 上边距(mm) 0-50 */
    private BigDecimal marginTop;

    /** 下边距(mm) 0-50 */
    private BigDecimal marginBottom;

    /** 左边距(mm) 0-50 */
    private BigDecimal marginLeft;

    /** 右边距(mm) 0-50 */
    private BigDecimal marginRight;

    /** 标题字号(pt) 10-24 */
    private Integer titleFontSize;

    /** 正文字号(pt) 8-14 */
    private Integer bodyFontSize;

    /** 页眉文本 ≤200 */
    private String headerText;

    /** 页脚文本 ≤200 */
    private String footerText;

    /** 是否打印院徽：1是/0否 */
    private Integer showLogoFlag;

    /** 是否打印条码：1是/0否 */
    private Integer showBarcodeFlag;

    /** 是否打印二维码：1是/0否 */
    private Integer showQrFlag;

    /** 打印份数 1-5 */
    private Integer printCopies;

    /** 是否双面打印：1是/0否 */
    private Integer duplexFlag;
}
