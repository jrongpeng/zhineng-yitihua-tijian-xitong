package com.hms.service.parse;

import com.hms.common.Constants;
import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.OperatorType;
import com.hms.common.enums.ParseStatus;
import com.hms.common.enums.ResultType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 检验结果值解析器（系统最关键组件）。
 * 流程：归一化（去空格/全角转半角/中文符号转英文）→ 操作符识别 → 科学计数法 →
 * 定性值识别 → 失败降级（parseStatus=2，保留 rawText，不抛异常不阻塞）。
 * 所有数值用 BigDecimal(String) 构造，禁止 Double。
 *
 * @author hms
 */
@Slf4j
@Component
public class ResultValueParser {

    /** 科学计数法：支持 1e+7 / 1.2E-3 */
    private static final Pattern SCIENTIFIC = Pattern.compile("^[+-]?\\d+(\\.\\d+)?[eE][+-]?\\d+$");
    /** 普通小数/整数 */
    private static final Pattern NUMBER = Pattern.compile("^[+-]?\\d+(\\.\\d+)?$");
    /** 区间：a-b / a~b / a～b / a—b */
    private static final Pattern RANGE = Pattern.compile(
            "^([+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\s*[-~～—]\\s*([+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)$");

    /**
     * 解析原始结果文本。
     *
     * @param rawText   原始文本，可为空
     * @param itemCode  项目编码（用于后续扩展项目特定规则）
     * @param resultType 结果类型：1数值 2定性 3文本 4影像所见
     * @return 解析结果，永不返回 null、永不抛异常
     */
    public ParseResult parse(String rawText, String itemCode, int resultType) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return fail("空值");
        }
        String normalized = normalize(rawText);
        if (normalized.isEmpty()) {
            return fail("空值");
        }

        // 定性值优先识别
        String qualitative = parseQualitative(normalized);
        if (qualitative != null) {
            return ParseResult.builder()
                    .parseStatus(ParseStatus.SUCCESS)
                    .operatorType(OperatorType.EQ)
                    .valueText(qualitative)
                    .numeric(false)
                    .abnormalFlag("阳性".equals(qualitative) || "弱阳性".equals(qualitative)
                            ? AbnormalFlag.POSITIVE : AbnormalFlag.NORMAL)
                    .build();
        }

        // 无异常描述的文本结果
        if (resultType == ResultType.TEXT.getCode() || resultType == ResultType.IMAGE.getCode()) {
            if (isNormalText(normalized)) {
                return ParseResult.builder()
                        .parseStatus(ParseStatus.SUCCESS)
                        .operatorType(OperatorType.NONE)
                        .valueText(normalized)
                        .numeric(false)
                        .abnormalFlag(AbnormalFlag.NORMAL)
                        .build();
            }
            return ParseResult.builder()
                    .parseStatus(ParseStatus.SUCCESS)
                    .operatorType(OperatorType.NONE)
                    .valueText(normalized)
                    .numeric(false)
                    .abnormalFlag(AbnormalFlag.NORMAL)
                    .build();
        }

        // 操作符识别
        OperatorType op = OperatorType.NONE;
        String valuePart = normalized;
        if (normalized.startsWith("<=") || normalized.startsWith("≤")) {
            op = OperatorType.LE;
            valuePart = normalized.startsWith("<=") ? normalized.substring(2) : normalized.substring(1);
        } else if (normalized.startsWith(">=") || normalized.startsWith("≥")) {
            op = OperatorType.GE;
            valuePart = normalized.startsWith(">=") ? normalized.substring(2) : normalized.substring(1);
        } else if (normalized.startsWith("<")) {
            op = OperatorType.LT;
            valuePart = normalized.substring(1);
        } else if (normalized.startsWith(">")) {
            op = OperatorType.GT;
            valuePart = normalized.substring(1);
        } else if (normalized.startsWith("=")) {
            op = OperatorType.EQ;
            valuePart = normalized.substring(1);
        }
        valuePart = valuePart.trim();

        // 区间识别
        Matcher rangeMatcher = RANGE.matcher(valuePart);
        if (rangeMatcher.matches()) {
            try {
                BigDecimal low = new BigDecimal(rangeMatcher.group(1));
                BigDecimal high = new BigDecimal(rangeMatcher.group(2));
                return ParseResult.builder()
                        .parseStatus(ParseStatus.SUCCESS)
                        .operatorType(OperatorType.BETWEEN)
                        .valueDecimal(low.setScale(6, RoundingMode.HALF_UP))
                        .valueHigh(high.setScale(6, RoundingMode.HALF_UP))
                        .numeric(true)
                        .abnormalFlag(AbnormalFlag.NORMAL)
                        .build();
            } catch (NumberFormatException e) {
                return fail("区间格式非法");
            }
        }

        // 数值识别（含科学计数法）
        if (SCIENTIFIC.matcher(valuePart).matches() || NUMBER.matcher(valuePart).matches()) {
            try {
                BigDecimal value = new BigDecimal(valuePart).setScale(6, RoundingMode.HALF_UP);
                return ParseResult.builder()
                        .parseStatus(ParseStatus.SUCCESS)
                        .operatorType(op == OperatorType.NONE ? OperatorType.NONE : op)
                        .valueDecimal(value)
                        .numeric(true)
                        .abnormalFlag(AbnormalFlag.NORMAL)
                        .build();
            } catch (NumberFormatException e) {
                return fail("数值格式非法");
            }
        }

        // 其他文本：解析成功但按文本处理，不参与数值规则
        return ParseResult.builder()
                .parseStatus(ParseStatus.SUCCESS)
                .operatorType(OperatorType.NONE)
                .valueText(normalized)
                .numeric(false)
                .abnormalFlag(AbnormalFlag.NORMAL)
                .build();
    }

    /**
     * 归一化：去空格、全角转半角、中文符号转英文。
     *
     * @param text 原始文本
     * @return 归一化文本
     */
    String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.trim().toCharArray()) {
            // 全角 ASCII 转半角
            if (c >= 0xFF01 && c <= 0xFF5E) {
                sb.append((char) (c - 0xFEE0));
            } else if (c == 0x3000) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().replace("＜", "<").replace("＞", ">")
                .replace("＝", "=").replace("≤", "<=").replace("≥", ">=")
                .replace("～", "~").replace("—", "-")
                .replaceAll("\\s+", "");
    }

    /**
     * 识别定性值：阴性/阳性/弱阳性/±/+/++/+++/未见异常。
     *
     * @param text 归一化文本
     * @return 标准定性值，非定性返回 null
     */
    private String parseQualitative(String text) {
        if ("阴性".equals(text) || "-".equals(text) || "negative".equalsIgnoreCase(text)) {
            return "阴性";
        }
        if ("阳性".equals(text) || "positive".equalsIgnoreCase(text)) {
            return "阳性";
        }
        if ("弱阳性".equals(text) || "±".equals(text) || "+-".equals(text)) {
            return "弱阳性";
        }
        if ("+".equals(text)) {
            return "阳性";
        }
        if ("++".equals(text) || "+++".equals(text) || "++++".equals(text)) {
            return "阳性";
        }
        if ("未见异常".equals(text) || "正常".equals(text) || "未见明显异常".equals(text)) {
            return "阴性";
        }
        return null;
    }

    /**
     * 判定是否为正常描述文本。
     */
    private boolean isNormalText(String text) {
        return text.contains("正常") || text.contains("未见") || text.contains("无异常");
    }

    /**
     * 构造解析失败结果（降级：不抛异常、不阻塞）。
     */
    private ParseResult fail(String reason) {
        return ParseResult.builder()
                .parseStatus(ParseStatus.FAIL)
                .operatorType(OperatorType.NONE)
                .numeric(false)
                .abnormalFlag(AbnormalFlag.NORMAL)
                .failReason(reason)
                .build();
    }
}
