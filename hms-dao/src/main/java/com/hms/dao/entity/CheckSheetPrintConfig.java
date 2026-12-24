package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 检查单打印参数实体，对应 pe_check_sheet_print_config（一模板一份）。
 *
 * @author hms
 */
@Data
@TableName("pe_check_sheet_print_config")
public class CheckSheetPrintConfig {

    /** 打印参数ID（雪花ID） */
    @TableId(value = "config_id", type = IdType.INPUT)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long configId;

    /** 所属检查单模板ID */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long checkSheetTemplateId;

    /** 纸张：A4/A5/A4-2 */
    private String paperSize;

    /** 方向：1纵向/2横向 */
    private Integer orientation;

    /** 方向名称 */
    private String orientationName;

    /** 上边距(mm) */
    private BigDecimal marginTop;

    /** 下边距(mm) */
    private BigDecimal marginBottom;

    /** 左边距(mm) */
    private BigDecimal marginLeft;

    /** 右边距(mm) */
    private BigDecimal marginRight;

    /** 标题字号(pt) */
    private Integer titleFontSize;

    /** 正文字号(pt) */
    private Integer bodyFontSize;

    /** 页眉文本 */
    private String headerText;

    /** 页脚文本 */
    private String footerText;

    /** 打印院徽：1是/0否 */
    private Integer showLogoFlag;

    /** 打印条码：1是/0否 */
    private Integer showBarcodeFlag;

    /** 打印二维码：1是/0否 */
    private Integer showQrFlag;

    /** 打印份数1-5 */
    private Integer printCopies;

    /** 双面打印：1是/0否 */
    private Integer duplexFlag;

    /** 双面打印名称 */
    private String duplexFlagName;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
