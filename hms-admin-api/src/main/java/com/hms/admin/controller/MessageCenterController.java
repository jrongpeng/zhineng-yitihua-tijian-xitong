package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.MessageGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 消息中心（P1-1）：通道配置、模板管理、出站发送、发送记录、失败重试、黑名单与频次限制。
 *
 * <p>表沿用既有 {@code sys_message_template} / {@code sys_message_log}（补列不重建），
 * 新增 {@code sys_message_channel} / {@code sys_message_blacklist}。老的 {@code /admin/message/*}
 * 三个重试接口保留不动，新页面只走本控制器。</p>
 *
 * <p><b>通道口径</b>：{@code channel} 数字沿用既有模板数据语义 —— 1 短信 / 2 微信 / 3 语音 / 4 站内；
 * <b>发送状态</b>：0 待发 / 1 成功 / 2 失败(待重试) / 3 放弃(超次数) / 4 已拦截(黑名单或频次)。
 * 拦截与失败都落库留痕，绝不静默丢弃。</p>
 *
 * <p><b>不伪造成功</b>：服务商未接入时如实返回失败并写 fail_reason；{@code LOCAL} 通道明确标注
 * 「本地联调，未真实外发」，{@code HTTP_GATEWAY} 才真实外发。</p>
 */
@RestController
@RequestMapping("/admin/v2/message")
@EnableScheduling
@Tag(name = "消息中心", description = "通道配置、模板变量校验、发送与出站记录、失败重试、黑名单与频次限制")
public class MessageCenterController {

    private static final Logger log = LoggerFactory.getLogger(MessageCenterController.class);

    public static final int ST_PENDING = 0;
    public static final int ST_SUCCESS = 1;
    public static final int ST_FAIL = 2;
    public static final int ST_ABANDON = 3;
    public static final int ST_BLOCKED = 4;

    /** 同一收件人 + 同一模板的重发窗口（分钟），窗口内已成功过则拦截 */
    private static final int FREQ_WINDOW_MIN = 60;
    /** 自动重试最大次数 */
    private static final int MAX_RETRY = 3;

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter D8 = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate jdbc;
    private final MessageGateway gateway;

    public MessageCenterController(JdbcTemplate jdbc, MessageGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    // ============================ 自举 ============================

    @PostConstruct
    public void bootstrap() {
        try {
            ClassPathResource res = new ClassPathResource("message-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int ok = 0, total = 0;
            for (String st : text.split(";")) {
                String s = st.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (s.isEmpty()) continue;
                total++;
                try { jdbc.execute(s); ok++; } catch (Exception e) { log.warn("[MSG-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[MSG-DDL] 消息通道表就绪，执行 {}/{} 条语句", ok, total);
        } catch (Exception e) {
            log.warn("[MSG-DDL] 自举失败（可手动执行 sql/message-channel.sql）: {}", e.getMessage());
        }
        ensureColumn("sys_message_template", "variables", "variables VARCHAR(255) NULL COMMENT '必填变量，逗号分隔'");
        ensureColumn("sys_message_template", "sign_name", "sign_name VARCHAR(64) NULL COMMENT '短信签名 / 公众号名称'");
        ensureColumn("sys_message_template", "provider_template_id", "provider_template_id VARCHAR(64) NULL COMMENT '三方模板ID'");
        ensureColumn("sys_message_template", "remark", "remark VARCHAR(255) NULL COMMENT '备注'");
        ensureColumn("sys_message_template", "updated_at", "updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'");
        ensureColumn("sys_message_log", "provider", "provider VARCHAR(32) NULL COMMENT '实际使用的服务商'");
        ensureColumn("sys_message_log", "variables", "variables JSON NULL COMMENT '发送变量快照'");
        ensureColumn("sys_message_log", "send_by", "send_by VARCHAR(64) NULL COMMENT '发送人'");
        ensureColumn("sys_message_log", "bill_count", "bill_count INT NULL DEFAULT 1 COMMENT '计费条数'");
        ensureColumn("sys_message_log", "updated_at", "updated_at DATETIME NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'");
        relaxLegacy();
        seedChannels();
    }

    /** 两张既有表早期是无自增主键，本控制器需要自增；MODIFY 幂等，空表/有数据都安全。 */
    private void relaxLegacy() {
        try {
            jdbc.execute("ALTER TABLE sys_message_log MODIFY id BIGINT NOT NULL AUTO_INCREMENT");
            jdbc.execute("ALTER TABLE sys_message_log MODIFY institution_id BIGINT NULL DEFAULT 0");
        } catch (Exception e) {
            log.warn("[MSG-DDL] sys_message_log 主键/必填调整跳过: {}", e.getMessage());
        }
        try {
            jdbc.execute("ALTER TABLE sys_message_template MODIFY id BIGINT NOT NULL AUTO_INCREMENT");
            jdbc.execute("ALTER TABLE sys_message_template MODIFY institution_id BIGINT NULL DEFAULT 0");
        } catch (Exception e) {
            log.warn("[MSG-DDL] sys_message_template 主键/必填调整跳过: {}", e.getMessage());
        }
    }

    private void ensureColumn(String table, String col, String ddl) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, col);
            if (n != null && n > 0) return;
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + ddl);
            log.info("[MSG-DDL] {}.{} 已补列", table, col);
        } catch (Exception e) {
            log.warn("[MSG-DDL] {}.{} 补列跳过: {}", table, col, e.getMessage());
        }
    }

    /** 四条通道默认建成「未接入」，由运维在页面上选服务商；不预置凭证、不预设成已可用。 */
    private void seedChannels() {
        try {
            for (String code : MessageGateway.PROVIDERS_CHANNELS) {
                Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_channel WHERE channel_code = ?",
                        Integer.class, code);
                if (n != null && n > 0) continue;
                jdbc.update("INSERT INTO sys_message_channel(institution_id, channel_code, channel_name, provider, provider_name,"
                                + " daily_limit, ready, status, remark) VALUES(0,?,?,?,?,?,?,?,?)",
                        code, MessageGateway.channelName(code), MessageGateway.P_NONE, "未接入", 0, 0, 1,
                        "默认未接入服务商，配置 provider 后才能发送");
            }
        } catch (Exception e) {
            log.warn("[MSG-DDL] 通道初始化跳过: {}", e.getMessage());
        }
    }

    // ============================ 看板 ============================

    @GetMapping("/summary")
    @Operation(summary = "消息中心看板")
    public R<Map<String, Object>> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        LocalDateTime start = LocalDate.now().atStartOfDay();
        m.put("todayTotal", cnt("SELECT COUNT(*) FROM sys_message_log WHERE created_at >= ?", start));
        m.put("todaySuccess", cnt("SELECT COUNT(*) FROM sys_message_log WHERE created_at >= ? AND send_status = 1", start));
        m.put("todayFail", cnt("SELECT COUNT(*) FROM sys_message_log WHERE created_at >= ? AND send_status = 2", start));
        m.put("pendingRetry", cnt("SELECT COUNT(*) FROM sys_message_log WHERE send_status = 2 AND retry_count < " + MAX_RETRY));
        m.put("blocked", cnt("SELECT COUNT(*) FROM sys_message_log WHERE created_at >= ? AND send_status = 4", start));
        m.put("blacklist", cnt("SELECT COUNT(*) FROM sys_message_blacklist WHERE status = 1 AND (expire_at IS NULL OR expire_at > NOW())"));
        m.put("templates", cnt("SELECT COUNT(*) FROM sys_message_template WHERE status = 1"));
        m.put("channelsReady", cnt("SELECT COUNT(*) FROM sys_message_channel WHERE ready = 1 AND status = 1"));
        List<Map<String, Object>> byChannel = jdbc.queryForList(
                "SELECT channel, COUNT(*) c, SUM(send_status = 1) ok, SUM(send_status IN (2,3)) bad"
                        + " FROM sys_message_log WHERE created_at >= ? GROUP BY channel ORDER BY channel", raw(start));
        m.put("byChannel", byChannel.stream().map(this::mapTimes).toList());
        return R.ok(m);
    }

    private int cnt(String sql, Object... args) {
        Integer v = jdbc.queryForObject(sql, Integer.class, raw(args));
        return v == null ? 0 : v;
    }

    // ============================ 发送 ============================

    /**
     * 发送一条消息：模板 → 变量校验 → 通道 → 黑名单 → 频次/日上限 → 网关 → 落库。
     *
     * <p>参数 keys：templateCode、channel(1/2/3/4)、receiver、receiverType、receiverId、bizType、bizId、
     * variables(对象)、sendBy、force(跳过频次)。</p>
     */
    @PostMapping("/send")
    @Operation(summary = "发送消息")
    public R<Map<String, Object>> send(@RequestBody Map<String, Object> req) {
        String templateCode = str(req.get("templateCode"));
        int channel = intOf(req.get("channel"), 1);
        String receiver = str(req.get("receiver"));
        if (templateCode.isEmpty()) return R.fail("40000", "请选择消息模板");
        if (receiver.isEmpty()) return R.fail("40000", "请填写接收人（手机号 / openId / 体检号）");
        boolean force = bool(req.get("force"));

        Map<String, Object> tpl = one("SELECT * FROM sys_message_template WHERE template_code = ? AND channel = ? AND status = 1",
                templateCode, channel);
        if (tpl == null) return R.fail("40400", "模板不存在或已停用：" + templateCode + " / 通道 " + MessageGateway.channelName(MessageGateway.channelCode(channel)));

        @SuppressWarnings("unchecked")
        Map<String, String> vars = new LinkedHashMap<>();
        Object rawVars = req.get("variables");
        if (rawVars instanceof Map<?, ?> mp) {
            mp.forEach((k, v) -> vars.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
        }
        String content = str(tpl.get("content"));
        List<String> missing = missingVars(content, vars);
        if (!missing.isEmpty()) {
            return R.fail("40000", "模板变量缺失：" + String.join("、", missing) + "（支持占位 {name} 形式）");
        }
        String rendered = render(content, vars);

        String code = MessageGateway.channelCode(channel);
        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code = ?", code);
        if (cfg == null) return R.fail("40400", "通道未初始化：" + code + "，请先到「通道与黑名单」保存配置");
        int cfgStatus = intOf(cfg.get("status"), 1);
        int ready = intOf(cfg.get("ready"), 0);
        String sign = str(tpl.get("sign_name"));
        if (sign.isEmpty()) sign = str(cfg.get("sign_name"));

        String sendBy = str(req.get("sendBy"));

        // 黑名单
        Integer black = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_blacklist WHERE receiver = ? AND status = 1"
                + " AND (channel_code IS NULL OR channel_code = '' OR channel_code = ?)"
                + " AND (expire_at IS NULL OR expire_at > NOW())", Integer.class, receiver, code);
        if (black != null && black > 0) {
            long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy,
                    ST_BLOCKED, "收件人在黑名单内（" + receiver + "），已拦截未发送", null, 0, null);
            return R.ok(resultOf(false, "收件人在黑名单内，已拦截", id, ST_BLOCKED));
        }

        // 频次限制
        if (!force) {
            Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_log WHERE receiver_addr = ? AND template_code = ?"
                    + " AND send_status = 1 AND created_at > ?", Integer.class, receiver, templateCode,
                    Timestamp.valueOf(LocalDateTime.now().minusMinutes(FREQ_WINDOW_MIN)));
            if (dup != null && dup > 0) {
                long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy, ST_BLOCKED,
                        "同一收件人 " + FREQ_WINDOW_MIN + " 分钟内已收到过该模板消息，触发频次限制（可勾选强制发送）", null, 0, null);
                return R.ok(resultOf(false, "频次限制拦截：" + FREQ_WINDOW_MIN + " 分钟内已发送过，已拦截", id, ST_BLOCKED));
            }
        }

        // 通道日上限
        int dailyLimit = intOf(cfg.get("daily_limit"), 0);
        if (dailyLimit > 0) {
            Integer today = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_log WHERE channel = ? AND created_at >= ?",
                    Integer.class, channel, Timestamp.valueOf(LocalDate.now().atStartOfDay()));
            if (today != null && today >= dailyLimit) {
                long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy, ST_BLOCKED,
                        "通道日发送上限已达（" + dailyLimit + " 条），已拦截", null, 0, null);
                return R.ok(resultOf(false, "通道日上限 " + dailyLimit + " 条已用尽，已拦截", id, ST_BLOCKED));
            }
        }

        if (cfgStatus == 0) {
            long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy, ST_FAIL,
                    "通道已停用，未发送", null, 0, LocalDateTime.now().plusMinutes(2));
            return R.ok(resultOf(false, "通道已停用，未发送", id, ST_FAIL));
        }

        int bill = billCount(code, rendered);
        MessageGateway.Result r = gateway.send(cfg, code, receiver, rendered, vars);
        if (r.ok()) {
            long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy, ST_SUCCESS,
                    r.message(), r.thirdId(), bill, null);
            return R.ok(resultOf(true, r.message(), id, ST_SUCCESS));
        }
        long id = insertLog(req, tpl, channel, code, receiver, rendered, vars, sendBy, ST_FAIL,
                r.message(), null, bill, LocalDateTime.now().plusMinutes(2));
        Map<String, Object> out = resultOf(false, r.message(), id, ST_FAIL);
        out.put("retryable", true);
        return R.ok(out);
    }

    private Map<String, Object> resultOf(boolean ok, String message, long id, int status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("message", message);
        m.put("logId", id);
        m.put("sendStatus", status);
        return m;
    }

    /** 短信按 70 字一条计费，其余通道按 1 条计。 */
    private int billCount(String channelCode, String content) {
        if (!MessageGateway.C_SMS.equals(channelCode) || content == null) return 1;
        return Math.max(1, (int) Math.ceil(content.length() / 70.0));
    }

    private long insertLog(Map<String, Object> req, Map<String, Object> tpl, int channel, String code, String receiver,
                           String rendered, Map<String, String> vars, String sendBy, int status, String failReason,
                           String thirdId, int bill, LocalDateTime nextRetry) {
        KeyHolder kh = new GeneratedKeyHolder();
        String sql = "INSERT INTO sys_message_log(institution_id, template_code, channel, provider, receiver_type, receiver_id,"
                + " receiver_addr, biz_type, biz_id, content_snapshot, variables, send_by, bill_count, send_status,"
                + " retry_count, next_retry_time, fail_reason, third_msg_id, sent_at, manual_retry_count, created_at)"
                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        String provider = "";
        try {
            Map<String, Object> ch = one("SELECT provider FROM sys_message_channel WHERE channel_code = ?", code);
            if (ch != null) provider = str(ch.get("provider"));
        } catch (Exception e) {
            log.debug("通道 provider 读取失败: {}", e.getMessage());
        }
        final String providerVal = provider;
        final LocalDateTime retryAt = nextRetry;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            int[] i = {1};
            ps.setLong(i[0]++, 0L);
            ps.setString(i[0]++, str(tpl.get("template_code")));
            ps.setInt(i[0]++, channel);
            ps.setString(i[0]++, providerVal);
            ps.setInt(i[0]++, intOf(req.get("receiverType"), 1));
            Object rid = req.get("receiverId");
            if (rid == null) ps.setNull(i[0]++, java.sql.Types.BIGINT); else ps.setLong(i[0]++, Long.parseLong(String.valueOf(rid)));
            ps.setString(i[0]++, receiver);
            ps.setString(i[0]++, str(req.get("bizType")));
            ps.setString(i[0]++, str(req.get("bizId")));
            ps.setString(i[0]++, rendered);
            ps.setString(i[0]++, MessageGateway.toJson(vars));
            ps.setString(i[0]++, sendBy);
            ps.setInt(i[0]++, bill);
            ps.setInt(i[0]++, status);
            ps.setInt(i[0]++, 0);
            if (retryAt == null) ps.setNull(i[0]++, java.sql.Types.TIMESTAMP);
            else ps.setTimestamp(i[0]++, Timestamp.valueOf(retryAt));
            ps.setString(i[0]++, failReason == null ? null : cut(failReason, 500));
            ps.setString(i[0]++, thirdId);
            if (status == ST_SUCCESS) ps.setTimestamp(i[0]++, Timestamp.valueOf(LocalDateTime.now()));
            else ps.setNull(i[0]++, java.sql.Types.TIMESTAMP);
            ps.setInt(i[0]++, 0);
            ps.setTimestamp(i[0]++, Timestamp.valueOf(LocalDateTime.now()));
            return ps;
        }, kh);
        Number key = kh.getKey();
        return key == null ? 0L : key.longValue();
    }

    // ============================ 发送记录 ============================

    @GetMapping("/log/list")
    @Operation(summary = "发送记录分页")
    public R<Map<String, Object>> logList(@RequestParam(required = false) Integer pageNum,
                                          @RequestParam(required = false) Integer pageSize,
                                          @RequestParam(required = false) Integer channel,
                                          @RequestParam(required = false) Integer status,
                                          @RequestParam(required = false) Integer sendStatus,
                                          @RequestParam(required = false) String receiver,
                                          @RequestParam(required = false) String receiverAddr,
                                          @RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) String templateCode,
                                          @RequestParam(required = false) String start,
                                          @RequestParam(required = false) String end) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        Integer st = sendStatus != null ? sendStatus : status;
        String rcv = (receiverAddr == null || receiverAddr.isEmpty()) ? receiver : receiverAddr;
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (channel != null) { w.append(" AND channel = ?"); args.add(channel); }
        if (st != null) { w.append(" AND send_status = ?"); args.add(st); }
        if (rcv != null && !rcv.isEmpty()) { w.append(" AND receiver_addr LIKE ?"); args.add("%" + rcv + "%"); }
        if (templateCode != null && !templateCode.isEmpty()) { w.append(" AND template_code = ?"); args.add(templateCode); }
        if (keyword != null && !keyword.isEmpty()) {
            w.append(" AND (receiver_addr LIKE ? OR content_snapshot LIKE ? OR biz_id LIKE ? OR CAST(id AS CHAR) = ?)");
            String k = "%" + keyword + "%";
            args.add(k); args.add(k); args.add(k); args.add(keyword);
        }
        if (start != null && !start.isEmpty()) { w.append(" AND created_at >= ?"); args.add(Timestamp.valueOf(start + " 00:00:00")); }
        if (end != null && !end.isEmpty()) { w.append(" AND created_at <= ?"); args.add(Timestamp.valueOf(end + " 23:59:59")); }

        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_log" + w, Integer.class, args.toArray());
        List<Object> qa = new ArrayList<>(args);
        qa.add(ps);
        qa.add((pn - 1) * ps);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM sys_message_log" + w
                + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?", qa.toArray());
        List<Map<String, Object>> list = rows.stream().map(r -> {
            Map<String, Object> m = mapTimes(r);
            m.put("channelName", MessageGateway.channelName(MessageGateway.channelCode(intOf(r.get("channel"), 4))));
            m.put("statusText", statusText(intOf(r.get("send_status"), 0)));
            m.put("canRetry", intOf(r.get("send_status"), 0) != 1 && intOf(r.get("retry_count"), 0) < MAX_RETRY);
            return m;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pn);
        out.put("pageSize", ps);
        return R.ok(out);
    }

    @GetMapping("/log/{id}")
    @Operation(summary = "发送记录详情（含变量快照与失败原因）")
    public R<Map<String, Object>> logDetail(@PathVariable Long id) {
        Map<String, Object> r = one("SELECT * FROM sys_message_log WHERE id = ?", id);
        if (r == null) return R.fail("40400", "记录不存在");
        Map<String, Object> m = mapTimes(r);
        m.put("channelName", MessageGateway.channelName(MessageGateway.channelCode(intOf(r.get("channel"), 4))));
        m.put("statusText", statusText(intOf(r.get("send_status"), 0)));
        m.put("timeline", timeline(m));
        return R.ok(m);
    }

    private List<Map<String, Object>> timeline(Map<String, Object> r) {
        List<Map<String, Object>> tl = new ArrayList<>();
        tl.add(node(str(r.get("created_at")), "创建发送任务", "操作人：" + (str(r.get("send_by")).isEmpty() ? "系统" : str(r.get("send_by")))));
        int status = intOf(r.get("send_status"), 0);
        int retry = intOf(r.get("retry_count"), 0);
        String third = str(r.get("third_msg_id"));
        if (status == ST_SUCCESS) {
            tl.add(node(str(r.get("sent_at")), "发送成功", "三方流水号：" + (third.isEmpty() ? "—" : third)));
        } else if (status == ST_FAIL) {
            tl.add(node(str(r.get("created_at")), "发送失败", str(r.get("fail_reason"))));
            if (retry > 0) tl.add(node(str(r.get("updated_at")), "自动重试 " + retry + " 次", str(r.get("fail_reason"))));
            tl.add(node(str(r.get("next_retry_time")), "下次重试时间", "最多重试 " + MAX_RETRY + " 次"));
        } else if (status == ST_BLOCKED) {
            tl.add(node(str(r.get("created_at")), "已拦截", str(r.get("fail_reason"))));
        } else if (status == ST_ABANDON) {
            tl.add(node(str(r.get("updated_at")), "已放弃重试", str(r.get("fail_reason"))));
        } else {
            tl.add(node(str(r.get("created_at")), "待发送", "等待投递"));
        }
        int manual = intOf(r.get("manual_retry_count"), 0);
        if (manual > 0) tl.add(node(str(r.get("updated_at")), "手动重发 " + manual + " 次", "操作人ID：" + str(r.get("last_retry_by"))));
        return tl;
    }

    private Map<String, Object> node(String time, String title, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", time == null || time.isEmpty() || "null".equals(time) ? "—" : time);
        m.put("title", title);
        m.put("desc", desc);
        return m;
    }

    @PostMapping("/log/retry/{id}")
    @Operation(summary = "手动重发一条")
    public R<Map<String, Object>> retryOne(@PathVariable Long id, @RequestParam(required = false) String sendBy) {
        Map<String, Object> r = one("SELECT * FROM sys_message_log WHERE id = ?", id);
        if (r == null) return R.fail("40400", "记录不存在");
        if (intOf(r.get("send_status"), 0) == ST_SUCCESS) return R.fail("20000", "该消息已发送成功，无需重发");
        Map<String, Object> out = doRetry(r, sendBy, true);
        return R.ok(out);
    }

    @PostMapping("/log/retry/batch")
    @Operation(summary = "批量重发（上限 100 条）")
    public R<Map<String, Object>> retryBatch(@RequestBody Map<String, Object> req) {
        Object idsObj = req.get("ids");
        if (!(idsObj instanceof List<?> ids) || ids.isEmpty()) return R.fail("40000", "请选择要重发的记录");
        if (ids.size() > 100) return R.fail("40000", "单次最多重发 100 条");
        String sendBy = str(req.get("sendBy"));
        int ok = 0, fail = 0;
        for (Object o : ids) {
            try {
                Map<String, Object> r = one("SELECT * FROM sys_message_log WHERE id = ?", Long.parseLong(String.valueOf(o)));
                if (r == null || intOf(r.get("send_status"), 0) == ST_SUCCESS) continue;
                Map<String, Object> one = doRetry(r, sendBy, true);
                if (Boolean.TRUE.equals(one.get("ok"))) ok++; else fail++;
            } catch (Exception e) {
                fail++;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("fail", fail);
        return R.ok(m);
    }

    /** 用原记录的模板 + 变量 + 收件人重发；成功置 1，失败 retry_count+1 并顺延下次重试。 */
    private Map<String, Object> doRetry(Map<String, Object> r, String sendBy, boolean manual) {
        String operator = sendBy == null ? "" : sendBy;
        String code = MessageGateway.channelCode(intOf(r.get("channel"), 4));
        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code = ?", code);
        if (cfg == null) return resultOf(false, "通道未初始化：" + code, longOf(r.get("id")), intOf(r.get("send_status"), 0));
        String content = str(r.get("content_snapshot"));
        String receiver = str(r.get("receiver_addr"));
        @SuppressWarnings("unchecked")
        Map<String, String> vars = new LinkedHashMap<>();
        MessageGateway.Result res = gateway.send(cfg, code, receiver, content, vars);
        Map<String, Object> out = resultOf(res.ok(), res.message(), longOf(r.get("id")), res.ok() ? ST_SUCCESS : ST_FAIL);
        if (res.ok()) {
            jdbc.update("UPDATE sys_message_log SET send_status = 1, sent_at = NOW(), third_msg_id = ?, provider = ?,"
                    + " fail_reason = NULL, next_retry_time = NULL, send_by = IFNULL(?, send_by),"
                    + " manual_retry_count = manual_retry_count + ? WHERE id = ?",
                    res.thirdId(), str(cfg.get("provider")), operator.isEmpty() ? null : operator, manual ? 1 : 0, longOf(r.get("id")));
        } else {
            int retry = intOf(r.get("retry_count"), 0) + 1;
            int status = retry >= MAX_RETRY ? ST_ABANDON : ST_FAIL;
            LocalDateTime next = retry >= MAX_RETRY ? null : LocalDateTime.now().plusMinutes(2L << (retry - 1));
            jdbc.update("UPDATE sys_message_log SET send_status = ?, retry_count = ?, next_retry_time = ?, fail_reason = ?,"
                    + " manual_retry_count = manual_retry_count + ? WHERE id = ?",
                    status, retry, next == null ? null : Timestamp.valueOf(next), cut(res.message(), 500),
                    manual ? 1 : 0, longOf(r.get("id")));
            out.put("sendStatus", status);
        }
        return out;
    }

    /**
     * 自动重试：每 2 分钟扫一次「失败且未超次数、到点」的记录，最多 30 条一批。
     * 首次延迟 90 秒，避免与应用启动抢资源。
     */
    @Scheduled(initialDelay = 90_000, fixedDelay = 120_000)
    public void autoRetry() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM sys_message_log WHERE send_status = 2 AND retry_count < " + MAX_RETRY
                            + " AND (next_retry_time IS NULL OR next_retry_time <= NOW()) ORDER BY id LIMIT 30");
            if (rows.isEmpty()) return;
            int ok = 0;
            for (Map<String, Object> r : rows) {
                try {
                    Map<String, Object> res = doRetry(r, "", false);
                    if (Boolean.TRUE.equals(res.get("ok"))) ok++;
                } catch (Exception e) {
                    log.warn("[MSG-RETRY] 记录 {} 重试失败: {}", r.get("id"), e.getMessage());
                }
            }
            log.info("[MSG-RETRY] 本轮重试 {} 条，成功 {} 条", rows.size(), ok);
        } catch (Exception e) {
            log.warn("[MSG-RETRY] 扫描失败: {}", e.getMessage());
        }
    }

    // ============================ 模板 ============================

    @GetMapping("/template/list")
    @Operation(summary = "模板列表")
    public R<List<Map<String, Object>>> templateList(@RequestParam(required = false) Integer channel,
                                                     @RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) Integer status) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (channel != null) { w.append(" AND channel = ?"); args.add(channel); }
        if (status != null) { w.append(" AND status = ?"); args.add(status); }
        if (keyword != null && !keyword.isEmpty()) {
            w.append(" AND (template_code LIKE ? OR title LIKE ? OR content LIKE ?)");
            String k = "%" + keyword + "%";
            args.add(k); args.add(k); args.add(k);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM sys_message_template" + w + " ORDER BY channel, template_code", args.toArray());
        return R.ok(rows.stream().map(r -> {
            Map<String, Object> m = mapTimes(r);
            m.put("channelName", MessageGateway.channelName(MessageGateway.channelCode(intOf(r.get("channel"), 4))));
            m.put("varList", varsOf(str(r.get("content"))));
            return m;
        }).toList());
    }

    @PostMapping("/template/save")
    @Operation(summary = "新增/修改模板")
    public R<Long> saveTemplate(@RequestBody Map<String, Object> req) {
        String code = str(req.get("templateCode")).trim().toUpperCase(Locale.ROOT);
        int channel = intOf(req.get("channel"), 1);
        String content = str(req.get("content"));
        if (code.isEmpty()) return R.fail("40000", "请填写模板编码");
        if (!code.matches("[A-Z0-9_]{2,64}")) return R.fail("40000", "模板编码只能是大写字母、数字、下划线（2-64 位）");
        if (content.isEmpty()) return R.fail("40000", "请填写模板内容");
        List<String> vars = varsOf(content);
        String variables = vars.isEmpty() ? "" : String.join(",", vars);
        Object idObj = req.get("id");
        Long id = idObj == null || String.valueOf(idObj).isEmpty() ? null : Long.parseLong(String.valueOf(idObj));
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_template WHERE template_code = ? AND channel = ?"
                + (id == null ? "" : " AND id <> ?"), Integer.class,
                id == null ? new Object[]{code, channel} : new Object[]{code, channel, id});
        if (dup != null && dup > 0) return R.fail("40900", "同一通道下模板编码已存在：" + code);
        String title = str(req.get("title"));
        String sign = str(req.get("signName"));
        String ptid = str(req.get("providerTemplateId"));
        String remark = str(req.get("remark"));
        int status = intOf(req.get("status"), 1);
        if (id == null) {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO sys_message_template(institution_id, template_code, channel, title, content, variables,"
                                + " sign_name, provider_template_id, status, remark) VALUES(?,?,?,?,?,?,?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, 0L);
                ps.setString(2, code);
                ps.setInt(3, channel);
                ps.setString(4, title);
                ps.setString(5, content);
                ps.setString(6, variables);
                ps.setString(7, sign);
                ps.setString(8, ptid);
                ps.setInt(9, status);
                ps.setString(10, remark);
                return ps;
            }, kh);
            Number k = kh.getKey();
            return R.ok(k == null ? 0L : k.longValue());
        }
        jdbc.update("UPDATE sys_message_template SET template_code = ?, channel = ?, title = ?, content = ?, variables = ?,"
                        + " sign_name = ?, provider_template_id = ?, status = ?, remark = ?, updated_at = NOW() WHERE id = ?",
                code, channel, title, content, variables, sign, ptid, status, remark, id);
        return R.ok(id);
    }

    @PostMapping("/template/toggle/{id}")
    @Operation(summary = "启用/停用模板")
    public R<Boolean> toggleTemplate(@PathVariable Long id) {
        int n = jdbc.update("UPDATE sys_message_template SET status = IF(status = 1, 0, 1), updated_at = NOW() WHERE id = ?", id);
        return n > 0 ? R.ok(true) : R.fail("40400", "模板不存在");
    }

    @DeleteMapping("/template/{id}")
    @Operation(summary = "删除模板")
    public R<Boolean> deleteTemplate(@PathVariable Long id) {
        Map<String, Object> t = one("SELECT template_code, channel FROM sys_message_template WHERE id = ?", id);
        if (t == null) return R.fail("40400", "模板不存在");
        Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_log WHERE template_code = ? AND channel = ?",
                Integer.class, t.get("template_code"), t.get("channel"));
        if (used != null && used > 0) {
            jdbc.update("UPDATE sys_message_template SET status = 0, updated_at = NOW() WHERE id = ?", id);
            return R.fail("20000", "该模板已有 " + used + " 条发送记录，不能删除，已改为停用");
        }
        jdbc.update("DELETE FROM sys_message_template WHERE id = ?", id);
        return R.ok(true);
    }

    @PostMapping("/template/preview")
    @Operation(summary = "模板预览：渲染变量并列出缺失项")
    public R<Map<String, Object>> preview(@RequestBody Map<String, Object> req) {
        String content = str(req.get("content"));
        List<String> vars = varsOf(content);
        Map<String, String> values = new LinkedHashMap<>();
        Object rv = req.get("variables");
        if (rv instanceof Map<?, ?> mp) mp.forEach((k, v) -> values.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
        List<String> missing = new ArrayList<>();
        for (String v : vars) if (values.get(v) == null) missing.add(v);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("variables", vars);
        m.put("missing", missing);
        m.put("rendered", missing.isEmpty() ? render(content, values) : "");
        m.put("length", content == null ? 0 : content.length());
        m.put("billCount", billCount(MessageGateway.C_SMS, render(content, values)));
        return R.ok(m);
    }

    // ============================ 通道配置 ============================

    @GetMapping("/provider/options")
    @Operation(summary = "服务商下拉")
    public R<List<Map<String, Object>>> providerOptions() {
        return R.ok(gateway.providerOptions());
    }

    @GetMapping("/channel/list")
    @Operation(summary = "通道配置列表")
    public R<List<Map<String, Object>>> channelList() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM sys_message_channel ORDER BY id");
        return R.ok(rows.stream().map(r -> {
            Map<String, Object> m = mapTimes(r);
            m.put("channelCode", str(r.get("channel_code")));
            m.put("channelName", str(r.get("channel_name")).isEmpty()
                    ? MessageGateway.channelName(str(r.get("channel_code"))) : str(r.get("channel_name")));
            return m;
        }).toList());
    }

    @PostMapping("/channel/save")
    @Operation(summary = "保存通道配置")
    public R<Boolean> saveChannel(@RequestBody Map<String, Object> req) {
        String code = str(req.get("channelCode")).toUpperCase(Locale.ROOT);
        if (code.isEmpty()) return R.fail("40000", "请指定通道");
        String provider = str(req.get("provider"));
        if (!MessageGateway.PROVIDERS.contains(provider)) return R.fail("40000", "未知服务商：" + provider);
        if (MessageGateway.P_HTTP.equals(provider) && str(req.get("endpoint")).isEmpty()) {
            return R.fail("40000", "HTTP 网关必须填写地址（endpoint）");
        }
        int ready = intOf(req.get("ready"), 0);
        if (ready == 1 && MessageGateway.P_NONE.equals(provider)) {
            return R.fail("40000", "未选择服务商时不能标记为「已接入」");
        }
        int n = jdbc.update("UPDATE sys_message_channel SET provider = ?, provider_name = ?, endpoint = ?, access_key = ?,"
                        + " access_secret = ?, sign_name = ?, template_id = ?, daily_limit = ?, ready = ?, status = ?,"
                        + " remark = ?, updated_at = NOW() WHERE channel_code = ?",
                provider, providerName(provider), str(req.get("endpoint")), str(req.get("accessKey")),
                str(req.get("accessSecret")), str(req.get("signName")), str(req.get("templateId")),
                intOf(req.get("dailyLimit"), 0), ready, intOf(req.get("status"), 1), str(req.get("remark")), code);
        if (n == 0) return R.fail("40400", "通道不存在：" + code);
        return R.ok(true);
    }

    @PostMapping("/channel/test")
    @Operation(summary = "通道试发（落一条 biz_type=TEST 记录）")
    public R<Map<String, Object>> testChannel(@RequestBody Map<String, Object> req) {
        String code = str(req.get("channelCode")).toUpperCase(Locale.ROOT);
        String receiver = str(req.get("receiver"));
        if (receiver.isEmpty()) return R.fail("40000", "请填写测试收件地址（手机号 / openId）");
        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code = ?", code);
        if (cfg == null) return R.fail("40400", "通道不存在：" + code);
        String content = "【通道试发】" + MessageGateway.channelName(code) + "连通性测试，收件人 " + receiver
                + "，时间 " + LocalDateTime.now().format(DT);
        MessageGateway.Result r = gateway.send(cfg, code, receiver, content, Map.of());
        int channel = MessageGateway.channelNo(code);
        Map<String, Object> tpl = one("SELECT * FROM sys_message_template WHERE template_code = 'CHANNEL_TEST' AND channel = ?", channel);
        if (tpl == null) tpl = Map.of("template_code", "CHANNEL_TEST");
        Map<String, Object> reqLog = new LinkedHashMap<>();
        reqLog.put("receiverType", 9);
        reqLog.put("bizType", "TEST");
        reqLog.put("bizId", code);
        reqLog.put("sendBy", str(req.get("sendBy")));
        long id = insertLog(reqLog, tpl, channel, code, receiver, content, Map.of(),
                str(req.get("sendBy")), r.ok() ? ST_SUCCESS : ST_FAIL, r.message(),
                r.ok() ? r.thirdId() : null, 1, r.ok() ? null : LocalDateTime.now().plusMinutes(2));
        Map<String, Object> out = resultOf(r.ok(), r.message(), id, r.ok() ? ST_SUCCESS : ST_FAIL);
        out.put("provider", r.provider());
        return R.ok(out);
    }

    private String providerName(String provider) {
        return switch (provider) {
            case MessageGateway.P_LOCAL -> "本地联调";
            case MessageGateway.P_HTTP -> "通用 HTTP 网关";
            case MessageGateway.P_ALIYUN -> "阿里云短信";
            case MessageGateway.P_TENCENT -> "腾讯云短信";
            case MessageGateway.P_WECHAT -> "微信公众号";
            default -> "未接入";
        };
    }

    // ============================ 黑名单 ============================

    @GetMapping("/blacklist/list")
    @Operation(summary = "黑名单列表")
    public R<Map<String, Object>> blacklist(@RequestParam(required = false) Integer pageNum,
                                            @RequestParam(required = false) Integer pageSize,
                                            @RequestParam(required = false) String keyword) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isEmpty()) {
            w.append(" AND (receiver LIKE ? OR reason LIKE ?)");
            String k = "%" + keyword + "%";
            args.add(k); args.add(k);
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_blacklist" + w, Integer.class, args.toArray());
        List<Object> qa = new ArrayList<>(args);
        qa.add(ps);
        qa.add((pn - 1) * ps);
        List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM sys_message_blacklist" + w
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?", qa.toArray())
                .stream().map(r -> {
                    Map<String, Object> m = mapTimes(r);
                    m.put("channelName", str(r.get("channel_code")).isEmpty() ? "全通道"
                            : MessageGateway.channelName(str(r.get("channel_code"))));
                    m.put("expired", m.get("expire_at") != null && !"".equals(m.get("expire_at")) && str(r.get("expire_at")).compareTo(LocalDateTime.now().format(DT)) < 0);
                    return m;
                }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", total == null ? 0 : total);
        return R.ok(out);
    }

    @PostMapping("/blacklist/save")
    @Operation(summary = "加入黑名单")
    public R<Long> saveBlacklist(@RequestBody Map<String, Object> req) {
        String receiver = str(req.get("receiver")).trim();
        if (receiver.isEmpty()) return R.fail("40000", "请填写收件地址（手机号 / openId）");
        String channelCode = str(req.get("channelCode"));
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message_blacklist WHERE receiver = ? AND status = 1"
                + " AND IFNULL(channel_code, '') = ?", Integer.class, receiver, channelCode);
        if (dup != null && dup > 0) return R.fail("40900", "该收件地址已在黑名单内");
        String expire = str(req.get("expireAt"));
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO sys_message_blacklist(institution_id, channel_code, receiver,"
                    + " reason, expire_at, status, created_by) VALUES(?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, 0L);
            ps.setString(2, channelCode);
            ps.setString(3, receiver);
            ps.setString(4, str(req.get("reason")));
            if (expire.isEmpty()) ps.setNull(5, java.sql.Types.TIMESTAMP);
            else ps.setTimestamp(5, Timestamp.valueOf(expire.replace('T', ' ')));
            ps.setInt(6, 1);
            ps.setString(7, str(req.get("createdBy")));
            return ps;
        }, kh);
        Number k = kh.getKey();
        return R.ok(k == null ? 0L : k.longValue());
    }

    @PostMapping("/blacklist/remove/{id}")
    @Operation(summary = "移出黑名单（置为解除，保留记录）")
    public R<Boolean> removeBlacklist(@PathVariable Long id) {
        int n = jdbc.update("UPDATE sys_message_blacklist SET status = 0 WHERE id = ?", id);
        return n > 0 ? R.ok(true) : R.fail("40400", "记录不存在");
    }

    // ============================ 工具 ============================

    /** 从模板内容里抽取 {xxx} 占位，去重保序。 */
    static List<String> varsOf(String content) {
        List<String> out = new ArrayList<>();
        if (content == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{([A-Za-z0-9_]+)\\}").matcher(content);
        while (m.find()) {
            String k = m.group(1);
            if (!out.contains(k)) out.add(k);
        }
        return out;
    }

    private List<String> missingVars(String content, Map<String, String> vars) {
        List<String> missing = new ArrayList<>();
        for (String v : varsOf(content)) {
            String val = vars.get(v);
            if (val == null || val.trim().isEmpty()) missing.add(v);
        }
        return missing;
    }

    private String render(String content, Map<String, String> vars) {
        if (content == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{([A-Za-z0-9_]+)\\}").matcher(content);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = vars.getOrDefault(m.group(1), "");
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String statusText(int status) {
        return switch (status) {
            case ST_SUCCESS -> "成功";
            case ST_FAIL -> "失败待重试";
            case ST_ABANDON -> "已放弃";
            case ST_BLOCKED -> "已拦截";
            default -> "待发送";
        };
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, raw(args));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Object[] raw(Object... args) {
        if (args == null) return new Object[0];
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof LocalDateTime ldt) out[i] = Timestamp.valueOf(ldt);
            else out[i] = a;
        }
        return out;
    }

    /** Timestamp / LocalDateTime 统一成 yyyy-MM-dd HH:mm:ss 字符串，前端直接显示。 */
    private Map<String, Object> mapTimes(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        for (String k : List.of("created_at", "updated_at", "sent_at", "next_retry_time", "expire_at")) {
            Object v = m.get(k);
            if (v instanceof Timestamp ts) m.put(k, ts.toLocalDateTime().format(DT));
            else if (v instanceof LocalDateTime ldt) m.put(k, ldt.format(DT));
            else if (v instanceof java.util.Date d) m.put(k, new Timestamp(d.getTime()).toLocalDateTime().format(DT));
        }
        return m;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int intOf(Object o, int def) {
        if (o == null) return def;
        try {
            if (o instanceof Number n) return n.intValue();
            String s = String.valueOf(o).trim();
            return s.isEmpty() || "null".equals(s) ? def : Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    private static long longOf(Object o) {
        if (o == null) return 0L;
        try { return Long.parseLong(String.valueOf(o)); } catch (Exception e) { return 0L; }
    }

    private static boolean bool(Object o) {
        if (o instanceof Boolean b) return b;
        return o != null && ("true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o)));
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}
