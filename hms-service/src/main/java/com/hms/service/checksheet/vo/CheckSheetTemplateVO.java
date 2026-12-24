package com.hms.service.checksheet.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 检查单模板详情视图对象（主表 + 明细 + 打印参数）。
 *
 * @author hms
 */
@Data
public class CheckSheetTemplateVO {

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
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private String createBy;
    private String updateBy;

    /** 明细行，按 sort 升序 */
    private List<CheckSheetTemplateItemVO> items = new ArrayList<>();

    /** 打印参数（一模板一份） */
    private CheckSheetPrintConfigVO printConfig;
}
