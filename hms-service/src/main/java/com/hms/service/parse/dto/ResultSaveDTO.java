package com.hms.service.parse.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 结果保存请求（LIS/PACS/手工统一入口）。
 *
 * @author hms
 */
@Data
public class ResultSaveDTO {

    private Long institutionId;
    private Long campusId;
    private Long visitId;
    private Long orderItemId;
    private String itemCode;
    /** 原始结果文本，只读不可改写 */
    private String rawText;
    /** 结果类型：1数值 2定性 3文本 4影像所见 */
    private Integer resultType;
    private String unit;
    /** 来源：1接口 2手工 3补录 */
    private Integer sourceType;
    private String deviceNo;
    private Long performerId;
    private LocalDateTime resultTime;
    private String reportText;
}
