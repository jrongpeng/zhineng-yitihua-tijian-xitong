package com.hms.service.checksheet.dto;

import lombok.Data;

import java.util.List;

/**
 * 检查单模板保存入参（一次提交主表 + 明细 + 打印参数三层结构）。
 *
 * @author hms
 */
@Data
public class CheckSheetTemplateSaveDTO {

    /** 模板ID（字符串雪花ID），新建为空 */
    private String checkSheetTemplateId;

    /** 模板编码，新建留空则按 JCD + 6 位序号生成 */
    private String templateCode;

    /** 模板名称，必填 1-100 字 */
    private String templateName;

    /** 院区ID，空表示全院通用 */
    private String hospitalId;

    /** 体检类别编码 */
    private Integer examinationCategory;

    /** 性别限制：3不限/2女/1男 */
    private Integer sexLimit;

    /** 婚姻限制：0不限/1已婚/2未婚 */
    private Integer maritalStatus;

    /** 是否默认：1是/0否 */
    private Integer defaultFlag;

    /** 状态：1启用/0停用 */
    private Integer activeFlag;

    /** 排序号 */
    private Integer sort;

    /** 备注 */
    private String memo;

    /** 明细行（按提交顺序重排 sort = i * 10） */
    private List<CheckSheetTemplateItemDTO> items;

    /** 打印参数（不传则使用默认值） */
    private CheckSheetPrintConfigDTO printConfig;
}
