package com.hms.dao.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 体检列表查询条件。
 *
 * @author hms
 */
@Data
public class VisitQuery {

    private Long institutionId;
    private List<Long> campusIds;
    private List<Integer> statusList;
    private String keyword;
    private LocalDateTime beginTime;
    private LocalDateTime endTime;
    private Long companyId;
    /** 页码，从1开始 */
    private Integer pageNum;
    /** 每页条数 */
    private Integer offset;
    private Integer pageSize;
}
