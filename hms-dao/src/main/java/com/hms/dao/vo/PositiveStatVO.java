package com.hms.dao.vo;

import lombok.Data;

import java.time.LocalDate;

/**
 * 阳性率统计展示对象。
 *
 * @author hms
 */
@Data
public class PositiveStatVO {

    private LocalDate statDate;
    private Long totalVisit;
    private Long positiveVisit;
    private Long levelA;
    private Long levelB;
}
