package com.hms.admin.controller;

import cn.hutool.extra.pinyin.PinyinUtil;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 职业病处理意见（主数据）。
 *
 * <p>对应旧系统「职业病处理意见」列表：建议编码（JY+6 位序号）+ 建议内容，支持新增 / 编辑 / 删除，
 * 支持按建议内容、拼音简码、建议编码检索。数据落在 pe_occ_advice（逻辑删除）。</p>
 *
 * <p>启动时执行 classpath:occ-advice.sql 建表；表为空时导入旧系统历史 67 条（classpath:occ-advice-seed.sql）。</p>
 */
@RestController
@RequestMapping("/admin/v2/occ/advice")
@Tag(name = "职业病处理意见", description = "职业病处理意见建议编码与内容的维护")
public class OccAdviceController {

    private static final Logger log = LoggerFactory.getLogger(OccAdviceController.class);

    /** 编码前缀与起始序号，沿用旧系统 JY200001 起的号段 */
    private static final String CODE_PREFIX = "JY";
    private static final long CODE_BASE = 200001L;

    private final JdbcTemplate jdbc;

    public OccAdviceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            int ok = runSqlFile("occ-advice.sql");
            log.info("[OCC-ADVICE] 职业病处理意见表就绪，执行 {} 条语句", ok);
        } catch (Exception e) {
            log.warn("[OCC-ADVICE] 建表失败（可手动执行 sql/occ-advice.sql）: {}", e.getMessage());
            return;
        }
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_advice", Long.class);
            if (n == null || n == 0) {
                int ok = runSqlFile("occ-advice-seed.sql");
                Long n2 = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_advice", Long.class);
                log.info("[OCC-ADVICE] 导入旧系统历史建议 {} 条（执行 {} 条语句）", n2, ok);
            } else {
                log.info("[OCC-ADVICE] 已存在 {} 条建议，跳过历史导入", n);
            }
        } catch (Exception e) {
            log.warn("[OCC-ADVICE] 历史建议导入失败: {}", e.getMessage());
        }
        backfillPinyin();
    }

    /** 内容检索走拼音简码，启动时补齐历史数据 */
    private void backfillPinyin() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, content FROM pe_occ_advice WHERE IFNULL(pinyin_code,'')=''");
            for (Map<String, Object> r : rows) {
                jdbc.update("UPDATE pe_occ_advice SET pinyin_code=? WHERE id=?",
                        pinyinInitials(str(r.get("content"))), r.get("id"));
            }
            if (!rows.isEmpty()) log.info("[OCC-ADVICE] 补齐拼音简码 {} 条", rows.size());
        } catch (Exception e) {
            log.debug("[OCC-ADVICE] 拼音补齐跳过: {}", e.getMessage());
        }
    }

    // ==================== 接口 ====================

    @GetMapping("/page")
    @Operation(summary = "职业病处理意见分页列表")
    public R<Map<String, Object>> page(@RequestParam Map<String, String> q) {
        int pageNum = Math.max(1, intParam(q.get("pageNum"), 1));
        int pageSize = Math.min(200, Math.max(1, intParam(q.get("pageSize"), 20)));
        String keyword = trim(q.get("keyword"));
        StringBuilder where = new StringBuilder(" WHERE a.is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (!keyword.isEmpty()) {
            where.append(" AND (a.content LIKE ? OR a.advice_code LIKE ? OR a.pinyin_code LIKE ?) ");
            args.add("%" + keyword + "%");
            args.add("%" + keyword + "%");
            args.add("%" + keyword + "%");
        }
        try {
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_advice a " + where, Long.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(pageSize);
            pageArgs.add((pageNum - 1) * pageSize);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.id, a.advice_code, a.content, a.pinyin_code, a.status_flag, a.sort_no, a.created_at, a.updated_at "
                            + "FROM pe_occ_advice a " + where + " ORDER BY a.sort_no ASC, a.id ASC LIMIT ? OFFSET ?",
                    pageArgs.toArray());
            Map<String, Object> out = new LinkedHashMap<>();
            List<Map<String, Object>> list = new ArrayList<>();
            for (Map<String, Object> r : rows) list.add(camel(r));
            out.put("records", list);
            out.put("total", total == null ? 0 : total);
            out.put("pageNum", pageNum);
            out.put("pageSize", pageSize);
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "列表查询失败：" + e.getMessage());
        }
    }

    @GetMapping("/next-code")
    @Operation(summary = "下一个建议编码")
    public R<Map<String, Object>> nextCode() {
        try {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("adviceCode", nextAdviceCode());
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "编码生成失败：" + e.getMessage());
        }
    }

    @PostMapping("/save")
    @Operation(summary = "新增 / 编辑职业病处理意见")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        Long id = longParam(body.get("id"));
        String content = str(body.get("content"));
        String adviceCode = str(body.get("adviceCode"));
        if (content.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "建议内容不能为空");
        if (content.length() > 1000) return R.fail(BizCode.PARAM_ERROR, "建议内容不能超过 1000 字");
        try {
            if (id == null) {
                if (adviceCode.isEmpty()) adviceCode = nextAdviceCode();
                Long dup = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM pe_occ_advice WHERE advice_code = ? AND is_deleted = 0", Long.class, adviceCode);
                if (dup != null && dup > 0) return R.fail(BizCode.CONFLICT, "建议编码已存在：" + adviceCode);
                Long maxSort = jdbc.queryForObject(
                        "SELECT IFNULL(MAX(sort_no),0) FROM pe_occ_advice", Long.class);
                jdbc.update("INSERT INTO pe_occ_advice (advice_code, content, pinyin_code, status_flag, sort_no) "
                                + "VALUES (?,?,?,'1',?)",
                        adviceCode, content, pinyinInitials(content), (maxSort == null ? 0 : maxSort) + 1);
                id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            } else {
                Long exist = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM pe_occ_advice WHERE id = ? AND is_deleted = 0", Long.class, id);
                if (exist == null || exist == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "建议不存在：" + id);
                // 编码允许改，但改后的编码不能与其它建议重号
                if (!adviceCode.isEmpty()) {
                    Long dup = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pe_occ_advice WHERE advice_code = ? AND id <> ? AND is_deleted = 0",
                            Long.class, adviceCode, id);
                    if (dup != null && dup > 0) return R.fail(BizCode.CONFLICT, "建议编码已存在：" + adviceCode);
                    jdbc.update("UPDATE pe_occ_advice SET advice_code=? WHERE id=?", adviceCode, id);
                }
                jdbc.update("UPDATE pe_occ_advice SET content=?, pinyin_code=? WHERE id=?",
                        content, pinyinInitials(content), id);
            }
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, advice_code, content, pinyin_code, sort_no FROM pe_occ_advice WHERE id = ?", id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("advice", rows.isEmpty() ? null : camel(rows.get(0)));
            return R.ok(out);
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping("/remove")
    @Operation(summary = "删除职业病处理意见")
    public R<String> remove(@RequestBody Map<String, Object> body) {
        Long id = longParam(body.get("id"));
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "id 不能为空");
        try {
            int n = jdbc.update("UPDATE pe_occ_advice SET is_deleted = 1 WHERE id = ? AND is_deleted = 0", id);
            if (n == 0) return R.fail(BizCode.PARAM_NOT_FOUND, "建议不存在：" + id);
            return R.ok("已删除");
        } catch (Exception e) {
            return R.fail(BizCode.BIZ_ERROR, "删除失败：" + e.getMessage());
        }
    }

    // ==================== 内部 ====================

    /** 新编码：现有最大序号 + 1，冷启动从 JY200001 起 */
    private String nextAdviceCode() {
        Long max = jdbc.queryForObject(
                "SELECT IFNULL(MAX(CAST(SUBSTRING(advice_code, 3) AS UNSIGNED)), 0) FROM pe_occ_advice", Long.class);
        long next = (max == null || max < CODE_BASE) ? CODE_BASE : max + 1;
        String code = CODE_PREFIX + next;
        Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_advice WHERE advice_code = ?", Long.class, code);
        while (dup != null && dup > 0) {
            next++;
            code = CODE_PREFIX + next;
            dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_occ_advice WHERE advice_code = ?", Long.class, code);
        }
        return code;
    }

    private int runSqlFile(String name) throws Exception {
        ClassPathResource res = new ClassPathResource(name);
        String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int ok = 0;
        StringBuilder cur = new StringBuilder();
        for (String line : text.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("--")) continue;
            cur.append(line).append('\n');
            if (t.endsWith(";")) {
                String sql = cur.toString().trim().replaceAll(";\\s*$", "");
                cur.setLength(0);
                try {
                    if (sql.trim().toUpperCase().startsWith("INSERT")) {
                        jdbc.update(sql);
                    } else {
                        jdbc.execute(sql);
                    }
                    ok++;
                } catch (Exception e) {
                    log.warn("[OCC-ADVICE] SQL 执行失败[{}]: {}", name, e.getMessage());
                }
            }
        }
        return ok;
    }

    /** 下划线列名 -> 小驼峰 */
    private Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String k = e.getKey();
            StringBuilder sb = new StringBuilder();
            boolean up = false;
            for (char ch : k.toCharArray()) {
                if (ch == '_') {
                    up = true;
                    continue;
                }
                sb.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
            out.put(sb.toString(), e.getValue());
        }
        return out;
    }

    private static String pinyinInitials(String text) {        String v = str(text);
        if (v.isEmpty()) return "";
        try {
            String initials = PinyinUtil.getFirstLetter(v, "").toLowerCase().replaceAll("[^a-z0-9]", "");
            if (!initials.isEmpty()) return initials.substring(0, Math.min(120, initials.length()));
            return v.length() > 120 ? v.substring(0, 120) : v;
        } catch (Exception e) {
            return v.length() > 120 ? v.substring(0, 120) : v;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static int intParam(Object o, int def) {
        try {
            String s = str(o);
            if (s.isEmpty()) return def;
            return (int) Double.parseDouble(s);
        } catch (Exception e) {
            return def;
        }
    }

    private static Long longParam(Object o) {
        try {
            String s = str(o);
            if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
            return (long) Double.parseDouble(s);
        } catch (Exception e) {
            return null;
        }
    }
}
