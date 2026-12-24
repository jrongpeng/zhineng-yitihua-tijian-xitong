package com.hms.service.v2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.0 系统参数中心单元测试。
 *
 * @author hms
 */
class SysParamServiceTest {

    private SysParamService service;

    @BeforeEach
    void setUp() {
        service = new SysParamService();
    }

    @Test
    @DisplayName("六个内置参数均可读取且默认值正确")
    void builtinParams() {
        assertEquals("name,idCard,phone,gender,birthday",
                service.get(0L, SysParamService.KEY_REGISTER_REQUIRED));
        assertTrue(service.getBool(0L, SysParamService.KEY_TABLE_FILTER_REMEMBER));
        assertEquals("local", service.get(0L, SysParamService.KEY_MENU_COLLAPSE_PERSIST));
        assertEquals("online", service.get(0L, SysParamService.KEY_REPORT_PDF_MODE));
        assertEquals("local", service.get(0L, SysParamService.KEY_PRINT_MODE));
        assertEquals(0, new BigDecimal("85.00")
                .compareTo(service.getDecimal(0L, SysParamService.KEY_DISCOUNT_PERSONAL_MAX)));
    }

    @Test
    @DisplayName("参数列表返回六项且带元信息")
    void listMeta() {
        List<Map<String, Object>> list = service.list(0L);
        assertEquals(6, list.size());
        Map<String, Object> first = list.get(0);
        assertEquals("register.required.fields", first.get("paramKey"));
        assertEquals("register", first.get("groupCode"));
        assertEquals(Boolean.TRUE, first.get("overridable"));
        assertNotNull(first.get("remark"));
    }

    @Test
    @DisplayName("修改参数后缓存立即刷新，读取到新值")
    void saveRefreshesCache() {
        assertEquals("local", service.get(0L, SysParamService.KEY_PRINT_MODE));
        assertTrue(service.save(0L, SysParamService.KEY_PRINT_MODE, "server"));
        assertEquals("server", service.get(0L, SysParamService.KEY_PRINT_MODE));
        assertTrue(service.save(0L, SysParamService.KEY_TABLE_FILTER_REMEMBER, "false"));
        assertFalse(service.getBool(0L, SysParamService.KEY_TABLE_FILTER_REMEMBER));
    }

    @Test
    @DisplayName("非法枚举值、非法数字、未知键均被拒绝")
    void invalidValuesRejected() {
        assertFalse(service.save(0L, SysParamService.KEY_PRINT_MODE, "unknown"));
        assertFalse(service.save(0L, SysParamService.KEY_MENU_COLLAPSE_PERSIST, "server"));
        assertFalse(service.save(0L, SysParamService.KEY_DISCOUNT_PERSONAL_MAX, "abc"));
        assertFalse(service.save(0L, SysParamService.KEY_DISCOUNT_PERSONAL_MAX, "-1"));
        assertFalse(service.save(0L, "not.exists.key", "1"));
        assertEquals("local", service.get(0L, SysParamService.KEY_PRINT_MODE));
    }

    @Test
    @DisplayName("机构覆盖优先于全局默认，全局覆盖可向下继承")
    void overridePriority() {
        assertTrue(service.save(0L, SysParamService.KEY_PRINT_MODE, "server"));
        assertEquals("server", service.get(1001L, SysParamService.KEY_PRINT_MODE));
        assertTrue(service.save(1001L, SysParamService.KEY_PRINT_MODE, "local"));
        assertEquals("local", service.get(1001L, SysParamService.KEY_PRINT_MODE));
        assertEquals("server", service.get(1002L, SysParamService.KEY_PRINT_MODE));
    }

    @Test
    @DisplayName("登记必填字段从参数动态解析")
    void requiredFields() {
        assertEquals(List.of("name", "idCard", "phone", "gender", "birthday"),
                service.requiredFields(0L));
        assertTrue(service.save(0L, SysParamService.KEY_REGISTER_REQUIRED, "name, idCard , ,phone"));
        assertEquals(List.of("name", "idCard", "phone"), service.requiredFields(0L));
    }

    @Test
    @DisplayName("refreshAll 后仍能从默认与覆盖重新加载")
    void refreshAll() {
        assertTrue(service.save(1001L, SysParamService.KEY_PRINT_MODE, "server"));
        service.refreshAll();
        assertEquals("server", service.get(1001L, SysParamService.KEY_PRINT_MODE));
        assertEquals("local", service.get(1002L, SysParamService.KEY_PRINT_MODE));
    }
}
