package com.hms.service.v2;

import org.springframework.stereotype.Service;

import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 电子发票适配层（P0-2）。
 *
 * <p>发票是唯一强依赖外部资质的一环：税局授权服务商（诺诺 / 航信 / 百望）的采购与审核周期常在 2–4 周。
 * 为了不让「采购没下来」卡住整个收费闭环，这里把开票动作收敛成一个可插拔网关：
 * 收费台、发票台账、红冲、日结全部走同一套表和接口，只有 {@link #issue} / {@link #red} 的实现随
 * provider 切换。等拿到服务商账号后，只需在 {@code issueThirdParty} 里补一次 HTTP 调用与签名，
 * 上层代码与表结构都不用动。</p>
 *
 * <p>当前内置两种可立即使用的实现：
 * <ul>
 *   <li>{@code LOCAL}：本系统自编号（P+日期+序号），仅作台账登记，适用于还没接税控的过渡期；</li>
 *   <li>{@code MANUAL}：人工在税控盘/POS 上开好后回录票号，账实最稳，适合门诊量不大的场景。</li>
 * </ul>
 * 三方 provider 目前返回「未接入」，避免让人误以为已经开出真发票。</p>
 */
@Service
public class InvoiceGateway {

    /** 本系统自编号（过渡期台账） */
    public static final String P_LOCAL = "LOCAL";
    /** 手工录入票号（税控盘/大厅代开） */
    public static final String P_MANUAL = "MANUAL";
    /** 诺诺发票 */
    public static final String P_NUONUO = "NUONUO";
    /** 航信（诺税通） */
    public static final String P_AISINO = "AISINO";
    /** 百望云 */
    public static final String P_BAIWANG = "BAIWANG";

    public static final List<String> PROVIDERS = List.of(P_LOCAL, P_MANUAL, P_NUONUO, P_AISINO, P_BAIWANG);

    /** provider 下拉：label 直接说明「能不能用」，避免运维选到未开通的通道。 */
    public List<Map<String, Object>> providerOptions() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(option(P_LOCAL, "本地台账编号（未接税控，过渡期用）", true));
        list.add(option(P_MANUAL, "手工回录票号（税控盘已开、系统只记账）", true));
        list.add(option(P_NUONUO, "诺诺发票（需税局授权 + 服务商开通）", false));
        list.add(option(P_AISINO, "航信诺税通（需税局授权 + 服务商开通）", false));
        list.add(option(P_BAIWANG, "百望云（需税局授权 + 服务商开通）", false));
        return list;
    }

    private Map<String, Object> option(String value, String label, boolean ready) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", value);
        m.put("label", label);
        m.put("ready", ready);
        return m;
    }

    /**
     * 开票。
     *
     * @param provider 通道，见 {@link #PROVIDERS}
     * @param req      invoiceNo / invoiceCode / buyerTitle / buyerTaxNo / amount / remark
     * @param seq      当日开票序号（由调用方按库内当日已开张数给出，保证票号不跳不重）
     * @return ok=true 时带 invoiceNo / invoiceCode / invoiceDate / provider / pdfUrl
     */
    public Map<String, Object> issue(String provider, Map<String, Object> req, int seq) {
        String p = provider == null || provider.isBlank() ? P_LOCAL : provider.trim().toUpperCase();
        String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", p);
        switch (p) {
            case P_LOCAL: {
                out.put("ok", true);
                out.put("invoiceNo", "P" + day + String.format("%06d", Math.max(seq, 1)));
                out.put("invoiceCode", "LOCAL-ETICKET");
                out.put("invoiceDate", new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
                out.put("pdfUrl", "");
                out.put("message", "已按本地台账编号登记（未接税控，不具备报销效力）");
                return out;
            }
            case P_MANUAL: {
                String no = str(req.get("invoiceNo"));
                if (no.isEmpty()) {
                    out.put("ok", false);
                    out.put("message", "手工回录模式必须填写税控盘上开出的发票号码");
                    return out;
                }
                out.put("ok", true);
                out.put("invoiceNo", no);
                out.put("invoiceCode", str(req.get("invoiceCode")).isEmpty() ? "MANUAL" : str(req.get("invoiceCode")));
                out.put("invoiceDate", new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
                out.put("pdfUrl", "");
                out.put("message", "已登记手工票号，请核对票面金额与系统金额一致");
                return out;
            }
            default: {
                Map<String, Object> third = issueThirdParty(p, req);
                out.putAll(third);
                out.put("provider", p);
                return out;
            }
        }
    }

    /**
     * 红冲（红字发票）。
     *
     * @param provider   开票通道
     * @param invoiceNo  原蓝票号码
     * @param reason     红冲原因
     * @param seq        当日红冲序号
     */
    public Map<String, Object> red(String provider, String invoiceNo, String reason, int seq) {
        String p = provider == null || provider.isBlank() ? P_LOCAL : provider.trim().toUpperCase();
        String day = new SimpleDateFormat("yyyyMMdd").format(new Date());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", p);
        if (P_NUONUO.equals(p) || P_AISINO.equals(p) || P_BAIWANG.equals(p)) {
            out.put("ok", false);
            out.put("message", "红冲需要服务商接口支持，当前通道未接入；可先切到手工回录模式登记红票号");
            return out;
        }
        out.put("ok", true);
        out.put("redInvoiceNo", "H" + day + String.format("%06d", Math.max(seq, 1)));
        out.put("message", "红冲已登记，原票 " + str(invoiceNo) + " 作废（原因：" + str(reason) + "）");
        return out;
    }

    /**
     * 三方服务商开票占位实现。
     *
     * <p>接入时只需在这里按服务商 SDK / HTTP 契约发一次请求，把返回的票号、发票代码、PDF 地址塞回 out，
     * 其它表与接口保持不动。此处刻意返回未接入，避免任何「看起来开成功了」的假象。</p>
     */
    private Map<String, Object> issueThirdParty(String provider, Map<String, Object> req) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("message", "通道 " + provider + " 尚未接入：需先完成税局授权与服务商开通（诺诺/航信/百望），"
                + "开通后在 InvoiceGateway.issueThirdParty 里补实现即可，收费与台账链路无需改动");
        return out;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
