package com.hms.service.parse;

import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.OperatorType;
import com.hms.common.enums.ParseStatus;
import com.hms.common.enums.ResultType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ResultValueParser 单元测试，覆盖 20+ 用例。
 *
 * @author hms
 */
class ResultValueParserTest {

    private ResultValueParser parser;

    @BeforeEach
    void setUp() {
        parser = new ResultValueParser();
    }

    private ParseResult p(String raw) {
        return parser.parse(raw, "TEST_ITEM", ResultType.NUMERIC.getCode());
    }

    @Test @DisplayName("01 普通小数 5.6")
    void decimal() {
        ParseResult r = p("5.6");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertTrue(r.isNumeric());
        assertEquals(0, new BigDecimal("5.6").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("02 科学计数法 <1e+7")
    void scientificWithLt() {
        ParseResult r = p("<1e+7");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertEquals(OperatorType.LT, r.getOperatorType());
        assertEquals(0, new BigDecimal("10000000").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("03 中文≤0.5")
    void chineseLe() {
        ParseResult r = p("≤0.5");
        assertEquals(OperatorType.LE, r.getOperatorType());
        assertEquals(0, new BigDecimal("0.5").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("04 区间 1.2-3.4")
    void rangeDash() {
        ParseResult r = p("1.2-3.4");
        assertEquals(OperatorType.BETWEEN, r.getOperatorType());
        assertEquals(0, new BigDecimal("1.2").compareTo(r.getValueDecimal()));
        assertEquals(0, new BigDecimal("3.4").compareTo(r.getValueHigh()));
    }

    @Test @DisplayName("05 区间 1.2~3.4")
    void rangeTilde() {
        ParseResult r = p("1.2~3.4");
        assertEquals(OperatorType.BETWEEN, r.getOperatorType());
    }

    @Test @DisplayName("06 定性 阴性")
    void negative() {
        ParseResult r = p("阴性");
        assertEquals("阴性", r.getValueText());
        assertFalse(r.isNumeric());
        assertEquals(AbnormalFlag.NORMAL, r.getAbnormalFlag());
    }

    @Test @DisplayName("07 定性 阳性")
    void positive() {
        ParseResult r = p("阳性");
        assertEquals("阳性", r.getValueText());
        assertEquals(AbnormalFlag.POSITIVE, r.getAbnormalFlag());
    }

    @Test @DisplayName("08 定性 弱阳性 ±")
    void weakPositive() {
        assertEquals("弱阳性", p("±").getValueText());
        assertEquals("弱阳性", p("弱阳性").getValueText());
    }

    @Test @DisplayName("09 定性 +")
    void plus() {
        assertEquals("阳性", p("+").getValueText());
        assertEquals("阳性", p("++").getValueText());
        assertEquals("阳性", p("+++").getValueText());
    }

    @Test @DisplayName("10 定性 未见异常")
    void normalText() {
        assertEquals("阴性", p("未见异常").getValueText());
    }

    @Test @DisplayName("11 科学计数法 1.2E-3")
    void scientificSmall() {
        ParseResult r = p("1.2E-3");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertEquals(0, new BigDecimal("0.0012").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("12 全角＞100")
    void fullWidthGt() {
        ParseResult r = p("＞100");
        assertEquals(OperatorType.GT, r.getOperatorType());
        assertEquals(0, new BigDecimal("100").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("13 全角数字与空格")
    void fullWidthDigits() {
        ParseResult r = p("５．６");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertEquals(0, new BigDecimal("5.6").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("14 空值")
    void empty() {
        assertEquals(ParseStatus.FAIL, p("").getParseStatus());
        assertEquals(ParseStatus.FAIL, parser.parse(null, "X", 1).getParseStatus());
        assertEquals(ParseStatus.FAIL, p("   ").getParseStatus());
    }

    @Test @DisplayName("15 乱码降级不抛异常")
    void garbage() {
        ParseResult r = p("$%#@!");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertFalse(r.isNumeric());
    }

    @Test @DisplayName("16 大于等于 >=5.5")
    void ge() {
        ParseResult r = p(">=5.5");
        assertEquals(OperatorType.GE, r.getOperatorType());
        assertEquals(0, new BigDecimal("5.5").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("17 中文≥5.5")
    void chineseGe() {
        ParseResult r = p("≥5.5");
        assertEquals(OperatorType.GE, r.getOperatorType());
    }

    @Test @DisplayName("18 等于 =7.0")
    void eq() {
        ParseResult r = p("=7.0");
        assertEquals(OperatorType.EQ, r.getOperatorType());
        assertEquals(0, new BigDecimal("7.0").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("19 负数 -3.2")
    void negativeNumber() {
        ParseResult r = p("-3.2");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertEquals(0, new BigDecimal("-3.2").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("20 科学计数法带正号 +1e+7")
    void scientificPlus() {
        ParseResult r = p("+1e+7");
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertEquals(0, new BigDecimal("1e+7").compareTo(r.getValueDecimal()));
    }

    @Test @DisplayName("21 中文阴性英文negative")
    void englishNegative() {
        assertEquals("阴性", p("negative").getValueText());
        assertEquals("阳性", p("Positive").getValueText());
    }

    @Test @DisplayName("22 区间等号干扰 <=1-2 降级文本")
    void rangeWithCompare() {
        ParseResult r = p("<=1-2");
        // <= 后是 1-2，应解析为 BETWEEN，操作符被覆盖为 BETWEEN
        assertEquals(OperatorType.BETWEEN, r.getOperatorType());
    }

    @Test @DisplayName("23 全角区间 ～")
    void fullWidthRange() {
        ParseResult r = p("１～２");
        assertEquals(OperatorType.BETWEEN, r.getOperatorType());
    }

    @Test @DisplayName("24 文本类型结果")
    void textResult() {
        ParseResult r = parser.parse("未见明显异常", "IMG", ResultType.IMAGE.getCode());
        assertEquals(ParseStatus.SUCCESS, r.getParseStatus());
        assertFalse(r.isNumeric());
    }

    @Test @DisplayName("25 数值精度6位")
    void scale() {
        ParseResult r = p("1.23456789");
        assertEquals(6, r.getValueDecimal().scale());
    }
}
