package com.hms.service.v2;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 消息通道适配层（P1-1）。
 *
 * <p>短信、微信模板消息、语音机器人都是「强依赖外部资质」的通道：阿里云/腾讯云要开通签名与模板审核，
 * 微信公众号要认证服务号并配置模板，语音要买外呼线路。采购与审核周期常在 1–3 周。为了不让「资质没下来」
 * 卡住整套消息能力，这里把「发出去」收敛成一个可插拔网关：模板渲染、变量校验、黑名单、频次限制、出站记录、
 * 失败重试、看板统计全部与 provider 无关，只有 {@link #send} 的最后一步随 provider 切换。</p>
 *
 * <p>内置实现：
 * <ul>
 *   <li>{@code LOCAL}：本地联调通道，立刻返回成功并给出本地流水号，<b>不真实外发</b>，用于打通链路与压测；</li>
 *   <li>{@code HTTP_GATEWAY}：通用 HTTP 网关，按约定 POST JSON 到你自己的中转/聚合平台，2xx 即成功，
 *       响应里带 {@code msgId} 则记为三方流水号 —— 这是当前唯一能真实外发的通道；</li>
 *   <li>{@code ALIYUN_SMS / TENCENT_SMS / WECHAT_MP}：协议与凭证字段已就位，但签名算法需服务商 SDK，
 *       凭证未配时如实返回「未接入」，绝不伪造成功。</li>
 * </ul>
 */
@Service
public class MessageGateway {

    private static final Logger log = LoggerFactory.getLogger(MessageGateway.class);

    /** 本地联调（不真实外发） */
    public static final String P_LOCAL = "LOCAL";
    /** 通用 HTTP 网关（真实外发） */
    public static final String P_HTTP = "HTTP_GATEWAY";
    /** 阿里云短信（需 AccessKey + 签名 + 模板审核） */
    public static final String P_ALIYUN = "ALIYUN_SMS";
    /** 腾讯云短信（需 SecretId/SecretKey + 签名 + 模板） */
    public static final String P_TENCENT = "TENCENT_SMS";
    /** 微信公众号模板消息（需认证服务号） */
    public static final String P_WECHAT = "WECHAT_MP";
    /** 未接入 */
    public static final String P_NONE = "NONE";

    public static final List<String> PROVIDERS = List.of(P_LOCAL, P_HTTP, P_ALIYUN, P_TENCENT, P_WECHAT, P_NONE);

    /** 通道编码：与 sys_message_template.channel 既有数据口径一致（1 短信 / 2 微信 / 3 语音 / 4 站内） */
    public static final String C_SMS = "SMS";
    public static final String C_WECHAT = "WECHAT";
    public static final String C_VOICE = "VOICE";
    public static final String C_SITE = "SITE";

    /** 全部通道（顺序即页面展示顺序） */
    public static final List<String> PROVIDERS_CHANNELS = List.of(C_SMS, C_WECHAT, C_VOICE, C_SITE);

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** 发送结果。ok=false 时 message 为给人看的原因，调用方据此写 fail_reason 并安排重试。 */
    public record Result(boolean ok, String thirdId, String message, String provider) {
        public static Result ok(String thirdId, String msg, String provider) { return new Result(true, thirdId, msg, provider); }
        public static Result fail(String msg, String provider) { return new Result(false, null, msg, provider); }
    }

    /** provider 下拉：ready=false 的选项会带「需开通」说明，避免运维误选成已接通。 */
    public List<Map<String, Object>> providerOptions() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(option(P_LOCAL, "本地联调（立刻成功，不真实外发，用于打通链路）", true, false));
        list.add(option(P_HTTP, "通用 HTTP 网关（按约定 POST，可真实外发）", true, true));
        list.add(option(P_ALIYUN, "阿里云短信（需 AccessKey + 签名/模板审核）", false, true));
        list.add(option(P_TENCENT, "腾讯云短信（需 SecretId/SecretKey + 签名/模板）", false, true));
        list.add(option(P_WECHAT, "微信公众号模板消息（需认证服务号 + 模板ID）", false, false));
        list.add(option(P_NONE, "未接入（发送会如实失败）", false, false));
        return list;
    }

    private Map<String, Object> option(String value, String label, boolean ready, boolean needEndpoint) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", value);
        m.put("label", label);
        m.put("ready", ready);
        m.put("needEndpoint", needEndpoint);
        return m;
    }

    /** channel 数字口径 → 通道编码 */
    public static String channelCode(Integer channel) {
        if (channel == null) return C_SITE;
        return switch (channel) {
            case 1 -> C_SMS;
            case 2 -> C_WECHAT;
            case 3 -> C_VOICE;
            default -> C_SITE;
        };
    }

    /** 通道编码 → 数字口径 */
    public static int channelNo(String code) {
        if (code == null) return 4;
        return switch (code.toUpperCase(Locale.ROOT)) {
            case C_SMS -> 1;
            case C_WECHAT -> 2;
            case C_VOICE -> 3;
            default -> 4;
        };
    }

    public static String channelName(String code) {
        if (code == null) return "站内";
        return switch (code.toUpperCase(Locale.ROOT)) {
            case C_SMS -> "短信";
            case C_WECHAT -> "微信";
            case C_VOICE -> "语音";
            default -> "站内";
        };
    }

    /**
     * 发送一条消息。
     *
     * @param cfg     通道配置行（provider / endpoint / access_key / access_secret / sign_name / template_id）
     * @param channel 通道编码 SMS/WECHAT/VOICE/SITE
     * @param receiver 收件地址（手机号 / openId / 体检号）
     * @param content 已渲染好的正文
     * @param vars    变量快照（HTTP 网关会一并带上，便于对端自行套模板）
     */
    public Result send(Map<String, Object> cfg, String channel, String receiver, String content, Map<String, String> vars) {
        String provider = str(cfg.get("provider"), P_NONE);
        if (P_NONE.equals(provider)) {
            return Result.fail("通道未配置服务商，请先在「通道与黑名单」里选择服务商", provider);
        }
        if (P_LOCAL.equals(provider)) {
            String id = "LOCAL-" + LocalDateTime.now().format(TS) + "-" + String.format("%04d", new Random().nextInt(10000));
            return Result.ok(id, "本地联调通道：已记为发送成功，未真实外发（不影响业务链路验证）", provider);
        }
        if (P_HTTP.equals(provider)) {
            String endpoint = str(cfg.get("endpoint"), "");
            if (endpoint.isEmpty()) {
                return Result.fail("HTTP 网关未配置地址（endpoint），无法发送", provider);
            }
            return sendHttp(cfg, channel, receiver, content, vars);
        }
        // 三方 SDK 通道：字段齐了但签名/协议未内置，如实报未接入
        String ak = str(cfg.get("access_key"), "");
        String sk = str(cfg.get("access_secret"), "");
        if (ak.isEmpty() || sk.isEmpty()) {
            return Result.fail(MessageGateway.channelName(channel) + "通道凭证（AK/SK）未配置，未发送", provider);
        }
        return Result.fail(provider + " 通道已填凭证，但服务商 SDK 签名尚未内置；"
                + "可改用「通用 HTTP 网关」中转真实外发（详见交付说明）", provider);
    }

    /** 通用 HTTP 网关：POST JSON，2xx 视为成功，响应 JSON 里 msgId/messageId 记为三方流水号。 */
    private Result sendHttp(Map<String, Object> cfg, String channel, String receiver, String content, Map<String, String> vars) {
        String endpoint = str(cfg.get("endpoint"), "");
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("channel", channel);
            body.put("to", receiver);
            body.put("content", content);
            body.put("signName", str(cfg.get("sign_name"), ""));
            body.put("templateId", str(cfg.get("template_id"), ""));
            body.put("variables", vars == null ? Map.of() : vars);
            String json = toJson(body);

            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            String ak = str(cfg.get("access_key"), "");
            if (!ak.isEmpty()) {
                b.header("Authorization", "Bearer " + ak);
            }
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            String text = resp.body() == null ? "" : resp.body();
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                String msgId = pickJson(text, "msgId", "messageId", "id", "bizId");
                return Result.ok(msgId == null ? ("HTTP-" + LocalDateTime.now().format(TS)) : msgId,
                        "HTTP 网关受理，状态码 " + resp.statusCode(), P_HTTP);
            }
            return Result.fail("HTTP 网关返回 " + resp.statusCode() + "：" + cut(text, 200), P_HTTP);
        } catch (Exception e) {
            String why = e.getMessage();
            if (why == null || why.isEmpty()) why = e.getClass().getSimpleName();
            log.warn("HTTP 网关发送失败: {}", why);
            return Result.fail("HTTP 网关调用失败：" + cut(why, 200), P_HTTP);
        }
    }

    /** 极简 JSON 序列化（只处理 Map/List/String/Number/Boolean，避免额外依赖）。 */
    public static String toJson(Object o) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, o);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeJson(StringBuilder sb, Object o) {
        if (o == null) { sb.append("null"); return; }
        if (o instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (o instanceof Collection<?> c) {
            sb.append('[');
            boolean first = true;
            for (Object v : c) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, v);
            }
            sb.append(']');
        } else if (o instanceof Number || o instanceof Boolean) {
            sb.append(o);
        } else {
            sb.append('"').append(String.valueOf(o).replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r")).append('"');
        }
    }

    /** 从响应体里捞第一个出现的指定键（够用的正则，不引 JSON 库）。 */
    static String pickJson(String text, String... keys) {
        for (String k : keys) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + k + "\"\\s*:\\s*\"?([^\",}\\s]+)\"?").matcher(text);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** 取字符串，null 或空串回退默认值。 */
    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o);
        return s.isEmpty() || "null".equals(s) ? def : s;
    }
}
