package com.hms.service.v2;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * V2.0 系统参数中心。
 *
 * <p>按机构维度存放参数键值、类型、默认值、是否可覆盖、分组与说明；提供本地缓存，
 * 参数变更后主动失效并重新加载，保证「修改后缓存刷新」。七个内置参数（含导检单打印方式
 * print.guide.engine）与 sql/v2-upgrade.sql 中的初始数据一一对应。</p>
 *
 * <p>本期持久化由 v2-upgrade.sql 的 sys_param 表承载；服务层用「默认定义 + 机构覆盖 +
 * 本地缓存快照」实现，避免每个请求都查库，同时保留落到数据库的接口语义。</p>
 *
 * @author hms
 */
@Service
public class SysParamService {

    public static final String KEY_REGISTER_REQUIRED = "register.required.fields";
    public static final String KEY_TABLE_FILTER_REMEMBER = "table.filter.remember";
    public static final String KEY_MENU_COLLAPSE_PERSIST = "menu.collapse.persist";
    public static final String KEY_REPORT_PDF_MODE = "report.pdf.mode";
    public static final String KEY_PRINT_MODE = "print.mode";
    public static final String KEY_DISCOUNT_PERSONAL_MAX = "discount.personal.max";

    /** 导检单打印方式：JIMU 积木报表 / ITEXT iText PDF 模板 / HTML 前端本地模板。 */
    public static final String KEY_GUIDE_PRINT_ENGINE = "print.guide.engine";

    /** 导检单打印方式内置枚举与默认值。 */
    public static final List<String> GUIDE_PRINT_ENGINES = List.of("JIMU", "ITEXT", "HTML");
    public static final String DEFAULT_GUIDE_PRINT_ENGINE = "JIMU";

    /** 导检单版式：五套固定版式 + 单据设计页的自定义设计稿。 */
    public static final String KEY_GUIDE_LAYOUT = "print.guide.layout";
    public static final List<String> GUIDE_LAYOUTS = List.of("STD", "ZONE", "TIMELINE", "COMPACT", "CARD", "CUSTOM");
    public static final String DEFAULT_GUIDE_LAYOUT = "STD";

    /** 体检中心抬头信息：三类单据（导检单 / 行程单 / 核对单）统一读取。 */
    public static final String KEY_CENTER_NAME = "print.center.name";    public static final String KEY_CENTER_NAME_EN = "print.center.nameEn";
    public static final String KEY_CENTER_ADDR = "print.center.addr";
    public static final String KEY_CENTER_TEL = "print.center.tel";

    /**
     * 个人报告页脚标语（医院名称统一读体检中心名称 print.center.name，这里只留标语一个开关）。
     */
    public static final String KEY_REPORT_SLOGAN = "print.report.slogan";
    public static final String DEFAULT_REPORT_SLOGAN = "美好人生 健康相伴";

    /** 导检单「重要提示」：留空时各版式按内置默认文案输出。 */    public static final String KEY_GUIDE_TIP = "print.guide.tip";
    public static final String DEFAULT_GUIDE_TIP =
            "空腹项目（抽血、腹部彩超）请于 10:00 前完成，检查前禁食 8~12 小时；腹部彩超需憋尿，检查前 30 分钟饮水约 500ml；全部完成后将本单交回导检台。";

    /** 导检单页脚「扫码查报告」二维码图片：data URL(base64) / 图片文件路径 / http 地址；留空则按体检号自动生成。 */
    public static final String KEY_GUIDE_QRCODE = "print.guide.qrcode";
    public static final String DEFAULT_GUIDE_QRCODE = "";

    /** 出纸目的地：打印机名称（留空 = 虚拟打印机，把 PDF 落到 print.pdf.dir；DEFAULT = 系统默认打印机）。 */
    public static final String KEY_PRINT_PRINTER = "print.printer.name";
    /** 虚拟打印机落地目录：未配置打印机时，后端生成的 PDF 存到该目录。 */
    public static final String KEY_PRINT_PDF_DIR = "print.pdf.dir";
    public static final String DEFAULT_PRINT_PDF_DIR = "D:/hms-print";

    /** 关闭顶部标签页时是否弹窗确认（默认 false：直接关闭，不打断操作）。 */
    public static final String KEY_TAB_CLOSE_CONFIRM = "tab.close.confirm";
    public static final String DEFAULT_TAB_CLOSE_CONFIRM = "false";

    /** 智能客服悬浮球是否显示（默认 true；false 隐藏，可从参数中心再打开）。 */
    public static final String KEY_AI_FLOAT_SHOW = "ui.ai.float.show";
    public static final String DEFAULT_AI_FLOAT_SHOW = "true";

    /**
     * 结算与收费是否合并：BOTH 结算+收费（同一界面收款，结算表与收费表同时写）；
     * SEPARATE 结算收费分开（登记收费界面只做结算与开票，收费由收费台单独完成）。
     */
    public static final String KEY_SETTLE_CHARGE_MODE = "settle.charge.mode";
    public static final List<String> SETTLE_CHARGE_MODES = List.of("BOTH", "SEPARATE");
    public static final String DEFAULT_SETTLE_CHARGE_MODE = "BOTH";

    /** 电子签名/签章模式：GM 国密 / RSA / THIRD 第三方签章服务商。 */
    public static final String KEY_SIGN_MODE = "sign.mode";
    public static final String KEY_SIGN_PROVIDER = "sign.provider";
    public static final String KEY_SIGN_CERT_ALIAS = "sign.cert.alias";
    public static final String KEY_SIGN_KEYDIR = "sign.keydir";
    public static final String KEY_SIGN_KEYPASS = "sign.keypass";
    public static final List<String> SIGN_MODES = List.of("GM", "RSA", "THIRD");
    public static final String DEFAULT_SIGN_MODE = "RSA";

    /** C 端交付形态：MINIAPP 小程序 / MP_H5 公众号 H5 / H5 独立 H5。 */
    public static final String KEY_CEND_MODE = "c.end.mode";
    public static final String KEY_CEND_APPID = "c.end.appid";
    public static final String KEY_CEND_SECRET = "c.end.appsecret";
    /** 微信授权联调通道：1=允许用模拟 openid 跑通绑定链路（生产必须为 0）。 */
    public static final String KEY_CEND_DEV = "c.end.dev";
    public static final String KEY_CEND_BASE_URL = "c.end.base_url";
    public static final List<String> CEND_MODES = List.of("MINIAPP", "MP_H5", "H5");
    public static final String DEFAULT_CEND_MODE = "MP_H5";

    /** 默认机构 ID：与 V2Controller.DEFAULT_INST、sys_param.institution_id 默认值保持一致。 */
    public static final long DEFAULT_INSTITUTION_ID = 1000000000000000001L;

    /**
     * 医保结算（N5）：统筹比例、上传通道、个人自付是否默认走个人账户。
     *
     * <p>统筹比例是「纳入医保范围金额 × 该比例 = 统筹基金支付」的简化口径，真实报盘以
     * 当地医保接口回执为准；上传通道未配置（NONE）时接口一律返回未就绪，不假装成功。</p>
     */
    public static final String KEY_MEDICARE_FUND_RATIO = "medicare.fund.ratio";
    public static final String KEY_MEDICARE_ADAPTER = "medicare.adapter";
    public static final String KEY_MEDICARE_ACCOUNT_DEFAULT = "medicare.account.default";
    public static final List<String> MEDICARE_ADAPTERS = List.of("NONE", "MOCK", "HIS");
    public static final String DEFAULT_MEDICARE_ADAPTER = "NONE";

    /**
     * P2-4 演示页收敛：true 时菜单显示排版原型 / 3D 演示等非业务页，false 时整组隐藏并拦截直接访问。
     * 开发阶段默认 true 方便对比；对外交付包与生产发布前改成 false。
     */
    public static final String KEY_DEMO_VISIBLE = "demo.visible";

    /**
     * N6 满意度与投诉：评价渠道、低分自动转投诉阈值、评价链接有效期。
     */
    public static final String KEY_FEEDBACK_CHANNEL = "feedback.channel";
    public static final String KEY_FEEDBACK_LOW_THRESHOLD = "feedback.low.threshold";
    public static final String KEY_FEEDBACK_EXPIRE_DAYS = "feedback.expire.days";
    public static final List<String> FEEDBACK_CHANNELS = List.of("QR", "SMS", "SELF", "PUBLIC");
    /** N7 套餐改价是否需要审批。 */
    public static final String KEY_PKG_PRICE_AUDIT = "pkg.price.audit";
    /** N10 备份与归档相关参数。 */
    public static final String KEY_BACKUP_DIR = "backup.dir";
    public static final String KEY_BACKUP_KEEP_DAYS = "backup.keep.days";
    public static final String KEY_BACKUP_MYSQLDUMP = "backup.mysqldump";
    /** N8 C 端闭环：预约与报告解读开关。 */
    public static final String KEY_CEND_APPOINT_ENABLED = "c.appoint.enabled";
    public static final String KEY_CEND_APPOINT_DAYS = "c.appoint.days";
    public static final String KEY_CEND_INTERPRET_ENABLED = "c.interpret.enabled";
    /** N9+ C 端增强：问卷推荐套餐、电子会员卡、检前须知。 */
    public static final String KEY_CEND_RECOMMEND_ENABLED = "c.recommend.enabled";
    public static final String KEY_CEND_MEMBER_ENABLED = "c.member.enabled";
    public static final String KEY_CEND_PRECHECK_TIPS = "c.precheck.tips";

    /** 参数定义：名称、类型、默认值、分组、说明、是否可覆盖、合法枚举值。 */
    public record ParamDef(String name, String type, String defaultValue,
                           String group, String remark, boolean overridable, List<String> allowed) {
    }

    private static final Map<String, ParamDef> DEFS = new LinkedHashMap<>();

    static {
        DEFS.put(KEY_REGISTER_REQUIRED, new ParamDef("现场登记必填字段集合", "json",
                "name,idCard,phone,gender,birthday", "register",
                "逗号分隔的字段编码（人员登记表单 31 项，见 /admin/v2/visit/required-fields），登记页动态渲染星号与校验规则", true, null));
        DEFS.put(KEY_TABLE_FILTER_REMEMBER, new ParamDef("列表筛选条件是否记忆", "bool",
                "true", "table", "开启时刷新与重新进入页面保留列头筛选条件", true, List.of("true", "false")));
        DEFS.put(KEY_MENU_COLLAPSE_PERSIST, new ParamDef("菜单折叠记忆策略", "enum",
                "local", "menu", "local 浏览器本地 / account 账号存储", true, List.of("local", "account")));
        DEFS.put(KEY_REPORT_PDF_MODE, new ParamDef("报告下载模式", "enum",
                "online", "report", "online 实时生成 / pre 预生成", true, List.of("online", "pre")));
        DEFS.put(KEY_PRINT_MODE, new ParamDef("自助机打印模式", "enum",
                "local", "kiosk", "local 前端打印 / server 后端下发", true, List.of("local", "server")));
        DEFS.put(KEY_DISCOUNT_PERSONAL_MAX, new ParamDef("个人最大折扣率默认值(%)", "number",
                "85.00", "settle", "实际折扣超过该值时生成折扣审批单", true, null));
        DEFS.put(KEY_GUIDE_PRINT_ENGINE, new ParamDef("导检单打印方式", "enum",
                DEFAULT_GUIDE_PRINT_ENGINE, "print",
                "JIMU 积木报表 / ITEXT 后端 iText PDF 模板 / HTML 前端本地模板；登记管理、现场登记的导检单打印与预览均按该参数选择出单通道",
                true, GUIDE_PRINT_ENGINES));
        DEFS.put(KEY_GUIDE_LAYOUT, new ParamDef("导检单版式", "enum",
                DEFAULT_GUIDE_LAYOUT, "print",
                "STD 标准表格 / ZONE 分区勾选 / TIMELINE 时段行程 / COMPACT 双栏紧凑 / CARD 卡片清单 / CUSTOM 单据设计页自定义稿；iText 与 HTML 两个通道均按该版式出单",
                true, GUIDE_LAYOUTS));
        DEFS.put(KEY_CENTER_NAME, new ParamDef("体检中心名称", "string",
                "阳光健康体检中心", "print",
                "导检单、行程单、核对单抬头与页脚统一读取该名称，修改后立即生效", true, null));
        DEFS.put(KEY_CENTER_NAME_EN, new ParamDef("体检中心英文名", "string",
                "", "print",
                "打印在中文名称下方的英文副标题，留空则不打印该行；导检单、行程单、核对单与积木报表模板共用", true, null));
        DEFS.put(KEY_CENTER_ADDR, new ParamDef("体检中心地址", "string",
                "XX 市 XX 区 XX 路 88 号", "print",
                "导检单页脚「地址」栏", true, null));
        DEFS.put(KEY_CENTER_TEL, new ParamDef("体检中心咨询电话", "string",
                "400-800-1200", "print",
                "导检单、行程单、核对单页脚「咨询电话」栏统一读取该号码，修改后立即生效", true, null));
        DEFS.put(KEY_GUIDE_TIP, new ParamDef("导检单重要提示", "string",
                DEFAULT_GUIDE_TIP, "print",
                "导检单项目区上方的「重要提示」整段文案，五套版式共用；留空则按版式内置默认提示输出", true, null));
        DEFS.put(KEY_GUIDE_QRCODE, new ParamDef("导检单报告二维码图片", "string",
                DEFAULT_GUIDE_QRCODE, "print",
                "导检单页脚「扫码查报告」二维码：在参数中心上传图片即保存为 base64 data URL（也可填图片文件路径或 http 地址）；留空则按体检号自动生成二维码", true, null));
        DEFS.put(KEY_REPORT_SLOGAN, new ParamDef("个人报告页脚标语", "string",
                DEFAULT_REPORT_SLOGAN, "print",
                "「个人报告-榆中版」版式页脚青色条左侧标语，默认「美好人生 健康相伴」", true, null));
        DEFS.put(KEY_PRINT_PRINTER, new ParamDef("出纸打印机名称", "string",
                "", "print",
                "填写本机打印机名称即真实送该打印机出纸（DEFAULT=系统默认打印机）；留空走虚拟打印机，后端把 PDF 存到「虚拟打印目录」并返回文件路径",
                true, null));
        DEFS.put(KEY_PRINT_PDF_DIR, new ParamDef("虚拟打印目录（PDF 落地）", "string",
                DEFAULT_PRINT_PDF_DIR, "print",
                "未配置打印机时，导检单/条码单/检查单/申请单的 PDF 按「单据-体检号-时间.pdf」存到该目录，前端提示里显示完整路径",
                true, null));
        DEFS.put(KEY_TAB_CLOSE_CONFIRM, new ParamDef("关闭标签页是否提示", "bool",
                DEFAULT_TAB_CLOSE_CONFIRM, "ui",
                "false 点关闭按钮直接关掉标签（默认）；true 每次关闭前弹窗确认。未保存数据提醒不受该参数影响，始终提示",
                true, List.of("true", "false")));
        DEFS.put(KEY_AI_FLOAT_SHOW, new ParamDef("智能客服悬浮球显示", "bool",
                DEFAULT_AI_FLOAT_SHOW, "ui",
                "true 右下角显示智能客服悬浮球（可拖动到任意位置、双击复位）；false 隐藏悬浮球，需要时把该参数改回 true 即恢复",
                true, List.of("true", "false")));
        DEFS.put(KEY_SETTLE_CHARGE_MODE, new ParamDef("结算与收费模式", "enum",
                DEFAULT_SETTLE_CHARGE_MODE, "settle",
                "BOTH 结算+收费：登记收费界面显示收费方式，点「收费」同时写结算表(exam_settlement)与收费表(pe_payment)；"
                        + "SEPARATE 结算收费分开：该界面只显示结算信息与开票信息，收费由收费台单独完成",
                true, SETTLE_CHARGE_MODES));
        DEFS.put(KEY_SIGN_MODE, new ParamDef("电子签名/签章模式", "enum",
                DEFAULT_SIGN_MODE, "sign",
                "GM 国密（SM2/SM3，自签或 CA 证书）；RSA RSA-2048 + SHA-256；THIRD 第三方签章服务商"
                        + "（配合 sign.provider 与 sign.cert.alias 使用）",
                true, SIGN_MODES));
        DEFS.put(KEY_SIGN_PROVIDER, new ParamDef("第三方签章服务商", "string",
                "", "sign", "sign.mode=THIRD 时生效：服务商名称或接口标识（如 e签宝、法大大），留空表示未接入", true, null));
        DEFS.put(KEY_SIGN_CERT_ALIAS, new ParamDef("签名证书别名", "string",
                "", "sign", "国密/RSA 证书在密钥库（KeyStore）中的别名；第三方签章可留空", true, null));
        DEFS.put(KEY_SIGN_KEYDIR, new ParamDef("签名密钥目录", "string",
                "D:/DownLoad/hms-keys", "sign",
                "GM/RSA 自签密钥对的落盘目录（首次签名时自动生成 rsa-*、sm2-* 文件）", true, null));
        DEFS.put(KEY_SIGN_KEYPASS, new ParamDef("密钥库口令", "string",
                "", "sign", "预留：接入 PKCS#12 证书库时使用；留空表示使用本地自签密钥", true, null));
        DEFS.put(KEY_CEND_MODE, new ParamDef("C 端交付形态", "enum",
                DEFAULT_CEND_MODE, "cend",
                "MINIAPP 微信小程序；MP_H5 公众号 H5；H5 独立 H5（扫码或短信链接进入，无需关注）",
                true, CEND_MODES));
        DEFS.put(KEY_CEND_APPID, new ParamDef("小程序/公众号 AppID", "string",
                "", "cend", "MINIAPP（小程序）或 MP_H5（公众号）时必填；测试号 AppID 也可用于联调", true, null));
        DEFS.put(KEY_CEND_SECRET, new ParamDef("AppSecret", "string",
                "", "cend", "与 AppID 配对的密钥，仅服务端使用；公众号网页授权与小程序 code2Session 都需要", true, null));
        DEFS.put(KEY_CEND_DEV, new ParamDef("微信授权联调通道", "enum",
                "0", "cend", "1=允许模拟 openid 跑通绑定链路，仅用于本地联调；生产环境必须为 0", true, List.of("0", "1")));
        DEFS.put(KEY_CEND_BASE_URL, new ParamDef("C 端对外地址", "string",
                "", "cend", "公众号 H5 / 独立 H5 的对外访问域名，短信与报告二维码按此拼接链接", true, null));
        DEFS.put(KEY_MEDICARE_FUND_RATIO, new ParamDef("医保统筹比例(%)", "number",
                "70", "medicare", "「纳入医保范围金额 × 该比例」作为统筹基金支付；剩余部分计个人自付，真实金额以医保回执为准", true, null));
        DEFS.put(KEY_MEDICARE_ADAPTER, new ParamDef("医保上传通道", "enum",
                DEFAULT_MEDICARE_ADAPTER, "medicare",
                "NONE 未配置（上传动作返回未就绪，只落本地台账）；MOCK 模拟通道（回执号本地生成，用于演示与回归）；HIS 对接医院 HIS/医保前置机",
                true, MEDICARE_ADAPTERS));
        DEFS.put(KEY_MEDICARE_ACCOUNT_DEFAULT, new ParamDef("个人自付默认走个人账户", "bool",
                "false", "medicare", "开启后新建医保结算单时个人自付部分默认记个人账户支付，现金为 0；关闭则默认现金支付，可逐单改", true, List.of("true", "false")));
        DEFS.put(KEY_DEMO_VISIBLE, new ParamDef("演示/原型页可见", "bool",
                "true", "system",
                "true 时菜单显示排版原型、3D 演示等页面；对外交付或生产发布前设为 false（菜单隐藏，直接访问会被拦回首页）",
                true, List.of("true", "false")));
        DEFS.put(KEY_FEEDBACK_CHANNEL, new ParamDef("满意度评价渠道", "enum",
                "QR", "feedback",
                "QR 院内扫码（默认，不依赖外部通道）；SMS 短信链接；SELF 自助机；PUBLIC 公众号模板消息 —— 后三者需要对应通道已接通",
                true, FEEDBACK_CHANNELS));
        DEFS.put(KEY_FEEDBACK_LOW_THRESHOLD, new ParamDef("低分自动转投诉阈值", "number",
                "2", "feedback", "评分 ≤ 该值（1~5 分制）时自动生成投诉工单，交由客服跟进", true, null));
        DEFS.put(KEY_FEEDBACK_EXPIRE_DAYS, new ParamDef("评价链接有效期(天)", "number",
                "7", "feedback", "发起评价后超过该天数未提交则置为已过期，避免陈旧链接被误评", true, null));
        DEFS.put(KEY_PKG_PRICE_AUDIT, new ParamDef("套餐改价需审批", "bool",
                "true", "package", "true 时改价先生成审批单，通过后才写回套餐价；false 时直接生效但仍生成版本快照", true, null));
        DEFS.put(KEY_BACKUP_DIR, new ParamDef("备份与归档目录", "string",
                "D:/DownLoad/hms-backup", "backup", "mysqldump 文件与归档 CSV 落地目录，请保证磁盘空间与备份盘可写", true, null));
        DEFS.put(KEY_BACKUP_KEEP_DAYS, new ParamDef("备份保留天数", "number",
                "30", "backup", "超过该天数的备份文件会被「清理过期备份」删除；设为 0 或非法值按 30 天处理", true, null));
        DEFS.put(KEY_BACKUP_MYSQLDUMP, new ParamDef("mysqldump 路径", "string",
                "mysqldump", "backup", "服务器上 mysqldump 可执行文件路径；只写命令名则走 PATH", true, null));
        DEFS.put(KEY_CEND_APPOINT_ENABLED, new ParamDef("C 端是否开放预约", "bool",
                "true", "cend", "true 时受检者可在 C 端（小程序/公众号 H5/独立 H5）选套餐与号源自助预约；false 时只保留报告查询与解读", true, List.of("true", "false")));
        DEFS.put(KEY_CEND_APPOINT_DAYS, new ParamDef("C 端可预约天数", "number",
                "14", "cend", "C 端可约日历展望的天数（1~60），超出范围按 14 天处理", true, null));
        DEFS.put(KEY_CEND_INTERPRET_ENABLED, new ParamDef("C 端是否开放报告解读", "bool",
                "true", "cend", "true 时受检者可在 C 端提交报告解读问题，由医生在「报告解读」页面答复；false 时入口关闭", true, List.of("true", "false")));
        DEFS.put(KEY_CEND_RECOMMEND_ENABLED, new ParamDef("C 端是否开放问卷推荐套餐", "bool",
                "true", "cend", "true 时 C 端「帮我选套餐」按 5 题问卷给推荐结果（性别/类别/价格/项目关键词加权）；false 时入口隐藏，只保留直接选套餐", true, List.of("true", "false")));
        DEFS.put(KEY_CEND_MEMBER_ENABLED, new ParamDef("C 端电子会员卡", "bool",
                "true", "cend", "true 时 C 端展示电子会员卡：会员号、等级（累计 1000/3000/8000 分升黄金/铂金/钻石）、积分与明细、权益、Code128 核销码；false 时整块隐藏", true, List.of("true", "false")));
        DEFS.put(KEY_CEND_PRECHECK_TIPS, new ParamDef("C 端检前须知文案", "string",
                "体检前一天清淡饮食、勿饮酒，晚 10 点后禁食；体检当天空腹（可少量饮水），携带身份证，避免剧烈运动与情绪激动；长期服药者请正常服药并主动告知医生。",
                "cend", "C 端「检前须知」标题下的整段说明，改参数立即生效；留空则回落到内置默认文案（固定的 6 条注意事项始终展示）", true, null));
    }

    /** 是否为已知参数键（持久化装载时用于过滤脏键）。 */
    public boolean knows(String key) {
        return DEFS.containsKey(key);
    }

    /** 机构维度覆盖值：institutionId -&gt; (key -&gt; value)。 */
    private final ConcurrentHashMap<Long, ConcurrentHashMap<String, String>> overrides = new ConcurrentHashMap<>();
    /** 本地缓存快照：institutionId -&gt; (key -&gt; value)，save 后失效。 */
    private final ConcurrentHashMap<Long, ConcurrentHashMap<String, String>> cache = new ConcurrentHashMap<>();

    /**
     * 读取参数值（优先机构覆盖，其次全局覆盖，最后内置默认值）。
     *
     * @param institutionId 机构ID，0 表示全局
     * @param key           参数键
     * @return 参数值；未知键返回 null
     */
    public String get(Long institutionId, String key) {
        ParamDef def = DEFS.get(key);
        if (def == null) return null;
        ConcurrentHashMap<String, String> snapshot = cache.computeIfAbsent(
                norm(institutionId), id -> load(id));
        return snapshot.getOrDefault(key, def.defaultValue());
    }

    /**
     * 读取布尔参数。
     */
    public boolean getBool(Long institutionId, String key) {
        return "true".equalsIgnoreCase(get(institutionId, key));
    }

    /**
     * 读取数字参数。
     */
    public BigDecimal getDecimal(Long institutionId, String key) {
        String v = get(institutionId, key);
        try {
            return v == null ? BigDecimal.ZERO : new BigDecimal(v);
        } catch (NumberFormatException e) {
            return new BigDecimal(DEFS.get(key).defaultValue());
        }
    }

    /**
     * 列出租机构可见的全部参数（含值与元信息）。
     */
    public List<Map<String, Object>> list(Long institutionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        DEFS.forEach((key, def) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("paramKey", key);
            m.put("paramName", def.name());
            m.put("paramType", def.type());
            m.put("paramValue", get(institutionId, key));
            m.put("defaultValue", def.defaultValue());
            m.put("overridable", def.overridable());
            m.put("groupCode", def.group());
            m.put("remark", def.remark());
            out.add(m);
        });
        return out;
    }

    /**
     * 修改参数并刷新本地缓存。
     *
     * @return true 成功；false 表示参数不存在、不可覆盖或值非法
     */
    public boolean save(Long institutionId, String key, String value) {
        ParamDef def = DEFS.get(key);
        if (def == null || !def.overridable() || value == null) return false;
        if (!valid(def, value)) return false;
        overrides.computeIfAbsent(norm(institutionId), id -> new ConcurrentHashMap<>()).put(key, value);
        refresh(institutionId);
        return true;
    }

    /**
     * 主动刷新缓存（参数变更后调用；也可由后台「刷新参数」按钮触发）。
     */
    public void refresh(Long institutionId) {
        long id = norm(institutionId);
        cache.remove(id);
        cache.computeIfAbsent(id, this::load);
    }

    /**
     * 刷新全部机构缓存。
     */
    public void refreshAll() {
        cache.clear();
    }

    /**
     * 现场登记必填字段集合，读取 register.required.fields。
     */
    public List<String> requiredFields(Long institutionId) {
        return V2RuleService.parseRequired(get(institutionId, KEY_REGISTER_REQUIRED));
    }

    private ConcurrentHashMap<String, String> load(long institutionId) {
        ConcurrentHashMap<String, String> m = new ConcurrentHashMap<>();
        DEFS.forEach((k, def) -> m.put(k, def.defaultValue()));
        // 全局覆盖（institutionId=0）先铺底，机构覆盖再叠加
        if (institutionId != 0) {
            applyOverrides(m, overrides.get(0L));
        }
        applyOverrides(m, overrides.get(institutionId));
        return m;
    }

    private void applyOverrides(Map<String, String> target, Map<String, String> src) {
        if (src != null) src.forEach((k, v) -> {
            if (DEFS.containsKey(k)) target.put(k, v);
        });
    }

    private boolean valid(ParamDef def, String value) {
        if (def.allowed() != null && !def.allowed().contains(value)) return false;
        if ("bool".equals(def.type)) return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
        if ("number".equals(def.type)) {
            try {
                BigDecimal v = new BigDecimal(value);
                return v.compareTo(BigDecimal.ZERO) >= 0 && v.compareTo(new BigDecimal("100")) <= 0;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private long norm(Long id) {
        return id == null ? 0L : id;
    }
}
