package com.hms.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表格「列设置」记忆：勾选显示的列 + 拖动后的列顺序，按<b>当前操作人员</b>分别保存。
 *
 * <p>页面里的「列设置」弹层原来只存在浏览器 localStorage，换人、换机器就丢。
 * 这里改成落库 sys_table_column_pref（institution_id + user_id + page_code 唯一）：
 * 前端进入页面按登录账号读回，改动即时保存，点「恢复默认」时删除该人员的记录。</p>
 *
 * <p>pageCode 用表格自己的存储键（前端 ProTable 的 storageKey，如 hms-cols-inspect），
 * 同一页面里有多张表时也互不覆盖。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/v2/table-column")
@Tag(name = "表格列设置", description = "按操作人员记忆表格列显示与顺序")
public class TableColumnPrefController {

    private static final Logger log = LoggerFactory.getLogger(TableColumnPrefController.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public TableColumnPrefController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private Long instId() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getInstitutionId() == null ? 0L : u.getInstitutionId();
    }

    private Long userId() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUserId() == null ? 0L : u.getUserId();
    }

    private String loginName() {
        LoginUser u = LoginUserContext.get();
        return u == null || u.getUsername() == null ? "" : u.getUsername();
    }

    /** 操作人员真实姓名，用于「列设置」面板上标注这份配置属于谁。 */
    private String realName() {
        Long id = userId();
        if (id == null || id <= 0) return loginName();
        try {
            List<Map<String, Object>> r = jdbc.queryForList("SELECT real_name FROM sys_user WHERE id=?", id);
            if (!r.isEmpty() && r.get(0).get("real_name") != null) return String.valueOf(r.get(0).get("real_name"));
        } catch (Exception e) {
            log.warn("读取操作人员姓名失败: {}", e.getMessage());
        }
        return loginName();
    }

    @Operation(summary = "读取当前操作人员的列设置")
    @GetMapping("/get")
    public R<?> get(@RequestParam String pageCode) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pageCode", pageCode);
        out.put("userId", userId());
        out.put("userName", loginName());
        out.put("realName", realName());
        String json = null;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT columns_json FROM sys_table_column_pref WHERE institution_id=? AND user_id=? AND page_code=?",
                    instId(), userId(), pageCode);
            if (!rows.isEmpty() && rows.get(0).get("columns_json") != null) {
                json = String.valueOf(rows.get(0).get("columns_json"));
            }
        } catch (Exception e) {
            log.warn("读取列设置失败: {}", e.getMessage());
        }
        Map<String, Object> cfg = null;
        if (json != null && !json.isBlank()) {
            try { cfg = JSON.readValue(json, Map.class); } catch (Exception ignored) { cfg = null; }
        }
        out.put("saved", cfg != null);
        out.put("columns", cfg);
        return R.ok(out);
    }

    @Operation(summary = "保存当前操作人员的列设置")
    @PostMapping("/save")
    public R<?> save(@RequestBody Map<String, Object> body) {
        if (LoginUserContext.get() == null) return R.fail(BizCode.NO_LOGIN, "请先登录再保存列设置");
        String pageCode = str(body.get("pageCode"));
        if (pageCode.isBlank()) return R.fail(BizCode.PARAM_ERROR, "pageCode 不能为空");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("visible", body.get("visible") instanceof Map ? body.get("visible") : Map.of());
        cfg.put("order", body.get("order") instanceof List ? body.get("order") : List.of());
        String json;
        try {
            json = JSON.writeValueAsString(cfg);
        } catch (Exception e) {
            return R.fail(BizCode.SYSTEM_ERROR, "列设置序列化失败");
        }
        try {
            jdbc.update("INSERT INTO sys_table_column_pref (institution_id, user_id, page_code, columns_json, updated_at)"
                            + " VALUES (?,?,?,?,NOW())"
                            + " ON DUPLICATE KEY UPDATE columns_json=VALUES(columns_json), updated_at=NOW()",
                    instId(), userId(), pageCode, json);
            return R.ok(true);
        } catch (Exception e) {
            log.warn("保存列设置失败: {}", e.getMessage());
            return R.fail(BizCode.SYSTEM_ERROR, "保存列设置失败：" + e.getMessage());
        }
    }

    @Operation(summary = "恢复默认：删除当前操作人员在该表格上的列设置")
    @PostMapping("/reset")
    public R<?> reset(@RequestBody Map<String, Object> body) {
        if (LoginUserContext.get() == null) return R.fail(BizCode.NO_LOGIN, "请先登录");
        String pageCode = str(body.get("pageCode"));
        if (pageCode.isBlank()) return R.fail(BizCode.PARAM_ERROR, "pageCode 不能为空");
        try {
            jdbc.update("DELETE FROM sys_table_column_pref WHERE institution_id=? AND user_id=? AND page_code=?",
                    instId(), userId(), pageCode);
            return R.ok(true);
        } catch (Exception e) {
            log.warn("清除列设置失败: {}", e.getMessage());
            return R.fail(BizCode.SYSTEM_ERROR, "清除列设置失败：" + e.getMessage());
        }
    }

    @Operation(summary = "列设置保存情况一览（谁在什么时候改过哪张表）")
    @GetMapping("/list")
    public R<?> list(@RequestParam(required = false) String pageCode) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT p.institution_id, p.user_id, IFNULL(u.username,'') AS username, IFNULL(u.real_name,'') AS realName,"
                        + " p.page_code, p.updated_at FROM sys_table_column_pref p"
                        + " LEFT JOIN sys_user u ON u.id = p.user_id WHERE 1=1");
        if (pageCode != null && !pageCode.isBlank()) { sql.append(" AND p.page_code=?"); args.add(pageCode); }
        sql.append(" ORDER BY p.updated_at DESC LIMIT 200");
        try {
            return R.ok(jdbc.queryForList(sql.toString(), args.toArray()));
        } catch (Exception e) {
            log.warn("查询列设置一览失败: {}", e.getMessage());
            return R.ok(List.of());
        }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
}
