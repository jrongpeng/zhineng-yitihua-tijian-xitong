package com.hms.service.checksheet.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 检查单模板列表视图对象（带明细数 itemCount）。
 *
 * @author hms
 */
@Data
public class CheckSheetTemplateListVO {

    private String checkSheetTemplateId;
    private String templateCode;
    private String templateName;
    private String alphabet;
    private String hospitalId;
    private String hospitalName;
    private Integer examinationCategory;
    private String examinationCategoryName;
    private Integer sexLimit;
    private String sexLimitName;
    private Integer maritalStatus;
    private String maritalStatusName;
    private Integer defaultFlag;
    private String defaultFlagName;
    private Integer activeFlag;
    private String activeFlagName;
    private Integer sort;
    private String memo;
    private Integer itemCount;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
