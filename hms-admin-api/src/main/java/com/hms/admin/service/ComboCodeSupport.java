package com.hms.admin.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 组合项目编码归一工具。
 *
 * <p>历史数据里 {@code pe_order_item.source_id} 有两种写法：标准的组合编码
 * {@code ZH000033}，以及登记/测试通道写入的 {@code pe_combo.id}（如 {@code 33}）。
 * 组合明细表 {@code pe_combo_item.combo_code} 只认标准编码，直接用数字去查必然查不到，
 * 表现为「组合项目下扫不出体检项目」。此处统一把两种写法归一到 {@code pe_combo.combo_code}。</p>
 *
 * @author hms
 */
@Component
public class ComboCodeSupport {

    private final JdbcTemplate jdbc;

    /**
     * 构造器注入。
     *
     * @param jdbc 数据源
     */
    public ComboCodeSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 把任意形态的组合标识归一成 {@code pe_combo.combo_code}。
     *
     * @param raw 原始标识：ZH000033 / 33 / zh33 / 空
     * @return 标准组合编码；无法识别时原样返回，保证调用方行为不退化
     */
    public String resolve(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) return v;
        if (v.toUpperCase().startsWith("ZH")) return v.toUpperCase();
        if (!v.matches("\\d+")) return v;
        // 1）把数字当作 pe_combo.id 反查（新登记通道的写法）
        try {
            List<String> byId = jdbc.queryForList("SELECT combo_code FROM pe_combo WHERE id=? LIMIT 1",
                    String.class, Long.valueOf(v));
            if (!byId.isEmpty() && byId.get(0) != null && !byId.get(0).isBlank()) return byId.get(0);
        } catch (Exception ignored) {
            // 表未就绪 / 非数字越界时继续走编码后缀兜底
        }
        // 2）把数字当作编码后六位兜底（ZH000033 <-> 33）
        try {
            List<String> byCode = jdbc.queryForList(
                    "SELECT combo_code FROM pe_combo WHERE RIGHT(combo_code, 6)=LPAD(?, 6, '0') ORDER BY id LIMIT 1",
                    String.class, v);
            if (!byCode.isEmpty() && byCode.get(0) != null && !byCode.get(0).isBlank()) return byCode.get(0);
        } catch (Exception ignored) {
            // 主数据不可用时保持原值
        }
        return v;
    }

    /**
     * 组合编码候选集：原值 + 归一键，供 IN 查询同时命中新旧两种写法。
     *
     * @param raw 原始标识
     * @return 去重后的候选列表，最多两项
     */
    public List<String> candidates(String raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) return new ArrayList<>();
        out.add(v);
        out.add(resolve(v));
        return new ArrayList<>(out);
    }
}
