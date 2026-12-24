package com.hms.service.checksheet.dto;

import lombok.Data;

/**
 * 启停模板入参。
 *
 * @author hms
 */
@Data
public class CheckSheetActiveDTO {

    /** 模板ID */
    private String checkSheetTemplateId;

    /** 状态：1启用/0停用 */
    private Integer activeFlag;
}
