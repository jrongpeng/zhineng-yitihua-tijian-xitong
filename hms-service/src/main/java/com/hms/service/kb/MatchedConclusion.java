package com.hms.service.kb;

import com.hms.dao.entity.KbConclusion;
import lombok.Builder;
import lombok.Data;

/**
 * 匹配到的结论及元信息。
 *
 * @author hms
 */
@Data
@Builder
public class MatchedConclusion {

    private KbConclusion conclusion;
    /** 最小规则优先级 */
    private int priority;
    /** 互斥组，为空表示不互斥 */
    private String exclusiveGroup;
    /** 命中详情 */
    private MatchDetail matchDetail;
}
