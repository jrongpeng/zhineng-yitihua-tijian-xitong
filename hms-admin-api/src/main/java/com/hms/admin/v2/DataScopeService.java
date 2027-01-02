package com.hms.admin.v2;

import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据权限执行层（S2-P1-4 第一批）。
 *
 * <p>配置表 {@code sys_user_data_scope} 的口径（与 SystemUserController 一致）：
 * <ul>
 *   <li>data_level：1 完整查看 / 2 仅项目结果 / 3 不可查看；</li>
 *   <li>scope_type：1 全院 / 2 指定院区（scope_ids = {@code org_campus.id}）/
 *       3 指定科室（scope_ids = {@code pe_exam_dept.id}）；</li>
 *   <li>start_time / end_time 非空时按时间窗生效（临时授权）。</li>
 * </ul>
 * 本服务把库里的配置翻译成「能直接拼进 SQL 的条件」并集中判定，
 * 业务接口只需调用 {@link #current()} 后决定是否加条件，避免各页各写一套。</p>
 *
 * @author hms
 */
@Slf4j
@Component
public class DataScopeService {

    private final JdbcTemplate jdbc;

    public DataScopeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 一次请求内生效的数据范围。 */
    public static class Scope {
        public Long userId;
        /** 1 完整 / 2 仅项目结果 / 3 不可查看 */
        public int dataLevel = 1;
        /** 1 全院 / 2 指定院区 / 3 指定科室 */
        public int scopeType = 1;
        public List<Long> campusIds = new ArrayList<>();
        public List<String> deptNames = new ArrayList<>();
        /** 无登录上下文（定时任务 / 内部调用）时为 true，按「不限制」处理并留痕。 */
        public boolean anonymous = false;

        /** 不可查看：调用方应直接返回空集，不要返回数据。 */
        public boolean denied() {
            return dataLevel >= 3;
        }

        /** 院区不限制。 */
        public boolean allCampus() {
            return scopeType != 2 || campusIds.isEmpty();
        }

        /** 仅项目结果（data_level=2）：可看检验/检查结果，不可看总检结论等文字性结论。 */
        public boolean projectResultOnly() {
            return dataLevel == 2;
        }

        /** 科室不限制。 */
        public boolean allDept() {
            return deptNames.isEmpty();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", userId);
            m.put("dataLevel", dataLevel);
            m.put("scopeType", scopeType);
            m.put("campusIds", campusIds);
            m.put("deptNames", deptNames);
            m.put("denied", denied());
            m.put("anonymous", anonymous);
            return m;
        }
    }

    /** 当前请求的登录用户范围；无上下文时返回「不限制」并在 debug 日志留痕。 */
    public Scope current() {
        LoginUser u = LoginUserContext.get();
        if (u == null) {
            Scope s = new Scope();
            s.anonymous = true;
            return s;
        }
        return ofUser(u.getUserId(), u.getCampusId(), u.getDataLevel());
    }

    /**
     * 当前写入数据应归属的院区 ID：优先登录用户的 campusId，其次机构主院区。
     *
     * <p>用于把新建的人员/订单/结算/报告发放记录打上院区标记，避免新数据成为「无院区」而在
     * 院区隔离视图里消失。主院区结果缓存 60 秒，减少每次插入都查库。</p>
     */
    public Long currentCampusId() {
        LoginUser u = LoginUserContext.get();
        if (u != null && u.getCampusId() != null) return u.getCampusId();
        Long cached = MAIN_CAMPUS_CACHE;
        if (cached != null && System.currentTimeMillis() - MAIN_CAMPUS_AT < 60_000L) return cached;
        try {
            List<Long> ids = jdbc.queryForList(
                    "SELECT id FROM org_campus WHERE is_main = 1 AND is_deleted = 0 ORDER BY id LIMIT 1", Long.class);
            Long id = ids.isEmpty() ? null : ids.get(0);
            MAIN_CAMPUS_CACHE = id;
            MAIN_CAMPUS_AT = System.currentTimeMillis();
            return id;
        } catch (Exception e) {
            log.warn("[DATA-SCOPE] 读取主院区失败: {}", e.getMessage());
            return null;
        }
    }

    private volatile Long MAIN_CAMPUS_CACHE;
    private volatile long MAIN_CAMPUS_AT;

    /** 指定用户的范围（供定时任务、导出等无上下文场景显式指定）。 */
    public Scope ofUser(Long userId, Long campusId, Integer jwtDataLevel) {
        Scope s = new Scope();
        s.userId = userId;
        if (jwtDataLevel != null) s.dataLevel = jwtDataLevel;
        if (userId == null) return s;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT data_level, scope_type, scope_ids FROM sys_user_data_scope WHERE user_id = ? "
                            + "AND (start_time IS NULL OR start_time <= NOW()) "
                            + "AND (end_time IS NULL OR end_time > NOW()) ORDER BY data_level", userId);
            if (rows.isEmpty()) {
                // 未配置数据范围：不限制（仅继承 JWT 的 dataLevel），
                // 显式配置 scope_type=2 才做院区隔离，避免默认把全院缩成单院区。
                return s;
            }
            int minLevel = Integer.MAX_VALUE;
            int scopeType = 1;
            List<Long> campusIds = new ArrayList<>();
            List<Long> deptIds = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                minLevel = Math.min(minLevel, intOf(r.get("data_level"), 1));
                int st = intOf(r.get("scope_type"), 1);
                if (st == 2) {
                    scopeType = 2;
                    campusIds.addAll(idList(r.get("scope_ids")));
                } else if (st == 3) {
                    scopeType = scopeType == 2 ? 2 : 3;
                    deptIds.addAll(idList(r.get("scope_ids")));
                }
            }
            s.dataLevel = minLevel == Integer.MAX_VALUE ? 1 : minLevel;
            s.scopeType = scopeType;
            // 院区：只有 scope_type=2（指定院区）才隔离；全院（1）与仅科室（3）都不按院区限制
            s.campusIds = scopeType == 2 ? campusIds : new ArrayList<>();
            // 科室 id → 科室名（业务表 pe_person 只存 dept_name 文本）
            if (!deptIds.isEmpty()) {
                String in = joinIds(deptIds);
                try {
                    s.deptNames = jdbc.queryForList(
                            "SELECT dept_name FROM pe_exam_dept WHERE id IN (" + in + ")", String.class);
                } catch (Exception e) {
                    log.warn("[DATA-SCOPE] 科室名解析失败 deptIds={}: {}", in, e.getMessage());
                }
            }
            return s;
        } catch (Exception e) {
            log.warn("[DATA-SCOPE] 读取数据范围失败，按不限制处理 userId={}: {}", userId, e.getMessage());
            return s;
        }
    }

    private static int intOf(Object o, int dft) {
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return dft;
        }
    }

    private static List<Long> idList(Object ids) {
        List<Long> out = new ArrayList<>();
        if (ids == null) return out;
        for (String s : String.valueOf(ids).split(",")) {
            if (s.isBlank()) continue;
            try {
                out.add(Long.parseLong(s.trim()));
            } catch (NumberFormatException ignore) {
                // 脏数据跳过
            }
        }
        return out;
    }

    private static String joinIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.length() == 0 ? "0" : sb.toString();
    }
}
