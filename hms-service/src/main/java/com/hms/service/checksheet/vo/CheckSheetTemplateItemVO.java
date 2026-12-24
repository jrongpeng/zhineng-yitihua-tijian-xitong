package com.hms.service.checksheet.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模板明细视图对象（名称字段均由服务端回填）。
 *
 * @author hms
 */
@Data
public class CheckSheetTemplateItemVO {

    private String itemId;
    private String checkSheetTemplateId;
    private Integer itemType;
    private String itemTypeName;
    private String refId;
    private String refCode;
    private String refName;
    private String hospitalDepartmentId;
    private String hospitalDepartmentName;
    private String groupTitle;
    private String displayName;
    private Integer sort;
    private Integer printFlag;
    private String printFlagName;
    private Integer newPageFlag;
    private String newPageFlagName;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
