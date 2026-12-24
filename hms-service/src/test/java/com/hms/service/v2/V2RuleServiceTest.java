package com.hms.service.v2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.0 结算折扣、折扣审批、名单匹配等业务规则单元测试。
 *
 * @author hms
 */
class V2RuleServiceTest {

    private static V2RuleService.Item item(String name, String price, String discount, boolean join) {
        return new V2RuleService.Item(name, new BigDecimal(price),
                discount == null ? null : new BigDecimal(discount), join);
    }

    @Test
    @DisplayName("整体折扣与单项折扣互斥：勾选整体后存在单项折扣即冲突")
    void discountExclusive() {
        List<V2RuleService.Item> items = List.of(
                item("血常规", "25.00", null, true),
                item("肝功能", "60.00", "90", true));
        assertTrue(V2RuleService.discountConflict(true, items));
        assertFalse(V2RuleService.discountConflict(false, items));
        assertFalse(V2RuleService.discountConflict(true,
                List.of(item("血常规", "25.00", null, true))));
    }

    @Test
    @DisplayName("单项折扣模式：按各项折扣率计算折后价与应收")
    void itemDiscountCalc() {
        List<V2RuleService.Item> items = List.of(
                item("血常规", "100.00", "80", true),
                item("肝功能", "60.00", null, true));
        V2RuleService.SettlementResult r = V2RuleService.calc(items, false, null, null, null);
        assertEquals(new BigDecimal("160.00"), r.originalAmount());
        assertEquals(new BigDecimal("140.00"), r.payableAmount());
        assertEquals(new BigDecimal("20.00"), r.discountAmount());
        assertFalse(r.overallMode());
        assertEquals(2, r.items().size());
    }

    @Test
    @DisplayName("整体折扣率模式：不参与打折的明细按原价计入")
    void overallDiscountCalc() {
        List<V2RuleService.Item> items = List.of(
                item("入职体检套餐", "280.00", null, true),
                item("追加项目（不参与打折）", "50.00", null, false));
        V2RuleService.SettlementResult r = V2RuleService.calc(items, true, new BigDecimal("85"), null, null);
        assertEquals(new BigDecimal("330.00"), r.originalAmount());
        // 280*0.85 + 50 = 238 + 50 = 288
        assertEquals(new BigDecimal("288.00"), r.payableAmount());
        assertEquals(new BigDecimal("42.00"), r.discountAmount());
        assertTrue(r.overallMode());
    }

    @Test
    @DisplayName("直接输入实付金额方式：应收取输入值并计算找零")
    void directAmountCalc() {
        List<V2RuleService.Item> items = List.of(item("套餐", "300.00", null, true));
        V2RuleService.SettlementResult r = V2RuleService.calc(items, true, null,
                new BigDecimal("250.00"), new BigDecimal("300.00"));
        assertEquals(new BigDecimal("250.00"), r.payableAmount());
        assertEquals(new BigDecimal("50.00"), r.changeAmount());
        assertEquals(new BigDecimal("300.00"), r.paidAmount());
    }

    @Test
    @DisplayName("超个人最大折扣率触发审批，未超限直接结算")
    void discountApproval() {
        assertFalse(V2RuleService.needApprove(new BigDecimal("90"), new BigDecimal("85")));
        assertFalse(V2RuleService.needApprove(new BigDecimal("85.00"), new BigDecimal("85")));
        assertTrue(V2RuleService.needApprove(new BigDecimal("80"), new BigDecimal("85")));
        assertTrue(V2RuleService.needApprove(new BigDecimal("70.50"), new BigDecimal("85")));
    }

    @Test
    @DisplayName("名单套餐名完全一致才自动分配，空格/别名进入待配对")
    void packageMatch() {
        List<String> contract = List.of("入职体检套餐", "职业健康套餐");
        V2RuleService.MatchResult auto = V2RuleService.matchPackage("入职体检套餐", contract);
        assertTrue(auto.auto());
        assertEquals(1, auto.matchStatus());

        V2RuleService.MatchResult space = V2RuleService.matchPackage("入职体检套餐 ", contract);
        assertFalse(space.auto());
        assertEquals(3, space.matchStatus());

        V2RuleService.MatchResult alias = V2RuleService.matchPackage("入职套餐", contract);
        assertFalse(alias.auto());
        assertEquals(3, alias.matchStatus());

        assertFalse(V2RuleService.matchPackage(null, contract).auto());
    }

    @Test
    @DisplayName("职业病与健康证展开扩展字段，其余类型为空")
    void examTypeExt() {
        Map<String, Object> occup = V2RuleService.examTypeExt("OCCUP");
        assertTrue(occup.containsKey("hazardFactors"));
        assertEquals(Boolean.FALSE, occup.get("certificateMark"));
        Map<String, Object> cert = V2RuleService.examTypeExt("CERT");
        assertEquals(Boolean.TRUE, cert.get("certificateMark"));
        assertEquals(12, cert.get("validMonths"));
        assertTrue(V2RuleService.examTypeExt("HEALTH").isEmpty());
        assertTrue(V2RuleService.examTypeExt("STUDENT").isEmpty());
    }

    @Test
    @DisplayName("必填字段解析去空白、去空项、去重且保序")
    void parseRequired() {
        assertEquals(List.of("name", "idCard", "phone"),
                V2RuleService.parseRequired("name, idCard , ,phone,name"));
        assertTrue(V2RuleService.parseRequired(null).isEmpty());
        assertTrue(V2RuleService.parseRequired("  ").isEmpty());
    }
}
