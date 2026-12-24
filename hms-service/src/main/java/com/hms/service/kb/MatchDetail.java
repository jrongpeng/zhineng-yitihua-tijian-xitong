package com.hms.service.kb;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则命中详情。
 *
 * @author hms
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MatchDetail {

    /** 是否命中 */
    private boolean hit;
    /** 命中的项目编码 */
    private List<String> matchedItemCodes = new ArrayList<>();
    /** 规则快照 */
    private List<String> ruleSnapshots = new ArrayList<>();
}
