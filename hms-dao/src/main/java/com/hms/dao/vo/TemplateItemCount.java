package com.hms.dao.vo;

import lombok.Data;

/**
 * 模板明细数聚合结果（一次 GROUP BY 子查询回填列表 itemCount，避免 N+1）。
 *
 * @author hms
 */
@Data
public class TemplateItemCount {

    /** 模板ID */
    private Long templateId;

    /** 明细行数 */
    private Integer itemCount;
}
