package com.hms.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.admin.service.cend.CReportTokenStore;
import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * C 端微信授权登录：公众号网页授权（snsapi_base）与小程序 code2Session，完成
 * 「微信身份 → 体检号」绑定，绑定后同一微信可免手机号后四位直接查看报告。
 *
 * <p>三种形态共用同一套令牌（{@link CReportTokenStore}），数据口径与
 * {@link CReportController} 完全一致；形态由参数 {@code c.end.mode} 决定：
 * MINIAPP 走 {@code /c/wx/miniapp/login}，MP_H5 走 {@code /c/wx/mp/authorize}，
 * H5 不使用微信授权（直接体检号 + 手机号后四位）。</p>
 *
 * <p>AppID / AppSecret 未配置时明确返回未配置，不伪造 openid；正式环境建议把
 * 网页授权域名配置为 {@code c.end.base_url} 对应域名。</p>
 */
@RestController
@RequestMapping("/c/wx")
@Tag(name = "C 端微信授权", description = "公众号网页授权、小程序登录、微信身份与体检号绑定")
public class CWechatController {

    private static final Logger log = LoggerFactory.getLogger(CWechatController.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 微信接口调用客户端（5 秒超时，避免微信侧抖动拖垮本接口）。 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** 授权 state / 绑定凭证有效期：10 分钟。 */
    private static final long TICKET_TTL = 10 * 60 * 1000L;

    /** ticket -> {channel, openid, redirect, expireAt} */
    private static final Map<String, Ticket> TICKETS = new ConcurrentHashMap<>();

    private record Ticket(String channel, String openid, String redirect, long expireAt) {
    }

    private final SysParamService paramService;
    private final JdbcTemplate jdbc;
    private final CReportTokenStore tokenStore;

    public CWechatController(SysParamService paramService, JdbcTemplate jdbc, CReportTokenStore tokenStore) {
        this.paramService = paramService;
        this.jdbc = jdbc;
        this.tokenStore = tokenStore;
    }

    /** 微信授权通道状态：形态、AppID 是否配置、密钥是否配置、是否可用。 */
    @GetMapping("/status")
    @Operation(summary = "C 端微信授权状态")
    public R<Map<String, Object>> status() {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String mode = nz(paramService.get(inst, SysParamService.KEY_CEND_MODE));
        String appid = nz(paramService.get(inst, SysParamService.KEY_CEND_APPID));
        String secret = nz(paramService.get(inst, SysParamService.KEY_CEND_SECRET));
        String baseUrl = nz(paramService.get(inst, SysParamService.KEY_CEND_BASE_URL));

        List<String> missing = new ArrayList<>();
        if ("MINIAPP".equals(mode) || "MP_H5".equals(mode)) {
            if (appid.isEmpty()) missing.add("c.end.appid（AppID）");
            if (secret.isEmpty()) missing.add("c.end.appsecret（AppSecret）");
        }
        if ("MP_H5".equals(mode) && baseUrl.isEmpty()) missing.add("c.end.base_url（网页授权域名所在的对外地址）");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("modeText", modeText(mode));
        out.put("appid", appid);
        out.put("appidSet", !appid.isEmpty());
        out.put("secretSet", !secret.isEmpty());
        out.put("ready", missing.isEmpty());
        out.put("missing", missing);
        out.put("wxAuthEnabled", !missing.isEmpty() ? false : (!"H5".equals(mode)));
        out.put("authorizeApi", "/c/wx/mp/authorize");
        out.put("miniLoginApi", "/c/wx/miniapp/login");
        out.put("bindApi", "/c/wx/bind");
        out.put("devEnabled", "1".equals(nz(paramService.get(inst, SysParamService.KEY_CEND_DEV))));
        out.put("note", "未配置 AppID/AppSecret 时 C 端回退为体检号 + 手机号后四位校验；配置测试号即可完整联调授权流程。");
        return R.ok(out);
    }

    /** 公众号网页授权链接：前端拿到 authUrl 后整页跳转到微信。 */
    @GetMapping("/mp/authorize")
    @Operation(summary = "生成公众号网页授权链接")
    public R<Map<String, Object>> mpAuthorize(@RequestParam(required = false) String redirect) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String appid = nz(paramService.get(inst, SysParamService.KEY_CEND_APPID));
        String secret = nz(paramService.get(inst, SysParamService.KEY_CEND_SECRET));
        String baseUrl = nz(paramService.get(inst, SysParamService.KEY_CEND_BASE_URL));
        if (appid.isEmpty() || secret.isEmpty()) {
            return R.fail("40000", "未配置公众号 AppID / AppSecret，暂不能使用微信授权登录");
        }
        String rd = redirect == null ? "" : redirect.trim();
        if (rd.isEmpty() && !baseUrl.isEmpty()) rd = baseUrl + "/c-report.html";
        if (rd.isEmpty()) return R.fail("40000", "缺少回调地址：请先配置 c.end.base_url（对外地址）");
        // 回调域名必须落在对外地址所在的站点，避免被拼成任意跳转
        if (!baseUrl.isEmpty() && !rd.toLowerCase().startsWith(baseUrl.toLowerCase())) {
            return R.fail("40000", "回调地址必须位于 c.end.base_url 之下");
        }

        String state = UUID.randomUUID().toString().replace("-", "");
        TICKETS.put(state, new Ticket("MP_H5", "", rd, System.currentTimeMillis() + TICKET_TTL));
        cleanup();

        String url = "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + enc(appid)
                + "&redirect_uri=" + enc(rd)
                + "&response_type=code&scope=snsapi_base&state=" + enc(state) + "#wechat_redirect";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authUrl", url);
        out.put("state", state);
        out.put("redirect", rd);
        out.put("scope", "snsapi_base");
        return R.ok(out);
    }

    /** 公众号授权回调：code 换 openid；已绑定直接发令牌，未绑定发绑定凭证。 */
    @GetMapping("/mp/callback")
    @Operation(summary = "公众号授权回调（code 换 openid）")
    public R<Map<String, Object>> mpCallback(@RequestParam String code,
                                             @RequestParam(required = false) String state) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String appid = nz(paramService.get(inst, SysParamService.KEY_CEND_APPID));
        String secret = nz(paramService.get(inst, SysParamService.KEY_CEND_SECRET));
        if (appid.isEmpty() || secret.isEmpty()) {
            return R.fail("40000", "未配置公众号 AppID / AppSecret，暂不能使用微信授权登录");
        }
        if (state == null || state.isEmpty()) return R.fail("40000", "缺少 state，请重新发起授权");
        Ticket t = TICKETS.get(state);
        if (t == null || t.expireAt() < System.currentTimeMillis()) {
            TICKETS.remove(state);
            return R.fail("40110", "授权已超时，请重新进入页面");
        }
        TICKETS.remove(state);

        String url = "https://api.weixin.qq.com/sns/oauth2/access_token?appid=" + enc(appid)
                + "&secret=" + enc(secret) + "&code=" + enc(code) + "&grant_type=authorization_code";
        JsonNode j;
        try {
            j = getJson(url);
        } catch (Exception e) {
            log.warn("[C-WX] 网页授权换取 openid 失败: {}", e.getMessage());
            return R.fail("50000", "微信接口访问失败，请稍后再试");
        }
        if (j.hasNonNull("errcode") && j.get("errcode").asInt() != 0) {
            log.warn("[C-WX] 网页授权失败 errcode={} errmsg={}", j.get("errcode").asInt(), j.path("errmsg").asText());
            return R.fail("40120", "微信授权失败：" + j.path("errmsg").asText("请重新进入页面"));
        }
        String openid = j.path("openid").asText("");
        if (openid.isEmpty()) return R.fail("40120", "微信未返回 openid，请重新进入页面");
        return afterOpenid("MP_H5", openid, j.path("unionid").asText(""));
    }

    /** 小程序登录：wx.login 的 code 换 openid（jscode2session）。 */
    @PostMapping("/miniapp/login")
    @Operation(summary = "小程序登录（code2Session）")
    public R<Map<String, Object>> miniLogin(@RequestBody Map<String, Object> body) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String appid = nz(paramService.get(inst, SysParamService.KEY_CEND_APPID));
        String secret = nz(paramService.get(inst, SysParamService.KEY_CEND_SECRET));
        if (appid.isEmpty() || secret.isEmpty()) {
            return R.fail("40000", "未配置小程序 AppID / AppSecret，暂不能使用微信登录");
        }
        String code = str(body.get("code"));
        if (code.isEmpty()) return R.fail("40000", "缺少登录 code");

        String url = "https://api.weixin.qq.com/sns/jscode2session?appid=" + enc(appid)
                + "&secret=" + enc(secret) + "&js_code=" + enc(code) + "&grant_type=authorization_code";
        JsonNode j;
        try {
            j = getJson(url);
        } catch (Exception e) {
            log.warn("[C-WX] 小程序 code2Session 失败: {}", e.getMessage());
            return R.fail("50000", "微信接口访问失败，请稍后再试");
        }
        if (j.hasNonNull("errcode") && j.get("errcode").asInt() != 0) {
            log.warn("[C-WX] code2Session 失败 errcode={} errmsg={}", j.get("errcode").asInt(), j.path("errmsg").asText());
            return R.fail("40120", "微信登录失败：" + j.path("errmsg").asText("请重试"));
        }
        String openid = j.path("openid").asText("");
        if (openid.isEmpty()) return R.fail("40120", "微信未返回 openid，请重试");
        return afterOpenid("MINIAPP", openid, j.path("unionid").asText(""));
    }

    /** 微信身份绑定体检号：体检号 + 手机号后四位通过后建立长期绑定并直接发令牌。 */
    @PostMapping("/bind")
    @Operation(summary = "微信身份绑定体检号")
    public R<Map<String, Object>> bind(@RequestBody Map<String, Object> body) {
        String ticket = str(body.get("ticket"));
        String no = str(body.get("no"));
        String phone4 = str(body.get("phone4"));
        if (ticket.isEmpty()) return R.fail("40000", "缺少微信凭证，请重新进入页面");
        if (no.isEmpty()) return R.fail("40000", "请输入体检号");
        if (!phone4.matches("\\d{4}")) return R.fail("40000", "请输入手机号后 4 位数字");

        Ticket t = TICKETS.get(ticket);
        if (t == null || t.expireAt() < System.currentTimeMillis()) {
            TICKETS.remove(ticket);
            return R.fail("40110", "绑定超时，请重新进入页面");
        }
        if (t.openid().isEmpty()) return R.fail("40000", "微信凭证无效，请重新进入页面");

        Map<String, Object> person = personByNoAndPhone4(no, phone4);
        if (person == null) return R.fail("40100", "体检号或手机号后四位不正确");

        Long personId = person.get("person_id") == null ? null : ((Number) person.get("person_id")).longValue();
        try {
            jdbc.update("INSERT INTO pe_c_identity (id, channel, openid, unionid, person_id, pe_no, phone4, bind_count, create_time, last_login_time) "
                            + "VALUES (?,?,?,?,?,?,?,1,NOW(),NOW()) "
                            + "ON DUPLICATE KEY UPDATE person_id=VALUES(person_id), pe_no=VALUES(pe_no), phone4=VALUES(phone4), "
                            + "bind_count=bind_count+1, last_login_time=NOW()",
                    nextId(), t.channel(), t.openid(), "", personId, no, phone4);
        } catch (Exception e) {
            log.warn("[C-WX] 绑定写入失败 {}: {}", no, e.getMessage());
            return R.fail("50000", "绑定失败，请稍后再试");
        }
        TICKETS.remove(ticket);
        log.info("[C-WX] {} 绑定体检号 {} 成功", t.channel(), no);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", tokenStore.issue(no));
        out.put("expireIn", CReportTokenStore.TTL_MS / 1000);
        out.put("no", no);
        out.put("nameMasked", maskName(str(person.get("name"))));
        out.put("bound", true);
        out.put("channel", t.channel());
        return R.ok(out);
    }

    /**
     * 联调通道：用模拟 openid 走完整的「openid → 绑定 → 免验登录」链路，不依赖真微信。
     * 仅在参数 {@code c.end.dev=1} 时可用（默认 0），生产环境必须关闭。
     */
    @PostMapping("/dev/login")
    @Operation(summary = "联调通道：模拟 openid 登录（c.end.dev=1 时可用）")
    public R<Map<String, Object>> devLogin(@RequestBody Map<String, Object> body) {
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        String dev = nz(paramService.get(inst, SysParamService.KEY_CEND_DEV));
        if (!"1".equals(dev)) {
            return R.fail("40300", "联调通道已关闭（参数 c.end.dev 需为 1）；生产环境请保持关闭");
        }
        String openid = str(body.get("openid"));
        if (openid.isEmpty()) openid = "sim_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        log.info("[C-WX] 联调通道登录 openid={}", openid);
        return afterOpenid("MP_H5", openid, "");
    }

    /** 解绑：用户换号或担心串号时使用。 */    @PostMapping("/unbind")
    @Operation(summary = "解除微信身份绑定")
    public R<Map<String, Object>> unbind(@RequestBody Map<String, Object> body) {
        String ticket = str(body.get("ticket"));
        String openid = str(body.get("openid"));
        Ticket t = TICKETS.get(ticket);
        if (t != null && !t.openid().isEmpty()) openid = t.openid();
        if (openid.isEmpty()) return R.fail("40000", "缺少微信凭证");
        int n = jdbc.update("DELETE FROM pe_c_identity WHERE openid=?", openid);
        return R.ok(Map.of("removed", n));
    }

    // ---------------------------------------------------------------- 内部

    /** openid 落地：已绑定直接发令牌，未绑定发 10 分钟绑定凭证。 */
    private R<Map<String, Object>> afterOpenid(String channel, String openid, String unionid) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", channel);
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT pe_no, phone4 FROM pe_c_identity WHERE channel=? AND openid=? LIMIT 1",
                    channel, openid);
        } catch (Exception e) {
            log.warn("[C-WX] 绑定表读取失败: {}", e.getMessage());
            rows = List.of();
        }
        if (!rows.isEmpty()) {
            String no = str(rows.get(0).get("pe_no"));
            Map<String, Object> p = personByNo(no);
            if (p != null) {
                try {
                    jdbc.update("UPDATE pe_c_identity SET last_login_time=NOW() WHERE channel=? AND openid=?", channel, openid);
                } catch (Exception ignore) {
                    // 记录登录时间失败不影响登录
                }
                out.put("bound", true);
                out.put("token", tokenStore.issue(no));
                out.put("expireIn", CReportTokenStore.TTL_MS / 1000);
                out.put("no", no);
                out.put("nameMasked", maskName(str(p.get("name"))));
                return R.ok(out);
            }
            // 绑定的人已被删除：清掉脏绑定，回到绑定流程
            try {
                jdbc.update("DELETE FROM pe_c_identity WHERE channel=? AND openid=?", channel, openid);
            } catch (Exception ignore) {
                // 清理失败不影响后续绑定
            }
        }
        String ticket = UUID.randomUUID().toString().replace("-", "");
        TICKETS.put(ticket, new Ticket(channel, openid, "", System.currentTimeMillis() + TICKET_TTL));
        cleanup();
        out.put("bound", false);
        out.put("ticket", ticket);
        out.put("needBind", true);
        out.put("unionid", unionid == null ? "" : unionid);
        return R.ok(out);
    }

    /** 体检号 + 手机号后四位校验；通过返回人员行。 */
    private Map<String, Object> personByNoAndPhone4(String no, String phone4) {
        Map<String, Object> p = personByNo(no);
        if (p == null) return null;
        String phone = str(p.get("phone")).replaceAll("\\D", "");
        boolean ok = phone.length() >= 4 && phone.substring(phone.length() - 4).equals(phone4);
        return ok ? p : null;
    }

    private Map<String, Object> personByNo(String no) {
        try {
            List<Map<String, Object>> ps = jdbc.queryForList("SELECT person_id, pe_no, name, phone FROM pe_person "
                    + "WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
            return ps.isEmpty() ? null : ps.get(0);
        } catch (Exception e) {
            log.warn("[C-WX] 人员读取失败 {}: {}", no, e.getMessage());
            return null;
        }
    }

    private static JsonNode getJson(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return JSON.readTree(resp.body());
    }

    /** 分布式 ID 兜底：时间戳 + 随机，保证唯一即可（与库内其它表 id 策略一致：19 位数字）。 */
    private static long nextId() {
        long ts = System.currentTimeMillis();
        long rnd = (long) (Math.random() * 100000);
        return ts * 100000L + rnd;
    }

    private static String modeText(String mode) {
        switch (mode) {
            case "MINIAPP" -> {
                return "微信小程序";
            }
            case "MP_H5" -> {
                return "公众号 H5";
            }
            default -> {
                return "独立 H5";
            }
        }
    }

    private void cleanup() {
        if (TICKETS.size() < 2000) return;
        long now = System.currentTimeMillis();
        TICKETS.entrySet().removeIf(e -> e.getValue().expireAt() < now);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private static String maskName(String name) {
        if (name == null || name.isEmpty()) return "";
        if (name.length() == 1) return name + "*";
        StringBuilder sb = new StringBuilder().append(name.charAt(0));
        for (int i = 1; i < name.length(); i++) sb.append('*');
        return sb.toString();
    }

    private static String nz(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
