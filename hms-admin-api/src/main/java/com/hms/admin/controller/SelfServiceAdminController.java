package com.hms.admin.controller;

import com.hms.admin.service.report.ReportDeliveryKit;
import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 自助服务（P2-3）管理台侧：入口二维码、使用统计、访问留痕。
 *
 * <p>C 端页面本身在 {@link SelfServiceController}（{@code /open/self/**}，免登录签名凭证）；
 * 这里是给运营与前台用的「把这套东西铺出去并盯住它」的部分——</p>
 *
 * <ul>
 *   <li><b>入口二维码</b>：把 {@code /open/self} 生成二维码，可直接打印贴在自助机或候检区，
 *       患者扫码进手机版，自助机全屏打开同一地址即可。</li>
 *   <li><b>使用统计</b>：今日 / 近 7 日的核验、报到、导检单、缴费、报告、问卷动作次数，
 *       以及被拒绝次数（拒绝多说明引导有问题，不一定是患者操作问题）。</li>
 *   <li><b>访问留痕</b>：按动作、结果、体检号查 {@code self_service_log}，
 *       自助机是公共场所设备，出问题要能追到是哪台机器哪一刻做了什么。</li>
 * </ul>
 */
@RestController
@RequestMapping("/admin/v2/self")
@Tag(name = "自助服务管理台", description = "入口二维码、使用统计、访问留痕")
public class SelfServiceAdminController {

    private static final Logger log = LoggerFactory.getLogger(SelfServiceAdminController.class);

    private static final Map<String, String> ACTION_NAME = new LinkedHashMap<>();

    static {
        ACTION_NAME.put("AUTH", "身份核验");
        ACTION_NAME.put("HOME", "查看体检单");
        ACTION_NAME.put("ARRIVE", "自助报到");
        ACTION_NAME.put("GUIDE", "导检单打印");
        ACTION_NAME.put("PAY", "缴费查询");
        ACTION_NAME.put("REPORT", "报告查询");
        ACTION_NAME.put("OCC", "职业问卷");
    }

    private final JdbcTemplate jdbc;

    private final com.hms.security.jwt.JwtTokenService jwtTokenService;

    public SelfServiceAdminController(JdbcTemplate jdbc,
                                      com.hms.security.jwt.JwtTokenService jwtTokenService) {
        this.jdbc = jdbc;
        this.jwtTokenService = jwtTokenService;
    }

    @Operation(summary = "自助服务入口信息（地址 + 二维码 + 统计）")
    @GetMapping("/entry")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> entry(HttpServletRequest request) {
        String base = baseUrl(request);
        String entryUrl = base + "/open/self";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entryUrl", entryUrl);
        out.put("qrUrl", base + "/admin/v2/self/qr.png?t=" + System.currentTimeMillis());
        out.put("baseUrl", param("self.service.base_url", ""));
        out.put("autoBaseUrl", base);
        out.put("centerName", param("print.center.name", "健康体检中心"));
        out.put("centerTel", param("print.center.tel", ""));
        out.put("kioskTip", "自助机：浏览器全屏打开上面的地址，设置为「始终允许弹窗 / 不熄屏」即可作为签到与打单终端。");
        out.put("phoneTip", "手机：扫码进入，凭体检号 + 手机后 4 位或身份证后 6 位核验，有效期 120 分钟。");
        out.put("stats", stats());
        out.put("actions", ACTION_OPTIONS);
        return R.ok(out);
    }

    @Operation(summary = "入口二维码 PNG（支持 tk 查询参数，便于 <img> 直接引用）")
    @GetMapping(value = "/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(HttpServletRequest request,
                                     @RequestParam(defaultValue = "360") int size,
                                     @RequestParam(value = "tk", required = false) String tk) {
        if (!qrAllowed(request, tk)) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .contentType(MediaType.IMAGE_PNG).build();
        }
        String url = baseUrl(request) + "/open/self";
        int s = Math.min(720, Math.max(160, size));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .header("Cache-Control", "no-store")
                .body(ReportDeliveryKit.qrPng(url, s));
    }

    /**
     * 二维码鉴权：{@code <img>} 请求带不了 Authorization 头，允许用 {@code ?tk=<accessToken>} 传 token；
     * 拿到 token 后与 header 一样按 JWT 解析并校验权限，校验不过直接 403。
     */
    private boolean qrAllowed(HttpServletRequest request, String tk) {
        String token = tk;
        if (token == null || token.isEmpty()) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                token = auth.substring(7);
            }
        }
        if (token == null || token.isEmpty()) {
            return false;
        }
        try {
            io.jsonwebtoken.Claims claims = jwtTokenService.parse(token);
            Object perms = claims.get("permissions");
            if (perms instanceof List<?> list) {
                return list.contains("exam:register:list") || list.contains("*") || list.contains("*:*");
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    @Operation(summary = "使用统计（今日 / 近 7 日）")
    @GetMapping("/stats")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> statsApi() {
        return R.ok(stats());
    }

    @Operation(summary = "保存自助服务对外地址（写 sys_param，二维码按它生成）")
    @PostMapping("/base-url")
    @RequiresPerm("sys:config")
    public R<Map<String, Object>> saveBaseUrl(@RequestBody Map<String, Object> body) {
        String raw = body == null || body.get("baseUrl") == null ? "" : String.valueOf(body.get("baseUrl")).trim();
        // 只接受 http(s) 开头的绝对地址，避免写出二维码扫不动的相对路径
        if (!raw.isEmpty() && !raw.matches("^https?://[^\\s]+$")) {
            return R.fail("SELF_BASE_URL", "请输入以 http:// 或 https:// 开头的完整地址，例如 http://192.168.1.20:8079");
        }
        String value = raw.replaceAll("/+$", "");
        try {
            List<Map<String, Object>> exists = jdbc.queryForList(
                    "SELECT id FROM sys_param WHERE param_key='self.service.base_url' AND IFNULL(is_deleted,0)=0 LIMIT 1");
            if (exists.isEmpty()) {
                jdbc.update("INSERT INTO sys_param (institution_id, param_key, param_value, param_type, default_value,"
                                + " overridable, group_code, param_name, remark, created_by, created_at)"
                                + " VALUES (1,'self.service.base_url',?,'2','',1,'self','自助服务对外地址',"
                                + " '生成入口二维码用的地址，如 http://192.168.1.20:8079；留空则按访问者访问地址自动推断',"
                                + " 1, NOW())", value);
            } else {
                jdbc.update("UPDATE sys_param SET param_value=?, updated_at=NOW() WHERE id=?",
                        value, exists.get(0).get("id"));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("baseUrl", value);
            out.put("effective", value.isBlank() ? "按访问地址自动推断" : value);
            return R.ok(out);
        } catch (Exception e) {
            log.warn("[SELF-ADMIN] 保存对外地址失败: {}", e.getMessage());
            return R.fail("SELF_BASE_URL", "保存失败：" + e.getMessage());
        }
    }

    @Operation(summary = "访问留痕分页")
    @GetMapping("/log/page")
    @RequiresPerm("exam:register:list")
    public R<Map<String, Object>> logPage(@RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "20") int size,
                                          @RequestParam(required = false) String action,
                                          @RequestParam(required = false) String result,
                                          @RequestParam(required = false) String keyword) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (action != null && !action.isBlank()) {
            where.append(" AND action = ?");
            args.add(action.trim());
        }
        if (result != null && !result.isBlank()) {
            where.append(" AND result = ?");
            args.add(result.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (pe_no LIKE ? OR detail LIKE ? OR ip LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        int p = Math.max(1, page);
        int s = Math.min(200, Math.max(5, size));
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM self_service_log" + where,
                    Long.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(s);
            pageArgs.add((p - 1) * s);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id AS id, IFNULL(pe_no,'') AS peNo, action AS action, result AS result,"
                            + " IFNULL(detail,'') AS detail, IFNULL(ip,'') AS ip,"
                            + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS createdAt"
                            + " FROM self_service_log" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                    pageArgs.toArray());
            for (Map<String, Object> r : rows) {
                r.put("actionName", ACTION_NAME.getOrDefault(String.valueOf(r.get("action")), String.valueOf(r.get("action"))));
                r.put("resultName", switch (String.valueOf(r.get("result"))) {
                    case "OK" -> "成功";
                    case "DENY" -> "拒绝";
                    case "FAIL" -> "失败";
                    default -> String.valueOf(r.get("result"));
                });
            }
            out.put("total", total == null ? 0 : total);
            out.put("list", rows);
        } catch (Exception e) {
            log.warn("[SELF-ADMIN] 查询留痕失败: {}", e.getMessage());
            out.put("total", 0);
            out.put("list", List.of());
        }
        return R.ok(out);
    }

    // ==================================================================== 内部

    /** 动作下拉（前端筛选用）。 */
    private static final List<Map<String, String>> ACTION_OPTIONS = new ArrayList<>();

    static {
        for (Map.Entry<String, String> e : ACTION_NAME.entrySet()) {
            ACTION_OPTIONS.add(Map.of("value", e.getKey(), "label", e.getValue()));
        }
    }

    private Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> today = jdbc.queryForList(
                    "SELECT action AS k, COUNT(*) AS c, SUM(CASE WHEN result='OK' THEN 1 ELSE 0 END) AS ok"
                            + " FROM self_service_log WHERE DATE(created_at)=CURDATE() GROUP BY action");
            Map<String, Object> todayMap = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : ACTION_NAME.entrySet()) todayMap.put(e.getKey(), 0);
            long todayAll = 0, todayOk = 0;
            for (Map<String, Object> r : today) {
                String k = String.valueOf(r.get("k"));
                int c = r.get("c") == null ? 0 : ((Number) r.get("c")).intValue();
                todayMap.put(k, c);
                todayAll += c;
                todayOk += r.get("ok") == null ? 0 : ((Number) r.get("ok")).longValue();
            }
            out.put("todayByAction", todayMap);
            out.put("todayTotal", todayAll);
            out.put("todayOk", todayOk);
            out.put("todayDeny", todayAll - todayOk);

            Map<String, Object> week = jdbc.queryForObject(
                    "SELECT COUNT(*) AS total, COUNT(DISTINCT pe_no) AS persons,"
                            + " SUM(CASE WHEN result<>'OK' THEN 1 ELSE 0 END) AS bad"
                            + " FROM self_service_log WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 6 DAY)",
                    new org.springframework.jdbc.core.RowMapper<Map<String, Object>>() {
                        @Override
                        public Map<String, Object> mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("total", rs.getLong("total"));
                            m.put("persons", rs.getLong("persons"));
                            m.put("bad", rs.getLong("bad"));
                            return m;
                        }
                    });
            out.put("week", week == null ? Map.of() : week);

            List<Map<String, Object>> recent = jdbc.queryForList(
                    "SELECT IFNULL(pe_no,'') AS peNo, action, result, IFNULL(detail,'') AS detail,"
                            + " DATE_FORMAT(created_at,'%m-%d %H:%i') AS at"
                            + " FROM self_service_log ORDER BY id DESC LIMIT 8");
            for (Map<String, Object> r : recent) {
                r.put("actionName", ACTION_NAME.getOrDefault(String.valueOf(r.get("action")), String.valueOf(r.get("action"))));
            }
            out.put("recent", recent);
        } catch (Exception e) {
            log.warn("[SELF-ADMIN] 统计失败: {}", e.getMessage());
            out.put("todayTotal", 0);
            out.put("todayOk", 0);
            out.put("todayDeny", 0);
            out.put("todayByAction", Map.of());
            out.put("week", Map.of());
            out.put("recent", List.of());
        }
        return out;
    }

    private String baseUrl(HttpServletRequest request) {
        String configured = param("self.service.base_url", "");
        if (!configured.isBlank()) return configured.replaceAll("/+$", "");
        String proto = request == null ? "http" : firstNonBlank(request.getHeader("X-Forwarded-Proto"), request.getScheme(), "http");
        String host = request == null ? "localhost:8079" : firstNonBlank(request.getHeader("X-Forwarded-Host"), request.getHeader("Host"), "localhost:8079");
        return proto + "://" + host;
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) if (v != null && !v.isBlank()) return v;
        return "";
    }

    private String param(String key, String def) {
        try {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT param_value FROM sys_param WHERE param_key=? AND IFNULL(is_deleted,0)=0"
                            + " ORDER BY id DESC LIMIT 1", key);
            if (rs.isEmpty()) return def;
            String v = rs.get(0).get("param_value") == null ? "" : String.valueOf(rs.get(0).get("param_value"));
            return v.isBlank() ? def : v.trim();
        } catch (Exception e) {
            return def;
        }
    }
}
