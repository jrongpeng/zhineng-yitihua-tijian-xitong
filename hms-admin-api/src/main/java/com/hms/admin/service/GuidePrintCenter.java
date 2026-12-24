package com.hms.admin.service;

import com.hms.service.v2.SysParamService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 体检中心抬头信息（全部来自系统参数中心，模板里不再硬编码）。
 *
 * <p>参数键：print.center.name / print.center.nameEn / print.center.addr / print.center.tel，
 * 以及导检单专用的 print.guide.tip（重要提示）、print.guide.qrcode（扫码查报告二维码图片）；
 * 在「系统设置 → V2.0 参数中心」修改后即时生效，导检单、行程单、核对单三类单据共用。</p>
 */
public record GuidePrintCenter(String name, String nameEn, String address, String phone,
                               String tip, String qrcode) {

    public static final String KEY_NAME = "print.center.name";
    public static final String KEY_NAME_EN = "print.center.nameEn";
    public static final String KEY_ADDR = "print.center.addr";
    public static final String KEY_TEL = "print.center.tel";
    public static final String KEY_TIP = SysParamService.KEY_GUIDE_TIP;
    public static final String KEY_QRCODE = SysParamService.KEY_GUIDE_QRCODE;

    public static GuidePrintCenter from(SysParamService params) {
        if (params == null) return of("阳光健康体检中心", "",
                "XX 市 XX 区 XX 路 88 号", "400-800-1200", "", "");
        long inst = SysParamService.DEFAULT_INSTITUTION_ID;
        return of(params.get(inst, KEY_NAME), params.get(inst, KEY_NAME_EN),
                params.get(inst, KEY_ADDR), params.get(inst, KEY_TEL),
                params.get(inst, KEY_TIP), params.get(inst, KEY_QRCODE));
    }

    private static GuidePrintCenter of(String name, String nameEn, String addr, String tel,
                                       String tip, String qr) {
        return new GuidePrintCenter(
                blank(name) ? "阳光健康体检中心" : name.trim(),
                // 英文名完全由参数决定，留空则抬头不打印英文行（不再回填演示用的 SUNSHINE…）
                blank(nameEn) ? "" : nameEn.trim(),
                blank(addr) ? "XX 市 XX 区 XX 路 88 号" : addr.trim(),
                blank(tel) ? "400-800-1200" : tel.trim(),
                // 重要提示留空时由各版式回落内置默认文案
                blank(tip) ? "" : tip.trim(),
                blank(qr) ? "" : qr.trim());
    }

    private static boolean blank(String v) {
        return v == null || v.trim().isEmpty();
    }

    /** 「重要提示」正文：参数优先，留空用调用方给的版式默认文案。 */
    public String tipOr(String fallback) {
        return blank(tip) ? fallback : tip;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("centerName", name);
        m.put("centerNameEn", nameEn);
        m.put("centerAddr", address);
        m.put("centerTel", phone);
        m.put("guideTip", tip);
        m.put("guideQrcode", qrcode);
        return m;
    }
}
