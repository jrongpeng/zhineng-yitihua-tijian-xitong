package com.hms.admin.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 导检单打印版式（系统参数 print.guide.layout）。
 *
 * <p>五套版式对应设计稿的五个版本，另保留 CUSTOM 用于「单据设计」页拖拽保存的自定义模板：</p>
 * <ul>
 *   <li>STD      标准表格：按科室顺序逐项的完整表格；</li>
 *   <li>ZONE     分区勾选：按楼层 / 科室分区，色块分组勾选；</li>
 *   <li>TIMELINE 时段行程：按时段排布的检查行程单；</li>
 *   <li>COMPACT  双栏紧凑：双栏列项 + 科室位置索引；</li>
 *   <li>CARD     卡片清单：卡片式核对清单，医生逐项勾选签名；</li>
 *   <li>CUSTOM   自定义设计稿：沿用 sys_slip_template 中拖拽设计的字段布局。</li>
 * </ul>
 *
 * <p>版式与打印通道（print.guide.engine）相互独立：JIMU 走积木报表在线设计稿，
 * ITEXT 走本枚举对应的 iText PDF 版式，HTML 走前端同名为 guideSlipLayouts.js 的 HTML 版式。</p>
 */
public enum GuideSlipLayout {

    STD("STD", "标准表格", "体检导检单", "按科室顺序逐项的完整表格，含完成勾选与医师签名"),
    ZONE("ZONE", "分区勾选", "体检导检单", "按楼层 / 科室分区，色块分组逐项勾选"),
    TIMELINE("TIMELINE", "时段行程", "体检行程单", "按时段排布的检查行程单，便于分流排队"),
    COMPACT("COMPACT", "双栏紧凑", "体检导检单", "双栏列项 + 科室位置索引，单页放更多项目"),
    CARD("CARD", "卡片清单", "体检核对单", "卡片式核对清单，医生逐项勾选并签名"),
    CUSTOM("CUSTOM", "自定义设计稿", "体检导检单", "单据设计页拖拽生成并保存的模板");

    private final String code;
    private final String label;
    private final String title;
    private final String desc;

    GuideSlipLayout(String code, String label, String title, String desc) {
        this.code = code;
        this.label = label;
        this.title = title;
        this.desc = desc;
    }

    public String getCode() { return code; }

    public String getLabel() { return label; }

    /** 单据标题（版式三为「体检行程单」、版式五为「体检核对单」）。 */
    public String getTitle() { return title; }

    public String getDesc() { return desc; }

    /** 积木报表里对应的报表编码（每个版式一张报表）。 */
    public static String reportCode(GuideSlipLayout layout) {
        if (layout == null) return "HMS_GUIDE_SLIP";
        return switch (layout) {
            case ZONE -> "HMS_GUIDE_SLIP_ZONE";
            case TIMELINE -> "HMS_GUIDE_SLIP_TIMELINE";
            case COMPACT -> "HMS_GUIDE_SLIP_COMPACT";
            case CARD -> "HMS_GUIDE_SLIP_CARD";
            default -> "HMS_GUIDE_SLIP";
        };
    }

    /** 积木报表主键（jimu_report.id，32 位以内），自定义版式复用标准表格报表。 */
    public static String reportId(GuideSlipLayout layout) {
        if (layout == null) return "hms-guide-slip-000000000000001";
        return switch (layout) {
            case ZONE -> "hms-guide-slip-zone-0000000001";
            case TIMELINE -> "hms-guide-slip-timeline-00001";
            case COMPACT -> "hms-guide-slip-compact-000001";
            case CARD -> "hms-guide-slip-card-00000001";
            default -> "hms-guide-slip-000000000000001";
        };
    }

    /** classpath 下的报表 JSON 模板文件名。 */
    public String jsonFile() {
        return switch (this) {
            case ZONE -> "guide-slip-zone.json";
            case TIMELINE -> "guide-slip-timeline.json";
            case COMPACT -> "guide-slip-compact.json";
            case CARD -> "guide-slip-card.json";
            default -> "guide-slip-std.json";
        };
    }

    public static final String DEFAULT_CODE = "STD";

    /** 兼容大小写与历史脏值，未知值回落标准表格。 */
    public static GuideSlipLayout of(String value) {
        String v = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        for (GuideSlipLayout l : values()) {
            if (l.code.equals(v)) return l;
        }
        return STD;
    }

    /** 供前端与参数中心展示的版式清单。 */
    public static List<Map<String, Object>> options() {
        List<Map<String, Object>> list = new java.util.ArrayList<>();
        for (GuideSlipLayout l : values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", l.code);
            m.put("label", l.label);
            m.put("title", l.title);
            m.put("desc", l.desc);
            list.add(m);
        }
        return list;
    }
}
