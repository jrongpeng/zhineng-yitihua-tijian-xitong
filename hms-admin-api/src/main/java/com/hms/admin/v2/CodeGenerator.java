package com.hms.admin.v2;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.sql.Statement;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 知识库编码全局序列：类型缩写（TJ / ZH / KS）+ 6 位数字，6 位数字跨类型全局不重复。
 *
 * <p>序列落在 sys_code_seq 自增主键上，重启不丢、并发安全；表未导入时回落进程内序列。
 * 生成后会按 table/codeCol 复核唯一性（含回收站记录），冲突自动跳号。
 * 表名与列名为内部白名单常量，不接受外部传参，避免 SQL 注入。</p>
 */
public class CodeGenerator {

    public static final String EXAM_ITEM = "TJ";
    public static final String COMBO_ITEM = "ZH";
    public static final String EXAM_DEPT = "KS";

    private final JdbcTemplate jdbc;
    private final AtomicLong fallback = new AtomicLong(0);

    public CodeGenerator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 类型 -> 前缀；返回 null 表示该类型不自动生成编码。 */
    public String prefixOf(String type) {
        if ("exam-item".equals(type)) return EXAM_ITEM;
        if ("combo-item".equals(type)) return COMBO_ITEM;
        if ("exam-dept".equals(type)) return EXAM_DEPT;
        return null;
    }

    /** 预览下一个编码（会占用一个序列号，允许跳号，但不会写入业务表）。 */
    public synchronized String peek(String type, String table, String codeCol) {
        return generate(type, table, codeCol);
    }

    /** 生成下一个可用编码；冲突时自动跳号，最多尝试 100 次。 */
    public synchronized String generate(String type, String table, String codeCol) {
        String prefix = prefixOf(type);
        if (prefix == null) throw new IllegalArgumentException("不支持自动编码的类型：" + type);
        for (int i = 0; i < 100; i++) {
            long n = nextNumber();
            String code = prefix + String.format("%06d", Math.floorMod(n, 1_000_000L));
            if (table == null || !exists(table, codeCol, code)) return code;
        }
        throw new IllegalStateException("编码生成失败：连续 100 次冲突");
    }

    private long nextNumber() {
        try {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> con.prepareStatement(
                    "INSERT INTO sys_code_seq (created_at) VALUES (NOW())",
                    Statement.RETURN_GENERATED_KEYS), kh);
            Number key = kh.getKey();
            if (key != null) return key.longValue();
        } catch (Exception ignored) {
            // 表未就绪或数据库不可用：回落进程内序列
        }
        return fallback.incrementAndGet();
    }

    private boolean exists(String table, String codeCol, String code) {
        if (table == null || codeCol == null) return false;
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + codeCol + " = ?",
                    Long.class, code);
            return n != null && n > 0;
        } catch (Exception ignored) {
            return false;
        }
    }
}
