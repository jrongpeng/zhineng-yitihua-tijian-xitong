package com.hms.service.rule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 影像器官结节规则（mode=nodule）。
 *
 * <p>判定：分级给出的级别与尺寸档位级别取更严重者；再应用升级规则
 * （如甲状腺 4A 且 ≥10mm 升 B）；都没有时用 defaultLevel 兜底。</p>
 *
 * @author hms
 */
public class OrganRule {

    /** 器官名 */
    public String organ = "";

    /** 适用的检查项目名（子串匹配） */
    public List<String> items = new ArrayList<>();

    /** 病灶词 */
    public List<String> lesionWords = new ArrayList<>();

    /** 分级体系名，如 C-TIRADS */
    public String gradeSystem = "";

    /** 分级值 → 级别（空串=不报） */
    public Map<String, String> gradeMap = new LinkedHashMap<>();

    /** 尺寸档位（min 从大到小） */
    public List<RuleTier> sizeTiers = new ArrayList<>();

    /** 升级规则 */
    public List<UpgradeRule> upgrade = new ArrayList<>();

    /** 兜底级别 */
    public String defaultLevel = "D";

    /** 依据 */
    public String evidence = "";

    /**
     * 升级规则：满足 grades/echoes 且尺寸达标则升级。
     */
    public static class UpgradeRule {

        /** 适用分级值 */
        public List<String> grades = new ArrayList<>();

        /** 适用回声/密度关键词 */
        public List<String> echoes = new ArrayList<>();

        /** 尺寸门槛(mm) */
        public double minSize;

        /** 升级到的级别 */
        public String level = "";
    }
}
