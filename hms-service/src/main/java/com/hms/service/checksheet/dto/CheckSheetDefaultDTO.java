package com.hms.service.checksheet.dto;

import lombok.Data;

/**
 * 设为默认 / 取消默认入参。
 *
 * @author hms
 */
@Data
public class CheckSheetDefaultDTO {

    /** 模板ID */
    private String checkSheetTemplateId;

    /** 是否默认：1是/0否 */
    private Integer defaultFlag;
}
