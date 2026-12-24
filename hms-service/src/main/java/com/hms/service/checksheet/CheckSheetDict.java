package com.hms.service.checksheet;

import java.util.Set;

/**
 * 检查单设置字典口径（编码 -> 名称），与建表语句注释保持一致。
 *
 * @author hms
 */
public final class CheckSheetDict {

    /** 明细类型：组合项目 */
    public static final int ITEM_TYPE_COMBO = 1;
    /** 明细类型：体检项目 */
    public static final int ITEM_TYPE_EXAM = 2;
    /** 明细类型：分组标题 */
    public static final int ITEM_TYPE_GROUP = 3;
    /** 明细类型：固定文本 */
    public static final int ITEM_TYPE_TEXT = 4;

    /** 合法纸张 */
    public static final Set<String> PAPER_SIZES = Set.of("A4", "A5", "A4-2");

    private CheckSheetDict() {
    }

    public static String itemTypeName(Integer code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case ITEM_TYPE_COMBO -> "组合项目";
            case ITEM_TYPE_EXAM -> "体检项目";
            case ITEM_TYPE_GROUP -> "分组标题";
            case ITEM_TYPE_TEXT -> "固定文本";
            default -> null;
        };
    }

    public static String sexLimitName(Integer code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case 3 -> "不限";
            case 2 -> "女";
            case 1 -> "男";
            default -> null;
        };
    }

    public static String maritalStatusName(Integer code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case 0 -> "不限";
            case 1 -> "已婚";
            case 2 -> "未婚";
            default -> null;
        };
    }

    public static String yesNoName(Integer code) {
        return Integer.valueOf(1).equals(code) ? "是" : "否";
    }

    public static String activeName(Integer code) {
        return Integer.valueOf(1).equals(code) ? "启用" : "停用";
    }

    public static String orientationName(Integer code) {
        return Integer.valueOf(2).equals(code) ? "横向" : "纵向";
    }

    public static String categoryName(Integer code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case 1 -> "健康体检";
            case 2 -> "职业病体检";
            case 3 -> "健康证体检";
            default -> null;
        };
    }
}
