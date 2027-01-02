package com.hms.admin.controller;

import com.hms.admin.service.report.ReportDeliveryKit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自助服务 C 端（P2-3）：自助机与手机浏览器共用的一套服务端渲染 H5。
 *
 * <p>为什么不做成独立前端工程：自助机装在体检中心大厅，手机端靠扫码/短信链接进入，
 * 两边都不适合依赖后台的 Vite 工程；这里沿用 P1-2 电子报告那套「不引外部资源、
 * 弱网可开」的服务端页面，一个 Controller 覆盖五条链路——</p>
 *
 * <ol>
 *   <li><b>身份核验</b>：体检号 + 手机号后 4 位（或身份证后 6 位），核验通过签发带签名的
 *       短链凭证 {@code no + e + k}，2 小时有效，不落会话、不写 Cookie。</li>
 *   <li><b>自助报到 / 登记</b>：已登记未检的人「确认到场」→ {@code person_status} 10→20、
 *       补 {@code exam_date}、缺登记单时补建零元订单，之后才给出导检单。</li>
 *   <li><b>导检单打印</b>：按执行科室分组列项目，页内直接打印；同时写 {@code pe_print_task}
 *       （导检单）并累加 {@code pe_exam_order.print_count}，补打次数可追。</li>
 *   <li><b>缴费查询</b>：展示应收 / 已收 / 待收与 {@code pe_payment} 流水。<b>线上支付通道
 *       未接入，页面不会伪造「支付成功」</b>，只给「到前台 / 自助机扫码缴费」的明确指引。</li>
 *   <li><b>报告查询下载</b>：复用 {@code report_delivery} 令牌体系，已签发且有效的直接给链接，
 *       出报告但没签发时可现场申请，签发后走 {@code /open/report/v/{token}} 验真页下载带水印 PDF。</li>
 *   <li><b>职业健康问卷</b>：职业病体检单按 {@code pe_occ_factor.symptoms} 取该阶段关联症状，
 *       抽取与后台问卷一致的「重点问询」项（★），提交落 {@code pe_occ_questionnaire}，
 *       与后台 {@code /admin/v2/occ/questionnaire} 同一张表、同一套症状口径。</li>
 * </ol>
 *
 * <p>所有动作写 {@code self_service_log}（谁、什么时候、从哪个 IP、做了什么、结果如何），
 * 自助机属于公共场所设备，留痕比省事重要。</p>
 */
@RestController
@RequestMapping("/open/self")
@Tag(name = "自助服务 C 端", description = "自助报到、导检单打印、缴费查询、报告查询下载、职业问卷填写（免登录，签名凭证）")
public class SelfServiceController {

    private static final Logger log = LoggerFactory.getLogger(SelfServiceController.class);

    /** 凭证签名盐：与报告交付分开，避免两套链接互相顶用。 */
    private static final String SECRET = "hms-self-service-v1";

    /** 凭证有效期（分钟）。 */
    private static final int TOKEN_MINUTES = 120;

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter KEY = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 四个职业健康检查阶段。 */
    private static final List<String> STAGES = List.of("上岗前", "在岗期间", "离岗时", "应急");

    /** 问卷症状清单（与后台 OccQuestionnaireController 保持一致，顺序也一致）。 */
    private static final List<String> SYMPTOMS = List.of(
            "头晕", "头痛", "眩晕", "失眠", "嗜睡", "多梦", "易激动", "疲乏无力", "四肢麻木",
            "动作不灵活", "肌肉抽搐", "情绪反常", "幻听", "幻视",
            "胸痛", "胸闷", "咳嗽", "咳痰", "咯血", "气促", "气短", "呼吸困难", "喘息", "哮喘", "震颤",
            "心悸", "心前区不适", "心前区疼痛",
            "食欲不振", "恶心", "呕吐", "腹胀", "腹痛", "肝区疼痛", "便秘", "便血", "腹泻",
            "皮下出血", "月经异常", "低热", "盗汗", "多汗", "口渴", "消瘦", "脱发", "皮疹", "皮肤瘙痒",
            "尿少", "尿频", "尿急", "尿痛", "血尿", "浮肿", "性欲减退", "肌肉及四肢关节", "全身酸痛",
            "肌肉疼痛", "肌无力及关节疼痛", "肢体无力",
            "视物模糊", "视力下降", "眼痛", "羞明", "流泪", "嗅觉减退", "鼻干燥", "鼻塞", "流鼻血",
            "流涕", "耳鸣", "耳聋", "流涎", "牙痛", "牙齿松动", "刷牙出血", "口腔异味", "口腔溃疡",
            "咽部疼痛", "声嘶",
            "色素脱失或沉着", "出血点（斑）", "赘生物", "水痘或大疱", "黄疸");

    /** 文本里出现的等价说法 → 清单用词（GBZ188 原文与问卷用词不完全一致）。 */
    private static final Map<String, String> ALIAS = new LinkedHashMap<>();

    static {
        ALIAS.put("乏力", "疲乏无力");
        ALIAS.put("四肢无力", "肢体无力");
        ALIAS.put("食欲减退", "食欲不振");
        ALIAS.put("食欲下降", "食欲不振");
        ALIAS.put("心慌", "心悸");
        ALIAS.put("头昏", "头晕");
        ALIAS.put("视力模糊", "视物模糊");
        ALIAS.put("视物不清", "视物模糊");
        ALIAS.put("听力下降", "耳聋");
        ALIAS.put("听力减退", "耳聋");
        ALIAS.put("憋气", "气短");
        ALIAS.put("气憋", "气短");
        ALIAS.put("烦躁", "易激动");
        ALIAS.put("易怒", "易激动");
        ALIAS.put("口干", "口渴");
        ALIAS.put("手脚麻木", "四肢麻木");
        ALIAS.put("手足麻木", "四肢麻木");
    }

    private final JdbcTemplate jdbc;
    private final AtomicLong idSeq = new AtomicLong(System.currentTimeMillis() * 1000L);

    public SelfServiceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void bootstrap() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS self_service_log ("
                    + " id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',"
                    + " pe_no VARCHAR(20) NULL COMMENT '体检号',"
                    + " action VARCHAR(32) NOT NULL COMMENT 'AUTH/HOME/GUIDE/PAY/REPORT/OCC/ARRIVE',"
                    + " result VARCHAR(16) NOT NULL COMMENT 'OK/DENY/FAIL',"
                    + " detail VARCHAR(500) NULL COMMENT '说明',"
                    + " ip VARCHAR(64) NULL COMMENT '来访 IP',"
                    + " user_agent VARCHAR(240) NULL COMMENT 'UA',"
                    + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '时间',"
                    + " PRIMARY KEY (id), KEY idx_ss_pe_no (pe_no), KEY idx_ss_action (action)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自助服务访问留痕'");
            log.info("[SELF] self_service_log 就绪");
        } catch (Exception e) {
            log.warn("[SELF] 建表跳过: {}", e.getMessage());
        }
    }

    // ==================================================================== 1. 入口与核验

    @Operation(summary = "自助服务首页（身份核验）")
    @GetMapping(value = {"", "/"}, produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> index(@RequestParam(required = false) String msg,
                                        @RequestParam(required = false, name = "no") String no) {
        StringBuilder sb = new StringBuilder();
        if (msg != null && !msg.isBlank()) sb.append(tip(false, msg));
        sb.append("<div class='card'>")
                .append("<div class='tip'>请输入体检号，并验证一项本人信息。")
                .append("体检号在导检单、缴费单或体检中心短信里可以找到。</div>")
                .append("<form method='post' action='/open/self/auth'>")
                .append("<label>体检号</label>")
                .append("<input name='no' value='").append(esc(nz(no))).append("' placeholder='如 TJ202612280006' ")
                .append("autocomplete='off' autocapitalize='characters' required>")
                .append("<label>手机号后 4 位 <span class='opt'>或</span> 身份证后 6 位</label>")
                .append("<input name='code' placeholder='任选一项验证' maxlength='18' autocomplete='off' required>")
                .append("<button class='btn' type='submit'>进入我的体检单</button>")
                .append("</form>")
                .append("<div class='tip small'>自助机与手机浏览器通用；信息仅用于当次核验，不作其它用途。</div>")
                .append("</div>");
        return page("自助服务", sb.toString(), null);
    }

    @Operation(summary = "身份核验（体检号 + 手机后四位 / 身份证后六位）")
    @PostMapping(value = "/auth", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> auth(@RequestParam(defaultValue = "") String no,
                                       @RequestParam(defaultValue = "") String code,
                                       HttpServletRequest request) {
        String peNo = nz(no).toUpperCase();
        String cd = nz(code).replace(" ", "");
        if (peNo.isEmpty()) return redirect("/open/self/?msg=" + enc("请先输入体检号"));
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) {
            writeLog(peNo, "AUTH", "DENY", "体检号不存在", request);
            return redirect("/open/self/?msg=" + enc("没有找到体检号 " + peNo + "，请核对或到前台查询") + "&no=" + enc(peNo));
        }
        String phone = nz(str(p.get("phone")));
        String idCard = nz(str(p.get("id_card_no"))).toUpperCase();
        boolean byPhone = phone.length() >= 4 && cd.length() == 4 && phone.endsWith(cd);
        boolean byId = idCard.length() >= 6 && cd.length() == 6 && idCard.endsWith(cd.toUpperCase());
        if (!byPhone && !byId) {
            writeLog(peNo, "AUTH", "DENY", "手机后四位或身份证后六位不匹配", request);
            return redirect("/open/self/?msg=" + enc("本人信息与登记不一致，请重新输入或到前台核验") + "&no=" + enc(peNo));
        }
        writeLog(peNo, "AUTH", "OK", byPhone ? "手机后四位核验通过" : "身份证后六位核验通过", request);
        String e = LocalDateTime.now().plusMinutes(TOKEN_MINUTES).format(KEY);
        return redirect(home(peNo, e, sign(peNo, e)));
    }

    @Operation(summary = "离开（清空凭证）")
    @GetMapping(value = "/bye", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> bye() {
        return page("已退出", "<div class='card ok'><div class='badge ok'>操作已完成</div>"
                + "<div class='tip'>为保护隐私，凭证链接已停止使用（" + TOKEN_MINUTES + " 分钟内不重新核验即自动失效）。"
                + "<a class='btn' href='/open/self/'>重新核验</a></div></div>", null);
    }

    // ==================================================================== 2. 我的体检单

    @Operation(summary = "我的体检单（自助服务主页面）")
    @GetMapping(value = "/home", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> homePage(@RequestParam(defaultValue = "") String no,
                                           @RequestParam(defaultValue = "") String e,
                                           @RequestParam(defaultValue = "") String k,
                                           HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);
        Map<String, Object> order = loadOrder(peNo);
        writeLog(peNo, "HOME", "OK", "打开我的体检单", request);

        int status = intOf(p.get("person_status"), 10);
        boolean occ = isOcc(p);
        BigDecimal receivable = order == null ? BigDecimal.ZERO : bd(order.get("total_receivable"));
        BigDecimal paid = paySum(order);
        BigDecimal left = receivable.subtract(paid);
        if (left.signum() < 0) left = BigDecimal.ZERO;

        StringBuilder sb = new StringBuilder();
        sb.append("<div class='card'>")
                .append("<div class='who'><b>").append(esc(str(p.get("name")))).append("</b>")
                .append("<span>").append(esc(sexName(p.get("sex_flag"))))
                .append(" · ").append(esc(str(p.get("age")))).append(" 岁</span></div>")
                .append(row("体检号", str(p.get("pe_no"))))
                .append(row("单位", emptyTo(str(p.get("work_unit")), "个人自费")))
                .append(row("部门 / 岗位", emptyTo(joinNonEmpty(str(p.get("dept_name")), str(p.get("work_type"))), "—")))
                .append(row("体检类型", physicalTypeName(p.get("physical_type_flag"))))
                .append(row("套餐", order == null ? "—" : emptyTo(str(order.get("package_name")), "现场自选项目")))
                .append(row("体检日期", emptyTo(str(p.get("exam_date")), "待安排")))
                .append(row("导检单号", emptyTo(str(p.get("guide_no")), "报到后生成")))
                .append("<div class='row'><span>当前状态</span><b>").append(statusBadge(status)).append("</b></div>")
                .append("</div>");

        // 金额
        sb.append("<div class='card'>")
                .append("<div class='money'><div><span>应收</span><b>").append(money(receivable)).append("</b></div>")
                .append("<div><span>已缴</span><b>").append(money(paid)).append("</b></div>")
                .append("<div><span>待缴</span><b class='").append(left.signum() > 0 ? "red" : "teal").append("'>")
                .append(money(left)).append("</b></div></div>");
        if (left.signum() > 0) {
            sb.append("<div class='tip small'>线上支付尚未开通，请到前台收费窗口或自助机扫码缴费；缴费后本页金额会即时更新。</div>");
        } else if (receivable.signum() > 0) {
            sb.append("<div class='tip small teal'>费用已结清，可直接凭导检单向科室报到。</div>");
        } else {
            sb.append("<div class='tip small'>尚未生成收费项目（团体体检由单位统一结算时此处为 0）。</div>");
        }
        sb.append("</div>");

        // 进度
        List<Map<String, Object>> items = loadItems(peNo);
        if (!items.isEmpty()) {
            Map<String, int[]> dept = new LinkedHashMap<>();
            for (Map<String, Object> it : items) {
                String d = emptyTo(str(it.get("dept")), "未指定科室");
                int[] c = dept.computeIfAbsent(d, x -> new int[2]);
                c[1]++;
                if (intOf(it.get("execStatus"), 0) >= 2) c[0]++;
            }
            int done = 0, total = 0;
            StringBuilder rows = new StringBuilder();
            for (Map.Entry<String, int[]> en : dept.entrySet()) {
                int dd = en.getValue()[0], tt = en.getValue()[1];
                done += dd;
                total += tt;
                rows.append("<div class='row'><span>").append(esc(en.getKey())).append("</span><b class='")
                        .append(dd >= tt ? "teal" : "").append("'>").append(dd).append(" / ").append(tt)
                        .append(dd >= tt ? " · 已完成" : "").append("</b></div>");
            }
            sb.append("<div class='card'><div class='h2'>检查进度 <em>")
                    .append(done).append(" / ").append(total).append(" 项</em>")
                    .append(progressBar(done, total)).append("</div>")
                    .append(rows).append("</div>");
        }

        // 动作
        sb.append("<div class='card'><div class='h2'>我可以做什么</div>");
        if (status <= 10) {
            sb.append("<form method='post' action='/open/self/arrive'>")
                    .append(hidden(peNo, e, k))
                    .append("<button class='btn' type='submit'>我已到场，确认报到</button>")
                    .append("<div class='tip small'>报到后系统把你的状态改为「在检」并生成导检单号。</div>")
                    .append("</form>");
        }
        String link = "/open/self/guide?no=" + enc(peNo) + "&e=" + enc(e) + "&k=" + enc(k);
        sb.append(status <= 10
                        ? "<a class='btn ghost disabled' href='javascript:void(0)'>导检单（请先报到）</a>"
                        : "<a class='btn' href='" + link + "'>查看 / 打印导检单</a>")
                .append("<a class='btn ghost' href='/open/self/pay?no=").append(esc(peNo)).append("&e=").append(esc(e))
                .append("&k=").append(esc(k)).append("'>缴费信息与流水</a>")
                .append("<a class='btn ghost' href='/open/self/report?no=").append(esc(peNo)).append("&e=").append(esc(e))
                .append("&k=").append(esc(k)).append("'>体检报告查询 / 下载</a>");
        if (occ) {
            sb.append("<a class='btn ghost' href='/open/self/occ?no=").append(esc(peNo)).append("&e=").append(esc(e))
                    .append("&k=").append(esc(k)).append("'>职业健康问卷填写</a>");
        }
        sb.append("<a class='btn ghost' href='/open/self/bye'>完成，退出</a></div>");

        return page("我的体检单 · " + str(p.get("name")), sb.toString(), footer());
    }

    @Operation(summary = "自助报到（确认到场，生成导检单号）")
    @PostMapping(value = "/arrive", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> arrive(@RequestParam(defaultValue = "") String no,
                                         @RequestParam(defaultValue = "") String e,
                                         @RequestParam(defaultValue = "") String k,
                                         HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);
        int status = intOf(p.get("person_status"), 10);
        if (status > 10) {
            writeLog(peNo, "ARRIVE", "OK", "重复报到（当前状态 " + status + "）", request);
            return redirect(home(peNo, e, k) + "&msg=" + enc("你已报到，无需重复操作"));
        }
        try {
            Long personId = lng(p.get("person_id"));
            String guideNo = nz(str(p.get("guide_no")));
            if (guideNo.isEmpty()) guideNo = nextGuideNo();
            jdbc.update("UPDATE pe_person SET person_status=20, exam_date=IFNULL(exam_date, CURDATE()),"
                    + " guide_no=IFNULL(NULLIF(guide_no,''),?), modify_time=NOW() WHERE person_id=?", guideNo, personId);
            if (loadOrder(peNo) == null) {
                long orderId = nextOrderId();
                Long campus;
                try {
                    campus = jdbc.queryForObject("SELECT campus_id FROM pe_person WHERE person_id=?", Long.class, personId);
                } catch (Exception ignore) {
                    campus = null;
                }
                jdbc.update("INSERT INTO pe_exam_order (order_id, person_id, pe_no, physical_type_flag, package_name,"
                                + " total_origin, total_discount, total_receivable, total_paid, status, source_channel, register_time, campus_id)"
                                + " VALUES (?,?,?,?, '现场自选项目', 0, 0, 0, 0, '1', 'SELF', NOW(), ?)",
                        orderId, personId, peNo, str(p.get("physical_type_flag")), campus);
            }
            writeLog(peNo, "ARRIVE", "OK", "自助报到成功，导检单号 " + guideNo, request);
            return redirect(home(peNo, e, k) + "&msg=" + enc("报到成功，导检单号 " + guideNo));
        } catch (Exception ex) {
            log.warn("[SELF] 报到失败 {}: {}", peNo, ex.getMessage());
            writeLog(peNo, "ARRIVE", "FAIL", ex.getMessage(), request);
            return page("报到失败", tip(false, "系统繁忙，请到前台办理报到"), null);
        }
    }

    // ==================================================================== 3. 导检单

    @Operation(summary = "导检单（可打印，按执行科室分组）")
    @GetMapping(value = "/guide", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> guide(@RequestParam(defaultValue = "") String no,
                                        @RequestParam(defaultValue = "") String e,
                                        @RequestParam(defaultValue = "") String k,
                                        HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);
        List<Map<String, Object>> items = loadItems(peNo);

        // 整体未结清时才在明细上提示待缴费，明细行的 pay_status 不随整单结清回写，直接照搬会误导患者
        Map<String, Object> gOrder = loadOrder(peNo);
        BigDecimal gLeft = (gOrder == null ? BigDecimal.ZERO : bd(gOrder.get("total_receivable"))).subtract(paySum(gOrder));
        boolean settled = gLeft.signum() <= 0;

        Map<String, List<Map<String, Object>>> byDept = new LinkedHashMap<>();
        for (Map<String, Object> it : items) {
            String d = emptyTo(str(it.get("dept")), "未指定科室");
            byDept.computeIfAbsent(d, x -> new ArrayList<>()).add(it);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<div class='gslip'>");
        sb.append("<div class='ghead'><div class='gt'>健康体检导检单</div>")
                .append("<div class='gsub'>").append(esc(str(p.get("name")))).append("　")
                .append(esc(sexName(p.get("sex_flag")))).append("　").append(esc(str(p.get("age")))).append(" 岁　")
                .append("体检号 ").append(esc(peNo)).append("</div>")
                .append("<div class='gsub'>").append(esc(emptyTo(str(p.get("work_unit")), "个人")))
                .append("　导检单号 ").append(esc(emptyTo(str(p.get("guide_no")), "—")))
                .append("　日期 ").append(esc(emptyTo(str(p.get("exam_date")), LocalDate.now().format(YMD))))
                .append("</div></div>");
        if (byDept.isEmpty()) {
            sb.append("<div class='tip'>还没有检查项目。团体体检需等前台维护套餐，个人体检请先到前台开单。</div>");
        } else {
            sb.append("<table class='gtab'><tr><th>科室</th><th>检查项目</th><th class='pr'>单价</th><th class='st'>状态</th></tr>");
            for (Map.Entry<String, List<Map<String, Object>>> en : byDept.entrySet()) {
                List<Map<String, Object>> list = en.getValue();
                for (int i = 0; i < list.size(); i++) {
                    Map<String, Object> it = list.get(i);
                    sb.append("<tr>");
                    if (i == 0) sb.append("<td rowspan='").append(list.size()).append("' class='dept'>")
                            .append(esc(en.getKey())).append("</td>");
                    sb.append("<td>").append(esc(str(it.get("name"))))
                            .append(itemBadges(it, settled)).append("</td>")
                            .append("<td class='pr'>").append(money(bd(it.get("price")))).append("</td>")
                            .append("<td class='st'>").append(execText(intOf(it.get("execStatus"), 0))).append("</td>")
                            .append("</tr>");
                }
            }
            sb.append("</table>");
        }
        sb.append("<div class='gfoot'>请按科室顺序检查，检查完一项由科室确认；空腹项目请先完成。<br>")
                .append("本单可重复打印，第 ").append(nextPrintCount(peNo)).append(" 次打印。</div>");
        sb.append("</div>");
        sb.append("<div class='card noprint'><button class='btn' onclick='window.print()'>打印 / 保存为 PDF</button>")
                .append("<a class='btn ghost' href='").append(home(peNo, e, k)).append("'>返回我的体检单</a></div>");

        recordPrint(peNo, p);
        writeLog(peNo, "GUIDE", "OK", "查看导检单，项目 " + items.size() + " 条", request);
        return page("导检单 · " + str(p.get("name")), sb.toString(), printCss());
    }

    // ==================================================================== 4. 缴费

    @Operation(summary = "缴费信息与流水（不接线上支付）")
    @GetMapping(value = "/pay", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> pay(@RequestParam(defaultValue = "") String no,
                                      @RequestParam(defaultValue = "") String e,
                                      @RequestParam(defaultValue = "") String k,
                                      HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        Map<String, Object> order = loadOrder(peNo);
        BigDecimal receivable = order == null ? BigDecimal.ZERO : bd(order.get("total_receivable"));
        BigDecimal paid = paySum(order);
        BigDecimal left = receivable.subtract(paid);
        if (left.signum() < 0) left = BigDecimal.ZERO;

        List<Map<String, Object>> flows = order == null ? List.of()
                : rows("SELECT amount, pay_type, pay_channel, cashier, DATE_FORMAT(pay_time,'%Y-%m-%d %H:%i') AS payTime,"
                + " IFNULL(trade_no,'') AS tradeNo, IFNULL(reverse_flag,0) AS reverseFlag, IFNULL(remark,'') AS remark"
                + " FROM pe_payment WHERE order_id=? ORDER BY pay_time DESC, pay_id DESC LIMIT 50", order.get("order_id"));

        StringBuilder sb = new StringBuilder();
        sb.append("<div class='card'>")
                .append("<div class='money'><div><span>应收</span><b>").append(money(receivable)).append("</b></div>")
                .append("<div><span>已缴</span><b>").append(money(paid)).append("</b></div>")
                .append("<div><span>待缴</span><b class='").append(left.signum() > 0 ? "red" : "teal").append("'>")
                .append(money(left)).append("</b></div></div>")
                .append(row("体检号", peNo))
                .append(row("套餐", order == null ? "—" : emptyTo(str(order.get("package_name")), "现场自选项目")))
                .append("</div>");

        if (left.signum() > 0) {
            sb.append("<div class='card'><div class='h2'>如何缴费</div>")
                    .append("<div class='tip'>线上支付通道尚未开通，请选择：</div>")
                    .append("<div class='steps'><div>① 前台收费窗口（支持现金、微信、支付宝、银行卡）</div>")
                    .append("<div>② 自助机扫码缴费（大厅东侧）</div>")
                    .append("<div>③ 团体体检由单位统一结算的，个人无需缴费</div></div>")
                    .append("<div class='tip small'>缴费后刷新本页即可看到流水；如需发票，请在收费窗口索取。</div></div>");
        } else if (receivable.signum() > 0) {
            sb.append("<div class='card ok'><div class='badge ok'>已结清</div>")
                    .append("<div class='tip'>费用已全部缴清，可凭导检单直接到科室检查。</div></div>");
        } else {
            sb.append("<div class='card'><div class='tip'>暂无应收费用（未开单或单位统一结算）。</div></div>");
        }

        sb.append("<div class='card'><div class='h2'>缴费流水</div>");
        if (flows.isEmpty()) {
            sb.append("<div class='tip'>还没有缴费记录。</div>");
        } else {
            sb.append("<table class='ftab'><tr><th>时间</th><th>金额</th><th>方式</th><th>渠道 / 单号</th></tr>");
            for (Map<String, Object> f : flows) {
                boolean rev = intOf(f.get("reverseFlag"), 0) == 1;
                sb.append("<tr><td>").append(esc(str(f.get("payTime")))).append("</td>")
                        .append("<td class='pr ").append(rev ? "red" : "").append("'>")
                        .append(rev ? "-" : "").append(money(bd(f.get("amount")))).append("</td>")
                        .append("<td>").append(esc(payTypeName(f.get("pay_type")))).append("</td>")
                        .append("<td class='sm'>").append(esc(emptyTo(str(f.get("payChannel")), str(f.get("cashier")))))
                        .append(str(f.get("tradeNo")).isEmpty() ? "" : "<br>" + esc(str(f.get("tradeNo"))))
                        .append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("</div><div class='card'><a class='btn ghost' href='").append(home(peNo, e, k))
                .append("'>返回我的体检单</a></div>");
        writeLog(peNo, "PAY", "OK", "查看缴费信息，待缴 " + left.toPlainString(), request);
        return page("缴费信息", sb.toString(), null);
    }

    // ==================================================================== 5. 报告

    @Operation(summary = "我的报告（已签发直接给链接，未签发可申请）")
    @GetMapping(value = "/report", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> report(@RequestParam(defaultValue = "") String no,
                                         @RequestParam(defaultValue = "") String e,
                                         @RequestParam(defaultValue = "") String k,
                                         @RequestParam(required = false) String msg,
                                         HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        List<Map<String, Object>> dl = rows("SELECT token, IFNULL(report_no,'') AS reportNo,"
                + " DATE_FORMAT(expire_at,'%Y-%m-%d %H:%i') AS expireAt, IFNULL(download_count,0) AS downloadCount,"
                + " IFNULL(max_download,10) AS maxDownload, DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS createdAt"
                + " FROM report_delivery WHERE pe_no=? AND IFNULL(target_type,'PERSON')='PERSON'"
                + " AND IFNULL(status,1)<>3 AND (expire_at IS NULL OR expire_at > NOW())"
                + " ORDER BY id DESC LIMIT 10", peNo);

        StringBuilder sb = new StringBuilder();
        if (msg != null && !msg.isBlank()) sb.append(tip(true, msg));
        sb.append("<div class='card'>")
                .append(row("姓名", str(p == null ? "" : p.get("name"))))
                .append(row("体检号", peNo))
                .append(row("体检日期", emptyTo(str(p == null ? "" : p.get("exam_date")), "—")))
                .append(row("报告状态", reportStatusText(p)))
                .append("</div>");

        if (!dl.isEmpty()) {
            sb.append("<div class='card'><div class='h2'>可查看的电子报告</div>");
            for (Map<String, Object> r : dl) {
                String tk = str(r.get("token"));
                sb.append("<div class='rep'><div class='rep-l'><b>个人体检报告</b>")
                        .append("<span>签发 ").append(esc(str(r.get("createdAt"))))
                        .append(" · 有效至 ").append(esc(str(r.get("expireAt"))))
                        .append(" · 已下载 ").append(r.get("downloadCount")).append("/").append(r.get("maxDownload"))
                        .append(" 次</span></div>")
                        .append("<a class='btn small' href='/open/report/v/").append(esc(tk)).append("'>查看 / 下载</a></div>");
            }
            sb.append("<div class='tip small'>下载件带「姓名 + 手机尾号」水印与验真二维码，请勿转发他人。</div></div>");
        } else {
            boolean ready = reportReady(p);
            sb.append("<div class='card'>")
                    .append("<div class='badge' style='background:#fef3e2;color:#b45309'>暂无可用电子报告</div>")
                    .append("<div class='tip'>")
                    .append(ready
                            ? "你的报告已出具，可在此申请电子版；申请后 1 分钟内即可下载。"
                            : "报告还没出具（体检未完成或总检未审核）。一般体检后 3–7 个工作日可查，请稍后再来。")
                    .append("</div>");
            if (ready) {
                sb.append("<form method='post' action='/open/self/report/apply'>")
                        .append(hidden(peNo, e, k))
                        .append("<button class='btn' type='submit'>申请电子报告</button></form>");
            }
            sb.append("</div>");
        }
        sb.append("<div class='card'><a class='btn ghost' href='").append(home(peNo, e, k))
                .append("'>返回我的体检单</a></div>");
        writeLog(peNo, "REPORT", "OK", "查看报告，可用 " + dl.size() + " 份", request);
        return page("我的报告", sb.toString(), null);
    }

    @Operation(summary = "申请电子报告（签发下载令牌）")
    @PostMapping(value = "/report/apply", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> reportApply(@RequestParam(defaultValue = "") String no,
                                              @RequestParam(defaultValue = "") String e,
                                              @RequestParam(defaultValue = "") String k,
                                              HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);
        if (!reportReady(p)) {
            writeLog(peNo, "REPORT", "DENY", "报告未出具，拒绝签发", request);
            return redirect("/open/self/report?no=" + enc(peNo) + "&e=" + enc(e) + "&k=" + enc(k)
                    + "&msg=" + enc("报告还没出具，暂不能申请"));
        }
        try {
            String token = ReportDeliveryKit.newToken();
            String reportNo = "R" + peNo;
            String expireAt = LocalDateTime.now().plusDays(30).format(DT);
            String hash = ReportDeliveryKit.sign(peNo, reportNo, expireAt, "hms-report-delivery-v1");
            String watermark = ReportDeliveryKit.watermarkText(str(p.get("name")), str(p.get("phone")), peNo);
            jdbc.update("INSERT INTO report_delivery (institution_id, batch_no, target_type, pe_no, report_no,"
                            + " person_name, phone, unit_name, delivery_type, token, token_hash, expire_at,"
                            + " max_download, download_count, status, watermark, created_by, created_at, updated_at)"
                            + " VALUES (1,?, 'PERSON', ?, ?, ?, ?, ?, 'SELF', ?, ?, ?, 10, 0, 1, ?, '自助申请', NOW(), NOW())",
                    "SELF" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE),
                    peNo, reportNo, str(p.get("name")), str(p.get("phone")), str(p.get("work_unit")),
                    token, hash, expireAt, watermark);
            writeLog(peNo, "REPORT", "OK", "自助签发电子报告令牌", request);
            return redirect("/open/report/v/" + token);
        } catch (Exception ex) {
            log.warn("[SELF] 签发报告令牌失败 {}: {}", peNo, ex.getMessage());
            writeLog(peNo, "REPORT", "FAIL", ex.getMessage(), request);
            return page("申请失败", tip(false, "签发失败，请稍后重试或联系体检中心"), null);
        }
    }

    // ==================================================================== 6. 职业问卷

    @Operation(summary = "职业健康问卷（GBZ188 重点问询）")
    @GetMapping(value = "/occ", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> occ(@RequestParam(defaultValue = "") String no,
                                      @RequestParam(defaultValue = "") String e,
                                      @RequestParam(defaultValue = "") String k,
                                      @RequestParam(required = false) String msg,
                                      HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);
        if (!isOcc(p)) {
            return page("职业健康问卷", "<div class='card'><div class='tip'>本次体检不是职业健康检查，无需填写职业问卷。</div>"
                    + "<a class='btn ghost' href='" + home(peNo, e, k) + "'>返回我的体检单</a></div>", null);
        }

        String stage = occStage(p);
        List<String> factorNames = splitNames(str(p.get("hazard_factor")));
        if (factorNames.isEmpty()) factorNames = splitNames(str(p.get("hazard_factors")));
        Map<String, Object> saved = loadAnswer(peNo);

        StringBuilder sb = new StringBuilder();
        if (msg != null && !msg.isBlank()) sb.append(tip(true, msg));
        sb.append("<div class='card'>")
                .append(row("姓名", str(p.get("name"))))
                .append(row("单位 / 部门", joinNonEmpty(str(p.get("work_unit")), str(p.get("dept_name")))))
                .append(row("体检阶段", stage))
                .append(row("申报危害因素", factorNames.isEmpty() ? "未登记" : String.join("、", factorNames)))
                .append("</div>");
        if (saved != null) {
            sb.append(tip(true, "已于 " + str(saved.get("savedAt")) + " 提交过，重新提交会覆盖上一次作答。"));
        }
        if (factorNames.isEmpty()) {
            sb.append("<div class='card'><div class='tip'>登记信息里没有职业危害因素，无法生成重点问询。"
                    + "请到前台补录后再填写，或直接找职业健康医师面询。</div>"
                    + "<a class='btn ghost' href='" + home(peNo, e, k) + "'>返回我的体检单</a></div>");
            return page("职业健康问卷", sb.toString(), null);
        }

        sb.append("<form method='post' action='/open/self/occ'>").append(hidden(peNo, e, k))
                .append("<input type='hidden' name='stage' value='").append(esc(stage)).append("'>");
        sb.append("<div class='card'><div class='h2'>一、自觉症状</div>")
                .append("<div class='tip'>请勾选近 3 个月内出现过的症状；带 <b class='star'>★</b> 的为你申报危害因素对应标准里的重点问询项。</div>");
        for (String f : factorNames) {
            Map<String, Object> factor = findFactor(f);
            // 标题用 pe_occ_factor 里的规范名，登记里写的化学式（As / H2S）作为注解，患者看得懂也认得出
            String label = factor == null ? f : str(factor.get("factor_name"));
            List<String> focus = focusOf(factor == null ? "" : stagePart(str(factor.get("symptoms")), stage));
            sb.append("<div class='fg'><div class='fg-t'>").append(esc(label));
            if (!label.equals(f)) sb.append("<i class='muted'>（登记写法：").append(esc(f)).append("）</i>");
            sb.append("</div>");
            if (focus.isEmpty()) {
                sb.append("<div class='tip small'>该因素在「").append(esc(stage))
                        .append("」阶段没有标准重点问询条目，如有不适请在下方的通用症状里勾选。</div>");
                continue;
            }
            sb.append("<div class='chips'>");
            for (String s : focus) {
                sb.append("<label class='chip'><input type='checkbox' name='symptom' value='")
                        .append(esc(label + "|" + s)).append("'><span class='star'>")
                        .append(esc(s)).append(" ★</span></label>");
            }
            sb.append("</div></div>");
        }
        // 通用症状一组：不属于任何因素标准条目，但本人确实有的，统一记到「其他」
        sb.append("<div class='fg'><div class='fg-t'>其他症状<i class='muted'>（不属于上述重点项，出现过请勾选）</i></div>")
                .append("<div class='chips'>");
        for (String s : COMMON_SYMPTOMS) {
            sb.append("<label class='chip'><input type='checkbox' name='symptom' value='")
                    .append(esc("其他|" + s)).append("'><span>").append(esc(s)).append("</span></label>");
        }
        sb.append("</div></div></div>");

        sb.append("<div class='card'><div class='h2'>二、既往病史与一般情况</div>")
                .append(field("既往职业病或疑似职业病", "occHis", savedValue(saved, "occHistory")))
                .append(field("既往慢性病史（高血压、糖尿病、肝肾疾病等）", "chronicHis", savedValue(saved, "chronicHistory")))
                .append(field("家族史（直系亲属职业病、肿瘤等）", "familyHis", savedValue(saved, "familyHistory")))
                .append(field("吸烟 / 饮酒情况", "habit", savedValue(saved, "habit")))
                .append(field("近期用药情况", "medicine", savedValue(saved, "medicine")))
                .append("</div>");

        sb.append("<div class='card'><div class='h2'>三、本人确认</div>")
                .append("<div class='tip'>以上信息由本人如实填写，如有隐瞒后果自负。</div>")
                .append("<button class='btn' type='submit'>提交问卷</button>")
                .append("<a class='btn ghost' href='").append(home(peNo, e, k)).append("'>返回我的体检单</a>")
                .append("</div></form>");

        writeLog(peNo, "OCC", "OK", "打开职业问卷，阶段 " + stage + "，因素 " + factorNames.size() + " 项", request);
        return page("职业健康问卷", sb.toString(), null);
    }

    @Operation(summary = "提交职业健康问卷")
    @PostMapping(value = "/occ", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> occSave(@RequestParam(defaultValue = "") String no,
                                          @RequestParam(defaultValue = "") String e,
                                          @RequestParam(defaultValue = "") String k,
                                          @RequestParam(defaultValue = "") String stage,
                                          @RequestParam(required = false) List<String> symptom,
                                          @RequestParam(defaultValue = "") String occHis,
                                          @RequestParam(defaultValue = "") String chronicHis,
                                          @RequestParam(defaultValue = "") String familyHis,
                                          @RequestParam(defaultValue = "") String habit,
                                          @RequestParam(defaultValue = "") String medicine,
                                          HttpServletRequest request) {
        Gate g = gate(no, e, k);
        if (!g.ok) return page("凭证已失效", expiredBlock(g.reason), null);
        String peNo = g.peNo;
        Map<String, Object> p = loadPerson(peNo);
        if (p == null) return page("凭证已失效", expiredBlock("体检记录已不存在"), null);

        // 症状按危害因素归组
        Map<String, List<String>> byFactor = new LinkedHashMap<>();
        Set<String> factors = new LinkedHashSet<>();
        if (symptom != null) {
            for (String s : symptom) {
                if (s == null) continue;
                int idx = s.indexOf('|');
                String f = idx < 0 ? "" : s.substring(0, idx);
                String sym = idx < 0 ? s.trim() : s.substring(idx + 1).trim();
                if (sym.isEmpty()) continue;
                byFactor.computeIfAbsent(f, x -> new ArrayList<>()).add(sym);
                // 「其他」是通用症状分组，不是危害因素，不写进 hazard_factors
                if (!f.isEmpty() && !"其他".equals(f)) factors.add(f);
            }
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("stage", stage);
        answer.put("symptoms", byFactor);
        answer.put("occHistory", occHis);
        answer.put("chronicHistory", chronicHis);
        answer.put("familyHistory", familyHis);
        answer.put("habit", habit);
        answer.put("medicine", medicine);
        answer.put("filling", "SELF");
        answer.put("filledAt", LocalDateTime.now().format(DT));

        try {
            long id = nextId("SELECT IFNULL(MAX(id),0) FROM pe_occ_questionnaire");
            jdbc.update("INSERT INTO pe_occ_questionnaire (id, pe_no, person_id, exam_stage, hazard_factors, answer_json,"
                            + " saved_at, operator) VALUES (?,?,?,?,?,CAST(? AS JSON),NOW(),'自助填写')"
                            + " ON DUPLICATE KEY UPDATE person_id=VALUES(person_id), exam_stage=VALUES(exam_stage),"
                            + " hazard_factors=VALUES(hazard_factors), answer_json=VALUES(answer_json),"
                            + " saved_at=VALUES(saved_at), operator=VALUES(operator)",
                    id, peNo, p.get("person_id"), nz(stage),
                    String.join(",", factors), toJson(answer));
            writeLog(peNo, "OCC", "OK", "提交职业问卷，勾选症状 " + (symptom == null ? 0 : symptom.size()) + " 条", request);
            StringBuilder sb = new StringBuilder();
            sb.append("<div class='card ok'><div class='badge ok'>问卷已提交</div>")
                    .append("<div class='tip'>职业健康医师会在检查时复核你的问询结果。")
                    .append("如需修改，返回后重新填写即可覆盖。</div>")
                    .append("<a class='btn' href='").append(home(peNo, e, k)).append("'>返回我的体检单</a>")
                    .append("<a class='btn ghost' href='/open/self/bye'>完成，退出</a></div>");
            return page("提交成功", sb.toString(), null);
        } catch (Exception ex) {
            log.warn("[SELF] 问卷保存失败 {}: {}", peNo, ex.getMessage());
            writeLog(peNo, "OCC", "FAIL", ex.getMessage(), request);
            return page("提交失败", tip(false, "保存失败：" + ex.getMessage()), null);
        }
    }

    /** 常规症状：某因素在该阶段没有标准条目时的通用勾选清单（取清单前 24 条高频项）。 */
    private static final List<String> COMMON_SYMPTOMS = SYMPTOMS.subList(0, 24);

    // ==================================================================== 数据装配

    private Map<String, Object> loadPerson(String peNo) {
        List<Map<String, Object>> rs = rows("SELECT p.person_id, p.pe_no, p.name, p.sex_flag, p.sex_name, p.age,"
                + " p.phone, p.id_card_no, p.work_unit, p.dept_name, p.work_type, p.exam_date, p.guide_no,"
                + " p.person_status, p.physical_type_flag, p.exam_stage, p.hazard_factor, IFNULL(p.hazard_factors,'') AS hazard_factors,"
                + " p.report_status, p.report_status_name"
                + " FROM pe_person p WHERE p.pe_no=? AND IFNULL(p.is_deleted,0)=0"
                + " ORDER BY p.person_id DESC LIMIT 1", peNo);
        return rs.isEmpty() ? null : rs.get(0);
    }

    private Map<String, Object> loadOrder(String peNo) {
        List<Map<String, Object>> rs = rows("SELECT order_id, package_name, total_origin, total_discount,"
                + " total_receivable, total_paid, status, IFNULL(print_count,0) AS printCount,"
                + " DATE_FORMAT(register_time,'%Y-%m-%d %H:%i') AS registerTime"
                + " FROM pe_exam_order WHERE pe_no=? ORDER BY register_time DESC, order_id DESC LIMIT 1", peNo);
        return rs.isEmpty() ? null : rs.get(0);
    }

    private List<Map<String, Object>> loadItems(String peNo) {
        try {
            return rows("SELECT IFNULL(oi.name_snapshot,'') AS name, IFNULL(oi.dept_name_snapshot,'') AS dept,"
                    + " IFNULL(oi.unit_price, IFNULL(oi.final_price,0)) AS price, IFNULL(oi.exec_status,0) AS execStatus,"
                    + " IFNULL(oi.item_type,1) AS itemType, IFNULL(oi.pay_status,0) AS payStatus"
                    + " FROM pe_order_item oi JOIN pe_exam_order o ON o.order_id=oi.order_id"
                    + " WHERE o.pe_no=? AND IFNULL(oi.discard_flag,0)=0"
                    + " ORDER BY oi.dept_name_snapshot, IFNULL(oi.sort_no,9999), oi.item_id LIMIT 300", peNo);
        } catch (Exception e) {
            log.warn("[SELF] 读取项目失败 {}: {}", peNo, e.getMessage());
            return List.of();
        }
    }

    private BigDecimal paySum(Map<String, Object> order) {
        if (order == null) return BigDecimal.ZERO;
        try {
            List<Map<String, Object>> rs = rows("SELECT IFNULL(SUM(CASE WHEN IFNULL(reverse_flag,0)=1 THEN -amount ELSE amount END),0) AS s"
                    + " FROM pe_payment WHERE order_id=?", order.get("order_id"));
            return rs.isEmpty() ? BigDecimal.ZERO : bd(rs.get(0).get("s"));
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private Map<String, Object> loadAnswer(String peNo) {
        try {
            List<Map<String, Object>> rs = rows("SELECT answer_json, DATE_FORMAT(saved_at,'%Y-%m-%d %H:%i') AS savedAt"
                    + " FROM pe_occ_questionnaire WHERE pe_no=? LIMIT 1", peNo);
            if (rs.isEmpty()) return null;
            Map<String, Object> out = new LinkedHashMap<>(rs.get(0));
            out.put("answer", parseJsonMap(str(rs.get(0).get("answer_json"))));
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 登记里的危害因素写成化学式（ZnO / H2S / C6H6）时也要能定位到具体因素。
     *
     * <p>键是归一化后的写法（小写、去空格、全角括号转半角），值是 {@code pe_occ_factor.factor_name}
     * 里能命中的片段；这张表与 {@code OccRosterComboService.FORMULA_ALIASES} 保持一致，
     * 保证名单自动配项与自助问卷认的是同一个因素。</p>
     */
    private static final Map<String, String> FORMULA_ALIASES = new HashMap<>();

    static {
        FORMULA_ALIASES.put("pb", "铅及其无机化合物");
        FORMULA_ALIASES.put("四乙基铅", "四乙基铅");
        FORMULA_ALIASES.put("pb(c2h5)4", "四乙基铅");
        FORMULA_ALIASES.put("hg", "汞及其无机化合物");
        FORMULA_ALIASES.put("mn", "锰及其无机化合物");
        FORMULA_ALIASES.put("be", "铍及其无机化合物");
        FORMULA_ALIASES.put("cd", "镉及其无机化合物");
        FORMULA_ALIASES.put("cr", "铬及其无机化合物");
        FORMULA_ALIASES.put("cr6+", "铬及其无机化合物");
        FORMULA_ALIASES.put("zno", "氧化锌");
        FORMULA_ALIASES.put("zn", "氧化锌");
        FORMULA_ALIASES.put("as", "砷及其化合物");
        FORMULA_ALIASES.put("ash3", "砷化氢");
        FORMULA_ALIASES.put("p", "磷及其无机化合物");
        FORMULA_ALIASES.put("ph3", "磷化氢");
        FORMULA_ALIASES.put("ba", "可溶性钡化合物");
        FORMULA_ALIASES.put("v", "钒及其无机化合物");
        FORMULA_ALIASES.put("v2o5", "钒及其无机化合物");
        FORMULA_ALIASES.put("tl", "铊及其无机化合物");
        FORMULA_ALIASES.put("ni(co)4", "羰基镍");
        FORMULA_ALIASES.put("f", "氟及其无机化合物");
        FORMULA_ALIASES.put("hf", "氟及其无机化合物");
        FORMULA_ALIASES.put("c6h6", "苯");
        FORMULA_ALIASES.put("cs2", "二硫化碳");
        FORMULA_ALIASES.put("ccl4", "四氯化碳");
        FORMULA_ALIASES.put("ch3oh", "甲醇");
        FORMULA_ALIASES.put("ch4o", "甲醇");
        FORMULA_ALIASES.put("c6h14", "正己烷");
        FORMULA_ALIASES.put("c2h4cl2", "1,2-二氯乙烷");
        FORMULA_ALIASES.put("c6h5no2", "苯的氨基与硝基化合物");
        FORMULA_ALIASES.put("c6h5nh2", "苯的氨基与硝基化合物");
        FORMULA_ALIASES.put("tnt", "三硝基甲苯");
        FORMULA_ALIASES.put("c6h2ch3(no2)3", "三硝基甲苯");
        FORMULA_ALIASES.put("cl2", "氯气");
        FORMULA_ALIASES.put("so2", "二氧化硫");
        FORMULA_ALIASES.put("nox", "氮氧化物");
        FORMULA_ALIASES.put("nh3", "氨");
        FORMULA_ALIASES.put("cocl2", "光气");
        FORMULA_ALIASES.put("hcho", "甲醛");
        FORMULA_ALIASES.put("ch2o", "甲醛");
        FORMULA_ALIASES.put("co", "一氧化碳");
        FORMULA_ALIASES.put("h2s", "硫化氢");
        FORMULA_ALIASES.put("c2h3cl", "氯乙烯");
        FORMULA_ALIASES.put("c2hcl3", "三氯乙烯");
        FORMULA_ALIASES.put("c3h5cl", "氯丙烯");
        FORMULA_ALIASES.put("c4h5cl", "氯丁二烯");
        FORMULA_ALIASES.put("hcn", "氰及腈类化合物");
        FORMULA_ALIASES.put("c6h6o", "酚");
        FORMULA_ALIASES.put("c6h5oh", "酚");
        FORMULA_ALIASES.put("c6h5ch3", "甲苯");
        FORMULA_ALIASES.put("c7h8", "甲苯");
        FORMULA_ALIASES.put("c2h4o", "环氧乙烷");
        FORMULA_ALIASES.put("c3h7no", "二甲基甲酰胺");
        FORMULA_ALIASES.put("c2h6o4s", "硫酸二甲酯");
        FORMULA_ALIASES.put("(ch3o)2so2", "硫酸二甲酯");
        FORMULA_ALIASES.put("ch2clcooh", "氯乙酸");
        FORMULA_ALIASES.put("c2h3clo2", "氯乙酸");
        FORMULA_ALIASES.put("ch3i", "碘甲烷");
        FORMULA_ALIASES.put("ch3br", "溴甲烷");
    }

    /** 危害因素全量缓存（97 条），解析一次复用，避免每个因素都打一次库。 */
    private volatile List<Map<String, Object>> factorCache;

    /**
     * 登记写法 → pe_occ_factor 行：先精确、再去括号注释、再查化学式别名、最后按包含关系取最长命中。
     * 逻辑与 {@code OccRosterComboService.resolveFactor} 同口径。
     */
    private Map<String, Object> findFactor(String token) {
        String t = norm(token);
        if (t.isEmpty()) return null;
        List<Map<String, Object>> fs = allFactors();
        for (Map<String, Object> f : fs) if (norm(str(f.get("factor_name"))).equals(t)) return f;
        for (Map<String, Object> f : fs) {
            String n = norm(str(f.get("factor_name")));
            String base = norm(baseName(str(f.get("factor_name"))));
            if (n.equals(t) || base.equals(t)) return f;
        }
        String kw = FORMULA_ALIASES.get(formulaKey(token));
        if (kw != null) {
            String k = norm(kw);
            for (Map<String, Object> f : fs) {
                String n = norm(str(f.get("factor_name")));
                if (n.equals(k) || norm(baseName(str(f.get("factor_name")))).contains(k)) return f;
            }
        }
        // 两字以内的通用词（如「粉尘」）不做模糊包含，避免套到不相干的具体因素上
        if (t.length() < 3) return null;
        Map<String, Object> best = null;
        String bestName = "";
        for (Map<String, Object> f : fs) {
            String base = norm(baseName(str(f.get("factor_name"))));
            if (base.length() < 2) continue;
            if ((t.contains(base) || base.contains(t)) && base.length() > bestName.length()) {
                best = f;
                bestName = base;
            }
        }
        return best;
    }

    private List<Map<String, Object>> allFactors() {
        List<Map<String, Object>> c = factorCache;
        if (c != null && !c.isEmpty()) return c;
        c = rows("SELECT factor_name, symptoms FROM pe_occ_factor WHERE IFNULL(status_flag,1)=1 ORDER BY sort_no ASC LIMIT 500");
        if (!c.isEmpty()) factorCache = c;
        return c;
    }

    private static String formulaKey(String token) {
        String t = norm(token);
        return t.replace(" ", "");
    }

    private static String baseName(String name) {
        int i = name.indexOf('（');
        int j = name.indexOf('(');
        int cut = i < 0 ? j : (j < 0 ? i : Math.min(i, j));
        return cut > 0 ? name.substring(0, cut) : name;
    }

    private static String norm(String v) {
        return v == null ? "" : v.replaceAll("[\\s　]", "")
                .replace('（', '(').replace('）', ')').toLowerCase();
    }

    /** 从「上岗前：… \n 在岗期间：…」多阶段文本里取指定阶段那一行。 */
    private String stagePart(String all, String stage) {
        if (all == null || all.isEmpty()) return "";
        for (String line : all.split("\\r?\\n")) {
            String s = line.trim();
            if (s.startsWith(stage + "：") || s.startsWith(stage + ":")) return s.substring(stage.length() + 1).trim();
        }
        boolean hasPrefix = all.matches("(?s).*(上岗前|在岗期间|离岗时|离岗后|应急)[：:].*");
        return hasPrefix ? "" : all.trim();
    }

    /** 关联症状文本 → 命中清单的重点问询项（与后台问卷同一口径）。 */
    private List<String> focusOf(String text) {
        if (text == null || text.isEmpty()) return List.of();
        Set<String> hit = new LinkedHashSet<>();
        for (String sym : SYMPTOMS) if (text.contains(sym)) hit.add(sym);
        for (Map.Entry<String, String> en : ALIAS.entrySet()) if (text.contains(en.getKey())) hit.add(en.getValue());
        List<String> ordered = new ArrayList<>();
        for (String sym : SYMPTOMS) if (hit.contains(sym)) ordered.add(sym);
        return ordered;
    }

    private String occStage(Map<String, Object> p) {
        String st = nz(str(p.get("exam_stage")));
        if (STAGES.contains(st)) return st;
        String pkg = "";
        Map<String, Object> order = loadOrder(str(p.get("pe_no")));
        if (order != null) pkg = nz(str(order.get("package_name")));
        if (pkg.contains("离岗")) return "离岗时";
        if (pkg.contains("应急")) return "应急";
        if (pkg.contains("上岗前") || pkg.contains("岗前") || pkg.contains("入职")) return "上岗前";
        return "在岗期间";
    }

    private boolean isOcc(Map<String, Object> p) {
        if (p == null) return false;
        if ("2".equals(nz(str(p.get("physical_type_flag"))))) return true;
        if (!nz(str(p.get("exam_stage"))).isEmpty()) return true;
        return !nz(str(p.get("hazard_factor"))).isEmpty();
    }

    private boolean reportReady(Map<String, Object> p) {
        if (p == null) return false;
        int rs = intOf(p.get("report_status"), 0);
        if (rs >= 2) return true;
        String name = nz(str(p.get("report_status_name")));
        if (name.contains("已出") || name.contains("已发") || name.contains("完成")) return true;
        // 兜底：总检诊断已出（report_flag=1）也认为可出报告
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM general_check_diagnosis WHERE visit_no=? AND IFNULL(report_flag,1)=1",
                    Integer.class, str(p.get("pe_no")));
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private String reportStatusText(Map<String, Object> p) {
        if (p == null) return "—";
        String name = nz(str(p.get("report_status_name")));
        if (!name.isEmpty()) return name;
        return reportReady(p) ? "已出具" : "未出具";
    }

    private void recordPrint(String peNo, Map<String, Object> p) {
        try {
            Integer count = jdbc.queryForObject("SELECT IFNULL(MAX(print_count),0)+1 FROM pe_print_task WHERE exam_no=? AND print_type=1",
                    Integer.class, peNo);
            int c = count == null ? 1 : count;
            jdbc.update("INSERT INTO pe_print_task (print_task_id, print_type, print_type_name, person_id, exam_no, person_name,"
                            + " print_count, reprint_flag, print_status, print_status_name, operator_name, print_time)"
                            + " VALUES (?,1,'导检单',?,?,?,?,?,1,'已打印','自助机',NOW())",
                    nextId("SELECT IFNULL(MAX(print_task_id),0) FROM pe_print_task"), str(p.get("person_id")), peNo,
                    str(p.get("name")), c, c > 1 ? 1 : 0);
            jdbc.update("UPDATE pe_exam_order SET print_count=?, last_print_time=NOW() WHERE pe_no=?"
                    + " AND order_id=(SELECT MAX(order_id) FROM (SELECT order_id FROM pe_exam_order WHERE pe_no=?) t)",
                    c, peNo, peNo);
        } catch (Exception e) {
            log.warn("[SELF] 打印留痕失败 {}: {}", peNo, e.getMessage());
        }
    }

    private int nextPrintCount(String peNo) {
        try {
            Integer c = jdbc.queryForObject("SELECT IFNULL(MAX(print_count),0)+1 FROM pe_print_task WHERE exam_no=? AND print_type=1",
                    Integer.class, peNo);
            return c == null ? 1 : c;
        } catch (Exception e) {
            return 1;
        }
    }

    private String nextGuideNo() {
        try {
            Integer c = jdbc.queryForObject("SELECT COUNT(*)+1 FROM pe_person WHERE guide_no LIKE ?",
                    Integer.class, "%" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "%");
            return "G" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + String.format("%04d", c == null ? 1 : c);
        } catch (Exception e) {
            return "G" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + String.format("%04d", System.currentTimeMillis() % 10000);
        }
    }

    private long nextOrderId() {
        try {
            Long max = jdbc.queryForObject("SELECT IFNULL(MAX(order_id),0) FROM pe_exam_order", Long.class);
            long base = max == null ? 4000000000000002000L : max;
            return Math.max(base + 1, idSeq.incrementAndGet());
        } catch (Exception e) {
            return idSeq.incrementAndGet();
        }
    }

    private long nextId(String sql) {
        try {
            Long max = jdbc.queryForObject(sql, Long.class);
            long base = max == null ? 0L : max;
            return Math.max(base + 1, idSeq.incrementAndGet());
        } catch (Exception e) {
            return idSeq.incrementAndGet();
        }
    }

    // ==================================================================== 凭证

    private static final class Gate {
        boolean ok;
        String peNo = "";
        String reason = "";
    }

    private Gate gate(String no, String e, String k) {
        Gate g = new Gate();
        g.peNo = nz(no).toUpperCase();
        if (g.peNo.isEmpty()) {
            g.reason = "缺少体检号，请从身份核验入口进入";
            return g;
        }
        String exp = nz(e);
        if (exp.isEmpty()) {
            g.reason = "缺少有效期参数，请从身份核验入口进入";
            return g;
        }
        if (!sign(g.peNo, exp).equals(nz(k))) {
            g.reason = "凭证签名不符（链接可能被改动），请重新核验身份";
            return g;
        }
        try {
            LocalDateTime t = LocalDateTime.parse(exp, KEY);
            if (t.isBefore(LocalDateTime.now())) {
                g.reason = "凭证已过期（有效 " + TOKEN_MINUTES + " 分钟），请重新核验身份";
                return g;
            }
        } catch (Exception ex) {
            g.reason = "凭证格式不正确，请重新核验身份";
            return g;
        }
        g.ok = true;
        return g;
    }

    private String sign(String peNo, String e) {
        return ReportDeliveryKit.sign(peNo, "SELF", e, SECRET).substring(0, 32);
    }

    private String home(String peNo, String e, String k) {
        return "/open/self/home?no=" + enc(peNo) + "&e=" + enc(e) + "&k=" + enc(k);
    }

    private long lng(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return 0L; }
    }

    // ==================================================================== 留痕

    private void writeLog(String peNo, String action, String result, String detail, HttpServletRequest request) {
        try {
            String ip = "", ua = "";
            if (request != null) {
                String h = request.getHeader("X-Forwarded-For");
                ip = h != null && !h.isBlank() ? h.split(",")[0].trim() : request.getRemoteAddr();
                String u = request.getHeader("User-Agent");
                ua = u == null ? "" : (u.length() > 236 ? u.substring(0, 236) : u);
            }
            jdbc.update("INSERT INTO self_service_log (pe_no, action, result, detail, ip, user_agent)"
                            + " VALUES (?,?,?,?,?,?)",
                    peNo, action, result, detail != null && detail.length() > 480 ? detail.substring(0, 480) : detail, ip, ua);
        } catch (Exception e) {
            log.warn("[SELF] 留痕写入失败: {}", e.getMessage());
        }
    }

    // ==================================================================== 渲染

    private ResponseEntity<String> page(String title, String content, String extraCss) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>")
                .append("<meta name='format-detection' content='telephone=no'>")
                .append("<title>").append(esc(title)).append("</title><style>")
                .append(":root{--teal:#0b7a70;--teal2:#14bfa9;--line:#e6e9ee;--muted:#6b7280;--bg:#f4f8fc}")
                .append("*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}")
                .append("body{margin:0 auto;padding:16px 14px 40px;background:var(--bg);color:#111827;max-width:680px;")
                .append("font:15px/1.62 -apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',system-ui,sans-serif}")
                .append("h1{font-size:17px;margin:4px 0 14px;font-weight:600}")
                .append(".card{background:#fff;border:1px solid var(--line);border-radius:14px;padding:15px;margin-bottom:12px;")
                .append("box-shadow:0 1px 2px rgba(16,24,40,.03)}")
                .append(".card.ok{border-color:#bfe7df;background:#f4fdfa}")
                .append(".row{display:flex;justify-content:space-between;gap:12px;padding:7px 0;border-bottom:1px dashed #f0f1f3;font-size:14px}")
                .append(".row:last-child{border-bottom:none}.row span{color:var(--muted);flex:none}")
                .append(".row b{font-weight:600;text-align:right;word-break:break-all}")
                .append(".who{display:flex;align-items:baseline;gap:10px;padding-bottom:8px;border-bottom:1px solid #f2f4f7;margin-bottom:4px}")
                .append(".who b{font-size:19px}.who span{color:var(--muted);font-size:13px}")
                .append(".h2{font-size:14px;font-weight:600;margin:0 0 10px;display:flex;align-items:center;justify-content:space-between;gap:8px}")
                .append(".h2 em{font-style:normal;font-weight:500;color:var(--teal);font-size:12.5px;flex:none}")
                .append(".badge{display:inline-block;font-size:12px;padding:2px 10px;border-radius:999px;margin-bottom:8px}")
                .append(".badge.ok{background:#e6f5f1;color:var(--teal)}")
                .append(".tip{color:var(--muted);font-size:13.5px;line-height:1.75;margin:4px 0 10px}")
                .append(".tip.small{font-size:12.5px}.tip.teal{color:var(--teal)}")
                .append(".tip b.star,.star{color:#c2410c}")
                .append(".muted{color:#9aa3ad;font-weight:400;font-size:12px;font-style:normal;margin-left:4px}")
                .append(".btn{display:block;text-align:center;background:var(--teal);color:#fff;text-decoration:none;")
                .append("padding:13px;border-radius:12px;font-size:15.5px;font-weight:600;margin-top:10px;border:none;width:100%;cursor:pointer}")
                .append(".btn.ghost{background:#fff;color:var(--teal);border:1px solid #cfe9e4}")
                .append(".btn.small{display:inline-block;width:auto;padding:8px 16px;font-size:13.5px;margin:0 0 0 8px;flex:none}")
                .append(".btn.disabled{background:#e9edf2;color:#9aa3ad;pointer-events:none}")
                .append("label{display:block;font-size:13px;color:var(--muted);margin:12px 0 6px}")
                .append("label .opt{color:#b6bec8}")
                .append("input,textarea{width:100%;border:1px solid var(--line);border-radius:11px;padding:12px;font-size:16px;")
                .append("background:#fbfcfd;font-family:inherit}")
                .append("textarea{min-height:64px;resize:vertical;font-size:14.5px;line-height:1.6}")
                .append(".money{display:flex;gap:8px;margin-bottom:10px}")
                .append(".money>div{flex:1;background:#f7fafc;border-radius:10px;padding:9px 10px;text-align:center}")
                .append(".money span{display:block;font-size:11.5px;color:var(--muted)}")
                .append(".money b{font-size:18px;font-variant-numeric:tabular-nums}")
                .append(".teal{color:var(--teal)}.red{color:#c2410c}")
                .append(".steps div{font-size:13.5px;color:#374151;padding:5px 0}")
                .append(".rep{display:flex;align-items:center;gap:10px;padding:10px 0;border-bottom:1px dashed #f0f1f3}")
                .append(".rep:last-child{border-bottom:none}.rep-l{flex:1;min-width:0}")
                .append(".rep-l b{font-size:14px;display:block}.rep-l span{font-size:12px;color:var(--muted)}")
                .append(".fg{margin-bottom:14px}.fg-t{font-size:13.5px;font-weight:600;margin:8px 0 6px;color:#0f172a}")
                .append(".chips{display:flex;flex-wrap:wrap;gap:7px}")
                .append(".chip{display:inline-flex;align-items:center;margin:0}")
                .append(".chip input{display:none}")
                .append(".chip span{display:inline-block;border:1px solid var(--line);border-radius:999px;padding:6px 12px;")
                .append("font-size:13px;background:#fbfcfd;color:#374151}")
                .append(".chip input:checked+span{background:#e6f5f1;border-color:var(--teal2);color:var(--teal);font-weight:600}")
                .append(".field{margin-bottom:4px}")
                .append(".bar{height:7px;border-radius:4px;background:#edf1f5;overflow:hidden;margin:8px 0 4px}")
                .append(".bar i{display:block;height:100%;background:linear-gradient(90deg,var(--teal),var(--teal2))}")
                .append("table{width:100%;border-collapse:collapse;font-size:13.5px}")
                .append("th{text-align:left;color:var(--muted);font-weight:500;font-size:12px;padding:6px 4px;border-bottom:1px solid var(--line)}")
                .append("td{padding:9px 4px;border-bottom:1px solid #f5f6f8;vertical-align:top}")
                .append("td.pr,th.pr{text-align:right;white-space:nowrap}td.st,th.st{text-align:center;white-space:nowrap}")
                .append("td.sm{font-size:12px;color:var(--muted);word-break:break-all}")
                .append("footer{color:#9ca3af;font-size:12px;text-align:center;margin-top:18px;line-height:1.8}")
                .append(extraCss == null ? "" : extraCss)
                .append("</style></head><body><h1>").append(esc(title)).append("</h1>")
                .append(content)
                .append(footerText())
                .append("</body></html>");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", "no-store")
                .body(sb.toString());
    }

    private String footer() {
        return "";
    }

    private String footerText() {
        return "<footer>智能体检 · 自助服务<br>如遇问题请到前台，或联系体检中心工作人员</footer>";
    }

    private String printCss() {
        return ".gslip{background:#fff;border:1px solid var(--line);border-radius:12px;padding:16px;margin-bottom:12px}"
                + ".ghead{border-bottom:2px solid #0b7a70;padding-bottom:10px;margin-bottom:12px}"
                + ".gt{font-size:18px;font-weight:700;letter-spacing:1px;text-align:center;color:#0b3b36}"
                + ".gsub{font-size:12.5px;color:#4b5563;text-align:center;margin-top:5px}"
                + ".gtab{width:100%;border-collapse:collapse;font-size:12.5px;margin-bottom:10px}"
                + ".gtab th{background:#f1f7f6;border:1px solid #d9e5e3;padding:6px;font-size:12px;color:#0b3b36;font-weight:600}"
                + ".gtab td{border:1px solid #e3ebea;padding:6px 7px}"
                + ".gtab td.dept{font-weight:600;color:#0b3b36;background:#fafcfc;width:88px}"
                + ".gfoot{font-size:11.5px;color:#6b7280;line-height:1.8;border-top:1px dashed #d9e5e3;padding-top:8px}"
                + ".badge2{display:inline-block;font-size:10.5px;padding:0 5px;border-radius:3px;background:#eef2f7;color:#4b5563;margin-left:5px}"
                + "@media print{body{background:#fff;padding:0;max-width:none}h1{display:none}.noprint{display:none}"
                + ".gslip{border:none;border-radius:0;padding:0}.gslip+.card{display:none}}";
    }

    private String tip(boolean ok, String text) {
        return "<div class='card' style='padding:11px 13px;margin-bottom:12px;"
                + (ok ? "border-color:#bfe7df;background:#f4fdfa'" : "border-color:#f3d6d1;background:#fdf6f5'")
                + "'><div class='tip' style='margin:0;color:" + (ok ? "#0b7a70" : "#b42318") + "'>" + esc(text) + "</div></div>";
    }

    private String expiredBlock(String reason) {
        return "<div class='card'><div class='badge' style='background:#fdeceb;color:#b42318'>无法继续</div>"
                + "<div class='tip' style='color:#b42318'>" + esc(reason) + "</div>"
                + "<a class='btn' href='/open/self/'>重新核验身份</a></div>";
    }

    private String row(String label, String value) {
        return "<div class='row'><span>" + esc(label) + "</span><b>" + esc(value == null ? "" : value) + "</b></div>";
    }

    private String field(String label, String name, String value) {
        return "<div class='field'><label>" + esc(label) + "</label><textarea name='" + esc(name) + "'>"
                + esc(value == null ? "" : value) + "</textarea></div>";
    }

    private String hidden(String peNo, String e, String k) {
        return "<input type='hidden' name='no' value='" + esc(peNo) + "'>"
                + "<input type='hidden' name='e' value='" + esc(e) + "'>"
                + "<input type='hidden' name='k' value='" + esc(k) + "'>";
    }

    private String statusBadge(int status) {
        return switch (status) {
            case 10 -> "<span class='badge' style='background:#eef2f7;color:#475569'>已登记 · 待报到</span>";
            case 20 -> "<span class='badge ok'>在检中</span>";
            case 30 -> "<span class='badge' style='background:#e6f5f1;color:#0b7a70'>检查完成</span>";
            case 100 -> "<span class='badge' style='background:#fdeceb;color:#b42318'>已退检</span>";
            default -> "<span class='badge' style='background:#eef2f7;color:#475569'>状态 " + status + "</span>";
        };
    }

    private String progressBar(int done, int total) {
        int pct = total <= 0 ? 0 : Math.min(100, Math.round(done * 100f / total));
        return "<div class='bar'><i style='width:" + pct + "%'></i></div>";
    }

    private String execText(int st) {
        return switch (st) {
            case 2, 3 -> "已完成";
            case 4 -> "已弃检";
            default -> "待检查";
        };
    }

    private String itemBadges(Map<String, Object> it, boolean settled) {
        StringBuilder sb = new StringBuilder();
        if (intOf(it.get("itemType"), 1) == 2) sb.append("<span class='badge2'>组合</span>");
        if (!settled && intOf(it.get("payStatus"), 0) == 0) sb.append("<span class='badge2'>待缴费</span>");
        return sb.toString();
    }

    private String sexName(Object flag) {
        String f = nz(str(flag));
        return "1".equals(f) ? "男" : ("2".equals(f) ? "女" : "");
    }

    private String physicalTypeName(Object flag) {
        return switch (nz(str(flag))) {
            case "1" -> "健康体检";
            case "2" -> "职业病体检";
            case "3" -> "健康证体检";
            case "4" -> "学生体检";
            default -> "健康体检";
        };
    }

    private String payTypeName(Object t) {
        return switch (nz(str(t))) {
            case "1" -> "现金";
            case "2" -> "微信";
            case "3" -> "支付宝";
            case "4" -> "银行卡";
            case "5" -> "单位记账";
            case "6" -> "医保";
            default -> "其它";
        };
    }

    private String money(BigDecimal v) {
        if (v == null) return "¥0.00";
        return "¥" + v.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private String joinNonEmpty(String a, String b) {
        if (a == null || a.isBlank()) return b == null ? "" : b;
        if (b == null || b.isBlank()) return a;
        return a + " · " + b;
    }

    private String emptyTo(String v, String def) {
        return v == null || v.trim().isEmpty() ? def : v;
    }

    private static List<String> splitNames(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        for (String s : text.split("[,，、;；]")) {
            String t = s.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    private String savedValue(Map<String, Object> saved, String key) {
        if (saved == null) return "";
        Object ans = saved.get("answer");
        if (!(ans instanceof Map<?, ?> m)) return "";
        Object v = m.get(key);
        return v == null ? "" : str(v);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("[SELF] 查询失败: {} | {}", sql, e.getMessage());
            return List.of();
        }
    }

    private String toJson(Object o) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, o);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private void writeJson(StringBuilder sb, Object o) {
        if (o == null) { sb.append("null"); return; }
        if (o instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                jsonStr(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (o instanceof Collection<?> c) {
            sb.append('[');
            boolean first = true;
            for (Object x : c) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, x);
            }
            sb.append(']');
        } else if (o instanceof Number || o instanceof Boolean) {
            sb.append(o);
        } else {
            jsonStr(sb, String.valueOf(o));
        }
    }

    private void jsonStr(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, LinkedHashMap.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private ResponseEntity<String> redirect(String url) {
        return ResponseEntity.status(HttpStatus.FOUND).header("Location", url).build();
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }

    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String nz(String v) {
        return v == null ? "" : v.trim();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static int intOf(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    private static BigDecimal bd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(String.valueOf(o).trim()); } catch (Exception e) { return BigDecimal.ZERO; }
    }
}
