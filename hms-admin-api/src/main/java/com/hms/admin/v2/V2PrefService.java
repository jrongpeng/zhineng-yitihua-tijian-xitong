package com.hms.admin.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.util.SnowflakeIdWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * V2.0 个性化偏好持久化：表格筛选记忆、列筛选禁用、控制台点击统计与常用功能排序、
 * 菜单折叠与自定义图标、报告模板联动。
 *
 * <p>此前这些数据全在 {@link V2DataStore} 内存里，重启即丢。现改为落库（表早已建好但从未接线）：
 * <ul>
 *   <li>sys_table_filter / sys_table_filter_memory —— 列筛选禁用与条件记忆</li>
 *   <li>sys_user_menu_sort / sys_menu_click_log —— 点击计数、自定义排序、点击流水</li>
 *   <li>sys_menu_config —— 折叠状态与自定义图标（config_key 区分）</li>
 *   <li>report_template_ref —— 体检类型 → 报告模板联动</li>
 * </ul>
 * 读写统一「库优先、库空回退内存」，找不到用户时按 institution 0 / user 0 兜底。</p>
 *
 * @author hms
 */
@Component
public class V2PrefService {

    private static final Logger LOG = LoggerFactory.getLogger(V2PrefService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 单机构部署：偏好表 institution_id 统一写 0，与历史 sys_table_filter 数据保持一致。 */
    private static final long INST = 0L;
    private static final String KEY_COLLAPSED = "menu.collapsed";
    private static final String KEY_ICONS = "menu.icon";

    private final JdbcTemplate jdbc;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();
    private final Map<String, Long> uidCache = new ConcurrentHashMap<>();

    public V2PrefService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 用户 id 解析 ====================

    /** 前端传的是登录名（admin），偏好表 user_id 是 bigint，这里做一次映射并缓存。 */
    public long uidOf(String username) {
        String name = (username == null || username.isBlank()) ? "admin" : username.trim();
        Long hit = uidCache.get(name);
        if (hit != null) return hit;
        long id = 0L;
        try {
            List<Long> ids = jdbc.query("SELECT id FROM sys_user WHERE username=? LIMIT 1",
                    (rs, i) -> rs.getLong(1), name);
            if (!ids.isEmpty() && ids.get(0) != null) id = ids.get(0);
        } catch (Exception e) {
            LOG.warn("[PREF] 解析用户 {} 失败：{}", name, e.getMessage());
        }
        if (id > 0) uidCache.put(name, id);
        return id;
    }

    // ==================== 一、表格筛选 ====================

    /** 列筛选禁用清单：page_code 精确匹配 + 全局（*）。 */
    public Set<String> disabledColumns(String pageCode) {
        Set<String> out = new LinkedHashSet<>();
        try {
            jdbc.query("SELECT column_prop FROM sys_table_filter WHERE institution_id=? AND filter_disabled=1 "
                            + "AND (page_code=? OR page_code='*')",
                    rs -> {
                        out.add(rs.getString(1));
                    }, INST, pageCode == null ? "" : pageCode);
        } catch (Exception e) {
            LOG.warn("[PREF] 读取列筛选禁用失败：{}", e.getMessage());
        }
        return out;
    }

    /** 用户 + 页面维度的筛选条件记忆。 */
    public Map<String, Object> filterMemory(String username, String pageCode) {
        long uid = uidOf(username);
        try {
            List<String> rows = jdbc.query(
                    "SELECT `conditions` FROM sys_table_filter_memory WHERE institution_id=? AND user_id=? AND page_code=? LIMIT 1",
                    (rs, i) -> rs.getString(1), INST, uid, pageCode == null ? "" : pageCode);
            if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) return Map.of();
            return jsonMap(rows.get(0));
        } catch (Exception e) {
            LOG.warn("[PREF] 读取筛选记忆失败：{}", e.getMessage());
            return Map.of();
        }
    }

    public void saveFilterMemory(String username, String pageCode, Map<String, Object> cond) {
        long uid = uidOf(username);
        String code = pageCode == null ? "" : pageCode;
        String json = toJson(cond);
        try {
            List<Long> ids = jdbc.query(
                    "SELECT id FROM sys_table_filter_memory WHERE institution_id=? AND user_id=? AND page_code=? LIMIT 1",
                    (rs, i) -> rs.getLong(1), INST, uid, code);
            if (ids.isEmpty()) {
                jdbc.update("INSERT INTO sys_table_filter_memory(id,institution_id,user_id,page_code,`conditions`,updated_at) "
                        + "VALUES(?,?,?,?,?,NOW())", idWorker.nextId(), INST, uid, code, json);
            } else {
                jdbc.update("UPDATE sys_table_filter_memory SET `conditions`=?,updated_at=NOW() WHERE id=?",
                        json, ids.get(0));
            }
        } catch (Exception e) {
            LOG.warn("[PREF] 保存筛选记忆失败：{}", e.getMessage());
        }
    }

    // ==================== 二、菜单点击与常用功能排序 ====================

    /** 有点击记录的菜单（含自定义排序与置顶）。 */
    public List<Map<String, Object>> menuRows(String username) {
        long uid = uidOf(username);
        try {
            return jdbc.query("SELECT menu_code,click_count,sort_no,pinned FROM sys_user_menu_sort "
                            + "WHERE institution_id=? AND user_id=? AND click_count>0",
                    (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("menuCode", rs.getString("menu_code"));
                        m.put("clickCount", rs.getInt("click_count"));
                        m.put("sortNo", rs.getInt("sort_no"));
                        m.put("pinned", rs.getInt("pinned") == 1);
                        return m;
                    }, INST, uid);
        } catch (Exception e) {
            LOG.warn("[PREF] 读取常用功能失败：{}", e.getMessage());
            return List.of();
        }
    }

    /** 点一次：计数 +1 并写点击流水，返回最新计数。 */
    public int addClick(String username, String menuCode, String menuName, String terminal, String ip) {
        long uid = uidOf(username);
        int count = 1;
        try {
            List<Integer> cur = jdbc.query("SELECT click_count FROM sys_user_menu_sort "
                            + "WHERE institution_id=? AND user_id=? AND menu_code=? LIMIT 1",
                    (rs, i) -> rs.getInt(1), INST, uid, menuCode);
            if (cur.isEmpty()) {
                jdbc.update("INSERT INTO sys_user_menu_sort(id,institution_id,user_id,menu_code,click_count,sort_no,pinned,updated_at) "
                        + "VALUES(?,?,?,?,1,0,0,NOW())", idWorker.nextId(), INST, uid, menuCode);
            } else {
                count = cur.get(0) + 1;
                jdbc.update("UPDATE sys_user_menu_sort SET click_count=?,updated_at=NOW() "
                        + "WHERE institution_id=? AND user_id=? AND menu_code=?", count, INST, uid, menuCode);
            }
            jdbc.update("INSERT INTO sys_menu_click_log(id,institution_id,user_id,menu_code,menu_name,terminal,ip,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,NOW())",
                    idWorker.nextId(), INST, uid, menuCode, menuName, terminal, ip);
        } catch (Exception e) {
            LOG.warn("[PREF] 菜单点击落库失败 {}：{}", menuCode, e.getMessage());
        }
        return count;
    }

    /** 保存常用功能排序（pinned / sortNo），菜单不需先被点过也能置顶。 */
    public void saveSort(String username, List<Map<String, Object>> orders) {
        long uid = uidOf(username);
        for (int i = 0; i < orders.size(); i++) {
            Map<String, Object> o = orders.get(i);
            String code = o.get("menuCode") == null ? "" : String.valueOf(o.get("menuCode"));
            if (code.isBlank()) continue;
            int sort = o.get("sortNo") == null ? i : Integer.parseInt(String.valueOf(o.get("sortNo")));
            int pinned = isTrue(o.get("pinned")) ? 1 : 0;
            try {
                int n = jdbc.update("UPDATE sys_user_menu_sort SET sort_no=?,pinned=?,updated_at=NOW() "
                        + "WHERE institution_id=? AND user_id=? AND menu_code=?", sort, pinned, INST, uid, code);
                if (n == 0) {
                    jdbc.update("INSERT INTO sys_user_menu_sort(id,institution_id,user_id,menu_code,click_count,sort_no,pinned,updated_at) "
                            + "VALUES(?,?,?,?,0,?,?,NOW())", idWorker.nextId(), INST, uid, code, sort, pinned);
                }
            } catch (Exception e) {
                LOG.warn("[PREF] 保存排序失败 {}：{}", code, e.getMessage());
            }
        }
    }

    // ==================== 三、菜单折叠与自定义图标 ====================

    public boolean collapsed(String username) {
        long uid = uidOf(username);
        try {
            List<String> v = jdbc.query("SELECT config_value FROM sys_menu_config "
                    + "WHERE institution_id=? AND user_id=? AND config_key=? LIMIT 1",
                    (rs, i) -> rs.getString(1), INST, uid, KEY_COLLAPSED);
            return !v.isEmpty() && isTrue(v.get(0));
        } catch (Exception e) {
            LOG.warn("[PREF] 读取折叠状态失败：{}", e.getMessage());
            return false;
        }
    }

    public void saveCollapsed(String username, boolean collapsed) {
        long uid = uidOf(username);
        upsertConfig(uid, KEY_COLLAPSED, collapsed ? "true" : "false");
    }

    /** 自定义图标：整表一次读，config_key = menu.icon，config_value 为 {menuCode:{iconType,iconPath}}。 */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Object>> customIcons() {
        try {
            List<String> v = jdbc.query("SELECT config_value FROM sys_menu_config "
                    + "WHERE institution_id=? AND user_id=0 AND config_key=? LIMIT 1",
                    (rs, i) -> rs.getString(1), INST, KEY_ICONS);
            if (v.isEmpty() || v.get(0) == null || v.get(0).isBlank()) return Map.of();
            Map<String, Object> raw = jsonMap(v.get(0));
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            raw.forEach((k, val) -> {
                if (val instanceof Map<?, ?> mm) out.put(k, (Map<String, Object>) mm);
            });
            return out;
        } catch (Exception e) {
            LOG.warn("[PREF] 读取自定义图标失败：{}", e.getMessage());
            return Map.of();
        }
    }

    public Map<String, Object> saveIcon(String menuCode, Map<String, Object> icon) {
        Map<String, Map<String, Object>> all = new LinkedHashMap<>(customIcons());
        all.put(menuCode, icon);
        upsertConfig(0L, KEY_ICONS, toJson(all));
        return icon;
    }

    private void upsertConfig(long uid, String key, String value) {
        try {
            int n = jdbc.update("UPDATE sys_menu_config SET config_value=?,updated_at=NOW() "
                    + "WHERE institution_id=? AND user_id=? AND config_key=?", value, INST, uid, key);
            if (n == 0) {
                jdbc.update("INSERT INTO sys_menu_config(id,institution_id,user_id,config_key,config_value,updated_at) "
                        + "VALUES(?,?,?,?,?,NOW())", idWorker.nextId(), INST, uid, key, value);
            }
        } catch (Exception e) {
            LOG.warn("[PREF] 保存菜单配置 {} 失败：{}", key, e.getMessage());
        }
    }

    // ==================== 四、报告模板联动 ====================

    /** 体检类型 → 报告模板（report_template_ref.status=1）。 */
    public List<Map<String, Object>> reportTemplates(String examType) {
        List<Map<String, Object>> out = new ArrayList<>();
        String sql = "SELECT exam_type,template_id,template_version FROM report_template_ref WHERE status=1";
        try {
            List<Map<String, Object>> rows = (examType == null || examType.isBlank())
                    ? jdbc.query(sql + " ORDER BY exam_type,template_id", (rs, i) -> tplRow(rs.getString(1),
                    rs.getString(2), rs.getString(3)))
                    : jdbc.query(sql + " AND exam_type=? ORDER BY template_id", (rs, i) -> tplRow(rs.getString(1),
                    rs.getString(2), rs.getString(3)), examType);
            out.addAll(rows);
        } catch (Exception e) {
            LOG.warn("[PREF] 读取报告模板失败：{}", e.getMessage());
        }
        return out;
    }

    private static Map<String, Object> tplRow(String examType, String id, String version) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateId", id);
        m.put("templateName", defaultTplName(examType));
        m.put("templateVersion", version == null ? "" : version);
        m.put("examType", examType);
        return m;
    }

    private static String defaultTplName(String examType) {
        return switch (examType == null ? "" : examType) {
            case "HEALTH" -> "通用健康体检报告";
            case "OCCUP" -> "职业健康检查报告";
            case "CERT" -> "健康证报告";
            case "STUDENT" -> "学生健康体检报告";
            default -> "体检报告";
        };
    }

    // ==================== 工具 ====================

    private static boolean isTrue(Object o) {
        return o != null && ("true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o))
                || Boolean.TRUE.equals(o));
    }

    private static String toJson(Object o) {
        try {
            return MAPPER.writeValueAsString(o == null ? Map.of() : o);
        } catch (Exception e) {
            return "{}";
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonMap(String s) {
        try {
            Object o = MAPPER.readValue(s, Object.class);
            if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        } catch (Exception ignore) {
            // 非 JSON 时按空处理，避免脏数据阻塞接口
        }
        return Map.of();
    }
}
