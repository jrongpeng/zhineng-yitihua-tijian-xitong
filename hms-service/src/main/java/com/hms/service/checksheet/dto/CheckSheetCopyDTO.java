package com.hms.service.checksheet.dto;

import lombok.Data;

/**
 * 复制模板入参。
 *
 * @author hms
 */
@Data
public class CheckSheetCopyDTO {

    /** 源模板ID */
    private String checkSheetTemplateId;

    /** 新模板名称，空则默认「源模板名称（副本）」 */
    private String templateName;
}
