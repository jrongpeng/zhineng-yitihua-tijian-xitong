package com.hms.admin.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 业务编号生成：单位 DW + 6 位、合同 HT + 年份后两位 + 4 位、单位套餐 DT + 6 位。
 *
 * <p>流水统一落在 sys_no_seq（rule_key 一行一规则），取号 = 插入或自增后回读，
 * 单实例内加锁串行，避免并发重号。</p>
 *
 * @author hms
 */
@Service
public class BizCodeService {

    private final JdbcTemplate jdbc;

    public BizCodeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 单位编号：DW + 6 位，如 DW162666。 */
    public String nextUnitCode() {
        return next("DW", "DW", 6);
    }

    /** 合同编号：HT + 年份后两位 + 4 位，如 HT260001；按年独立流水。 */
    public String nextContractNo() {
        String yy = new SimpleDateFormat("yy").format(new Date());
        return next("HT" + yy, "HT" + yy, 4);
    }

    /** 单位套餐编号：DT + 6 位，如 DT000001。 */
    public String nextUnitPackageCode() {
        return next("DT", "DT", 6);
    }

    /**
     * 样本条码 / 样本号：BC + yyMMdd + 样本类型 1 位 + 5 位流水，如 BC270101100001。
     *
     * <p>按「日 + 样本类型」独立流水，同一天不同类型不会互相占号；
     * 全大写字母与数字，Code39/Code128 均可直接打印识别。</p>
     */
    public String nextSampleBarcode(int sampleType) {
        String day = new SimpleDateFormat("yyMMdd").format(new Date());
        int type = sampleType <= 0 || sampleType > 9 ? 4 : sampleType;
        String key = "BC" + day + type;
        return next(key, key, 5);
    }

    /** 预览下一个合同编号（不占号），用于页面无合同时的占位显示。 */
    public String peekContractNo() {
        String yy = new SimpleDateFormat("yy").format(new Date());
        Long seq = jdbc.queryForObject("SELECT IFNULL(MAX(seq),0) FROM sys_no_seq WHERE rule_key=?", Long.class, "HT" + yy);
        long n = (seq == null ? 0 : seq) + 1;
        return "HT" + yy + String.format("%04d", n);
    }

    private synchronized String next(String ruleKey, String prefix, int width) {
        jdbc.update("INSERT INTO sys_no_seq(rule_key, seq) VALUES(?, 1) "
                + "ON DUPLICATE KEY UPDATE seq = seq + 1", ruleKey);
        Long seq = jdbc.queryForObject("SELECT seq FROM sys_no_seq WHERE rule_key=?", Long.class, ruleKey);
        long n = seq == null ? 1 : seq;
        return prefix + String.format("%0" + width + "d", n);
    }
}
