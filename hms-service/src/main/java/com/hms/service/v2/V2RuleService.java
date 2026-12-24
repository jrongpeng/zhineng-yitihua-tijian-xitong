package com.hms.service.v2;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * V2.0 九项优化中的核心业务规则（纯函数，便于单元测试）。
 *
 * <p>覆盖：单项与整体折扣互斥、折扣率/直接输入实付金额两种结算方式、超个人
 * 最大折扣率触发审批、团体名单套餐名完全一致自动分配、体检类型扩展字段、
 * 现场登记必填字段解析。</p>
 *
 * @author hms
 */
public final class V2RuleService {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final int SCALE = 2;

    private V2RuleService() {
    }

    /** 结算明细项。itemDiscount 为单项折扣率(%)，为空表示不打折。 */
    public record Item(String name, BigDecimal price, BigDecimal itemDiscount, boolean joinDiscount) {
    }

    /** 单项折后结果。 */
    public record ItemResult(String name, BigDecimal price, BigDecimal discountPrice) {
    }

    /** 结算计算结果。effectiveDiscount 为折算后的整体折扣率(%)，100 表示无折扣。 */
    public record SettlementResult(BigDecimal originalAmount, BigDecimal discountAmount,
                                   BigDecimal payableAmount, BigDecimal paidAmount,
                                   BigDecimal changeAmount, BigDecimal effectiveDiscount,
                                   boolean overallMode, List<ItemResult> items) {
    }

    /** 名单套餐匹配结果。auto=true 表示名称完全一致自动分配。 */
    public record MatchResult(boolean auto, String packageName, int matchStatus) {
    }

    /**
     * 单项折扣与整体折扣互斥校验：勾选整体折扣后，任何单项折扣都不可再用。
     *
     * @return true 表示存在冲突，应拒绝提交
     */
    public static boolean discountConflict(boolean overall, List<Item> items) {
        if (!overall || items == null) return false;
        return items.stream().anyMatch(i -> i.itemDiscount() != null
                && i.itemDiscount().compareTo(HUNDRED) < 0);
    }

    /**
     * 结算金额计算。
     *
     * <p>整体模式：可传整体折扣率(%)，也可直接传实付金额 directPayable（二选一，
     * directPayable 优先）；joinDiscount=false 的明细不参与整体打折，按原价计入。</p>
     * <p>单项模式：每项按自身折扣率计算，未填折扣率的项按原价。</p>
     *
     * @param items           本次项目明细
     * @param overall         是否勾选整体折扣
     * @param overallDiscount 整体折扣率(%)，如 85 表示 85 折
     * @param directPayable   直接输入的实付/应收金额，可为空
     * @param paidAmount      实收金额，用于计算找零
     */
    public static SettlementResult calc(List<Item> items, boolean overall,
                                        BigDecimal overallDiscount, BigDecimal directPayable,
                                        BigDecimal paidAmount) {
        List<Item> safe = items == null ? List.of() : items;
        BigDecimal original = safe.stream().map(Item::price).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<ItemResult> results = new ArrayList<>();
        BigDecimal payable;

        if (overall) {
            BigDecimal discountable = safe.stream()
                    .filter(Item::joinDiscount).map(Item::price).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal fixed = original.subtract(discountable);
            if (directPayable != null) {
                payable = directPayable;
            } else {
                BigDecimal rate = overallDiscount == null ? HUNDRED : overallDiscount;
                payable = fixed.add(discountable.multiply(rate).divide(HUNDRED, SCALE, RoundingMode.HALF_UP));
            }
            for (Item i : safe) {
                // 整体模式下单项折扣不生效，明细统一展示折后价（按整体比例分摊仅用于展示）
                BigDecimal share = original.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.ZERO
                        : i.price().multiply(payable).divide(original, SCALE, RoundingMode.HALF_UP);
                results.add(new ItemResult(i.name(), i.price(), share));
            }
        } else {
            payable = BigDecimal.ZERO;
            for (Item i : safe) {
                BigDecimal rate = i.itemDiscount() == null ? HUNDRED : i.itemDiscount();
                BigDecimal after = i.price().multiply(rate).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
                results.add(new ItemResult(i.name(), i.price(), after));
                payable = payable.add(after);
            }
        }

        payable = payable.setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal discount = original.subtract(payable).setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal paid = paidAmount == null ? payable : paidAmount.setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal change = paid.subtract(payable).setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal effective = original.compareTo(BigDecimal.ZERO) == 0
                ? HUNDRED
                : payable.multiply(HUNDRED).divide(original, SCALE, RoundingMode.HALF_UP);
        return new SettlementResult(original.setScale(SCALE, RoundingMode.HALF_UP), discount,
                payable, paid, change, effective, overall, results);
    }

    /**
     * 是否超出个人最大折扣率，需要走折扣审批。
     *
     * <p>personalMax 语义为「最多允许打几折」，如 85.00 表示最低 85 折；
     * 实际折扣率低于该值即视为超限。</p>
     *
     * @param effectiveDiscount 折算后的实际折扣率(%)
     * @param personalMax       个人最大折扣率(%)
     */
    public static boolean needApprove(BigDecimal effectiveDiscount, BigDecimal personalMax) {
        if (effectiveDiscount == null || personalMax == null) return false;
        return effectiveDiscount.compareTo(personalMax) < 0;
    }

    /**
     * 团体名单套餐匹配：名单套餐名称与合同套餐名称完全一致时自动分配，
     * 不一致（含空格、别名、大小写差异）标记为待配对，需手工配对并留痕。
     *
     * @param rosterPackageName   名单中的套餐名称
     * @param contractPackageNames 合同下套餐名称列表
     */
    public static MatchResult matchPackage(String rosterPackageName, List<String> contractPackageNames) {
        if (rosterPackageName == null || contractPackageNames == null) {
            return new MatchResult(false, null, 3);
        }
        boolean exactly = contractPackageNames.stream().anyMatch(rosterPackageName::equals);
        return exactly
                ? new MatchResult(true, rosterPackageName, 1)
                : new MatchResult(false, rosterPackageName, 3);
    }

    /**
     * 体检类型扩展字段：职业病与健康证展开职业危害因素与发证标记，其余为空。
     */
    public static Map<String, Object> examTypeExt(String examType) {
        Map<String, Object> m = new LinkedHashMap<>();
        if ("OCCUP".equals(examType)) {
            m.put("hazardFactors", List.of("粉尘", "噪声", "化学毒物", "放射线"));
            m.put("certificateMark", false);
        } else if ("CERT".equals(examType)) {
            m.put("hazardFactors", List.of());
            m.put("certificateMark", true);
            m.put("validMonths", 12);
        }
        return m;
    }

    /**
     * 现场登记必填字段解析：逗号分隔、去空白、忽略空项、保持顺序、去重。
     */
    public static List<String> parseRequired(String value) {
        if (value == null || value.isBlank()) return List.of();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : value.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) set.add(t);
        }
        return new ArrayList<>(set);
    }
}
