package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 主数据「检查单」设置：检查单主表 + 组合项目明细（主子表）。
 * 贴合界面：下拉选择（新增 / 条码检查单 / 其他检查单）、主表格（名称/编号/试管颜色/试管价格，行增删改）、
 * 子表格（组合项目名称 / 拼音简码）。启动时幂等建表。
 */
@RestController
@RequestMapping("/admin/v2/md/check-sheet")
@Tag(name = "主数据·检查单", description = "检查单主子表维护")
public class CheckSheetSetupController {

    private static final Logger log = LoggerFactory.getLogger(CheckSheetSetupController.class);
    private final JdbcTemplate jdbc;

    public CheckSheetSetupController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static String s(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    @PostConstruct
    public void ensureTables() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS pe_check_sheet ("
                    + "sheet_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '检查单ID',"
                    + "sheet_code VARCHAR(32) NOT NULL UNIQUE COMMENT '检查单编号',"
                    + "sheet_name VARCHAR(128) NOT NULL COMMENT '检查单名称',"
                    + "sheet_type VARCHAR(20) NOT NULL DEFAULT '条码检查单' COMMENT '类型：条码检查单/其他检查单',"
                    + "tube_color VARCHAR(40) DEFAULT NULL COMMENT '试管颜色',"
                    + "tube_price DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '试管价格',"
                    + "alphabet VARCHAR(40) DEFAULT NULL COMMENT '拼音简码',"
                    + "status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0停用',"
                    + "sort_no INT NOT NULL DEFAULT 10 COMMENT '排序',"
                    + "remark VARCHAR(255) DEFAULT NULL COMMENT '备注',"
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at DATETIME DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查单主表'");
            jdbc.execute("CREATE TABLE IF NOT EXISTS pe_check_sheet_detail ("
                    + "detail_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '明细ID',"
                    + "sheet_id BIGINT NOT NULL COMMENT '所属检查单ID',"
                    + "combo_code VARCHAR(32) DEFAULT NULL COMMENT '组合项目编码',"
                    + "combo_name VARCHAR(128) NOT NULL COMMENT '组合项目名称',"
                    + "pinyin_code VARCHAR(64) DEFAULT NULL COMMENT '拼音简码',"
                    + "sort_no INT NOT NULL DEFAULT 10 COMMENT '排序',"
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "KEY idx_sheet (sheet_id)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查单组合项目明细'");
            log.info("[CHECK-SHEET-SETUP] 检查单主子表就绪");
        } catch (Exception e) {
            log.warn("[CHECK-SHEET-SETUP] 建表跳过: {}", e.getMessage());
        }
    }

    /** 下拉选项 + 主表列表（可按类型筛选）。 */
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) String sheetType,
                                        @RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT sheet_id AS sheetId, sheet_code AS sheetCode, sheet_name AS sheetName, "
                + "sheet_type AS sheetType, tube_color AS tubeColor, tube_price AS tubePrice, alphabet, status_flag AS statusFlag, "
                + "sort_no AS sortNo, remark, created_at AS createdAt FROM pe_check_sheet WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (!s(sheetType).isEmpty()) { sql.append("AND sheet_type=? "); args.add(s(sheetType)); }
        if (!s(keyword).isEmpty()) {
            sql.append("AND (sheet_name LIKE ? OR sheet_code LIKE ? OR alphabet LIKE ?) ");
            String like = "%" + s(keyword) + "%";
            args.add(like); args.add(like); args.add(like);
        }
        sql.append("ORDER BY sort_no, sheet_id");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("options", List.of("新增", "条码检查单", "其他检查单"));
        out.put("types", List.of("条码检查单", "其他检查单"));
        return R.ok(out);
    }

    /** 预览下一个编号：JCD + 6 位。 */
    @GetMapping("/next-code")
    public R<Map<String, Object>> nextCode() {
        long n = System.currentTimeMillis() % 1_000_000L;
        String code;
        int guard = 0;
        do {
            code = "JCD" + String.format("%06d", Math.floorMod(n + guard, 1_000_000L));
            guard++;
        } while (guard < 100 && jdbc.queryForObject("SELECT COUNT(*) FROM pe_check_sheet WHERE sheet_code=?", Long.class, code) > 0);
        return R.ok(map("code", code, "prefix", "JCD"));
    }

    /** 新增 / 修改主表。 */
    @PostMapping("/save")
    @Transactional
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        String code = s(body.get("sheetCode"));
        String name = s(body.get("sheetName"));
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写检查单名称");
        String type = s(body.get("sheetType"));
        if (type.isEmpty()) type = "条码检查单";
        String color = s(body.get("tubeColor"));
        String alphabet = s(body.get("alphabet"));
        String remark = s(body.get("remark"));
        double price = numberD(body.get("tubePrice"));
        int status = number(body.get("statusFlag")) == 0 ? 0 : 1;
        int sort = number(body.get("sortNo"));
        if (sort == 0) sort = 10;

        Long sheetId = body.get("sheetId") == null || s(body.get("sheetId")).isEmpty()
                ? null : Long.valueOf(s(body.get("sheetId")));
        if (sheetId == null) {
            if (code.isEmpty()) code = nextCodeInternal();
            jdbc.update("INSERT INTO pe_check_sheet (sheet_code,sheet_name,sheet_type,tube_color,tube_price,alphabet,status_flag,sort_no,remark) "
                            + "VALUES (?,?,?,?,?,?,?,?,?)",
                    code, name, type, nullIfEmpty(color), price, nullIfEmpty(alphabet), status, sort, nullIfEmpty(remark));
            sheetId = jdbc.queryForObject("SELECT sheet_id FROM pe_check_sheet WHERE sheet_code=?", Long.class, code);
        } else {
            jdbc.update("UPDATE pe_check_sheet SET sheet_name=?,sheet_type=?,tube_color=?,tube_price=?,alphabet=?,status_flag=?,sort_no=?,remark=? WHERE sheet_id=?",
                    name, type, nullIfEmpty(color), price, nullIfEmpty(alphabet), status, sort, nullIfEmpty(remark), sheetId);
            code = s(jdbc.queryForObject("SELECT sheet_code FROM pe_check_sheet WHERE sheet_id=?", String.class, sheetId));
        }
        return R.ok(map("sheetId", sheetId, "sheetCode", code));
    }

    /** 删除主表（级联删除明细）。 */
    @PostMapping("/delete")
    @Transactional
    public R<Boolean> delete(@RequestBody Map<String, Object> body) {
        Long id = body.get("sheetId") == null ? null : Long.valueOf(s(body.get("sheetId")));
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "缺少检查单ID");
        jdbc.update("DELETE FROM pe_check_sheet_detail WHERE sheet_id=?", id);
        jdbc.update("DELETE FROM pe_check_sheet WHERE sheet_id=?", id);
        return R.ok(true);
    }

    /** 查询某检查单下的组合项目明细。 */
    @GetMapping("/details")
    public R<List<Map<String, Object>>> details(@RequestParam String sheetId) {
        if (s(sheetId).isEmpty()) return R.ok(Collections.emptyList());
        return R.ok(jdbc.queryForList(
                "SELECT detail_id AS detailId, sheet_id AS sheetId, combo_code AS comboCode, combo_name AS comboName, "
                        + "pinyin_code AS pinyinCode, sort_no AS sortNo FROM pe_check_sheet_detail WHERE sheet_id=? ORDER BY sort_no, detail_id",
                Long.valueOf(s(sheetId))));
    }

    /** 新增 / 修改明细。 */
    @PostMapping("/detail-save")
    public R<Map<String, Object>> detailSave(@RequestBody Map<String, Object> body) {
        Long sheetId = body.get("sheetId") == null ? null : Long.valueOf(s(body.get("sheetId")));
        if (sheetId == null) return R.fail(BizCode.PARAM_ERROR, "缺少检查单ID");
        String name = s(body.get("comboName"));
        if (name.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "请填写组合项目名称");
        String code = s(body.get("comboCode"));
        String py = s(body.get("pinyinCode"));
        int sort = number(body.get("sortNo"));
        if (sort == 0) sort = 10;
        Long detailId = body.get("detailId") == null || s(body.get("detailId")).isEmpty()
                ? null : Long.valueOf(s(body.get("detailId")));
        if (detailId == null) {
            jdbc.update("INSERT INTO pe_check_sheet_detail (sheet_id,combo_code,combo_name,pinyin_code,sort_no) VALUES (?,?,?,?,?)",
                    sheetId, nullIfEmpty(code), name, nullIfEmpty(py), sort);
            detailId = jdbc.queryForObject("SELECT MAX(detail_id) FROM pe_check_sheet_detail WHERE sheet_id=?", Long.class, sheetId);
        } else {
            jdbc.update("UPDATE pe_check_sheet_detail SET combo_code=?,combo_name=?,pinyin_code=?,sort_no=? WHERE detail_id=? AND sheet_id=?",
                    nullIfEmpty(code), name, nullIfEmpty(py), sort, detailId, sheetId);
        }
        return R.ok(map("detailId", detailId));
    }

    /** 删除明细。 */
    @PostMapping("/detail-delete")
    public R<Boolean> detailDelete(@RequestBody Map<String, Object> body) {
        Long id = body.get("detailId") == null ? null : Long.valueOf(s(body.get("detailId")));
        if (id == null) return R.fail(BizCode.PARAM_ERROR, "缺少明细ID");
        jdbc.update("DELETE FROM pe_check_sheet_detail WHERE detail_id=?", id);
        return R.ok(true);
    }

    private String nextCodeInternal() {
        long n = System.currentTimeMillis() % 1_000_000L;
        for (int i = 0; i < 100; i++) {
            String code = "JCD" + String.format("%06d", Math.floorMod(n + i, 1_000_000L));
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM pe_check_sheet WHERE sheet_code=?", Long.class, code);
            if (c == null || c == 0) return code;
        }
        return "JCD" + System.nanoTime();
    }

    private static int number(Object v) {
        if (v == null) return 0;
        try { return (int) Math.round(Double.parseDouble(String.valueOf(v))); } catch (Exception e) { return 0; }
    }
    private static double numberD(Object v) {
        if (v == null) return 0;
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }
    private static Object nullIfEmpty(String v) { return v == null || v.isEmpty() ? null : v; }
    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }
}
