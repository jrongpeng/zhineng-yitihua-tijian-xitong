package com.hms.admin.controller;

import com.hms.admin.service.DiagnosisConditionAutoService;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 诊断管理：每行诊断的判断条件子表格，以及按条件自动匹配诊断。
 * 条件示例：字段=血红蛋白，运算符&lt;，阈值=110，逻辑=AND；满足后自动跳出对应诊断。
 * 运算符补充：ABNORMAL（该项目结果异常即命中，判定依据为参考区间/阳性标记）、contains、regex、notcontains。
 */
@RestController
@RequestMapping("/admin/v2/md/diagnosis")
@Tag(name = "诊断判断条件", description = "诊断条件维护与自动匹配")
public class DiagnosisConditionController {

    private final JdbcTemplate jdbc;
    private final DiagnosisConditionAutoService autoService;

    public DiagnosisConditionController(JdbcTemplate jdbc, DiagnosisConditionAutoService autoService) {
        this.jdbc = jdbc;
        this.autoService = autoService;
    }

    private static String s(Object o, String d) { return o == null ? d : String.valueOf(o); }
    private static int i(Object o, int d) { try { return Integer.parseInt(s(o, "" + d)); } catch (Exception e) { return d; } }

    @GetMapping("/conditions")
    @Operation(summary = "查询诊断的判断条件")
    public R<List<Map<String, Object>>> conditions(@RequestParam String diagCode) {
        return R.ok(jdbc.queryForList("SELECT * FROM diagnosis_condition WHERE diag_code=? ORDER BY sort_no,condition_id", diagCode));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/conditions/save")
    @Operation(summary = "保存诊断的判断条件（整表替换）")
    @Transactional(rollbackFor = Exception.class)
    public R<Map<String, Object>> saveConditions(@RequestBody Map<String, Object> body) {
        String diagCode = s(body.get("diagCode"), "").trim();
        if (diagCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "诊断编码不能为空");
        Object raw = body.get("conditions");
        List<Map<String, Object>> list = raw instanceof List<?> ? (List<Map<String, Object>>) raw : new ArrayList<>();
        jdbc.update("DELETE FROM diagnosis_condition WHERE diag_code=?", diagCode);
        int n = 0;
        for (Map<String, Object> c : list) {
            String field = s(c.get("fieldName"), "").trim();
            String op = s(c.get("operator"), "=").trim();
            String threshold = s(c.get("threshold"), "").trim();
            // ABNORMAL 不需要阈值；其它运算符必须给阈值
            if (field.isEmpty()) continue;
            if (threshold.isEmpty() && !"ABNORMAL".equalsIgnoreCase(op)) continue;
            jdbc.update("INSERT INTO diagnosis_condition (diag_code,field_name,field_label,operator,threshold,logic,enabled,sort_no,remark,"
                            + "item_code,direction,ref_min,ref_max,source,match_note) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    diagCode, field, s(c.get("fieldLabel"), field), op, threshold,
                    "OR".equalsIgnoreCase(s(c.get("logic"), "AND")) ? "OR" : "AND",
                    i(c.get("enabled"), 1) == 1 ? 1 : 0, i(c.get("sortNo"), n + 1), s(c.get("remark"), ""),
                    s(c.get("itemCode"), ""), s(c.get("direction"), ""), s(c.get("refMin"), ""), s(c.get("refMax"), ""),
                    s(c.get("source"), "MANUAL"), s(c.get("matchNote"), ""));
            n++;
        }
        return R.ok(Map.of("diagCode", diagCode, "saved", n));
    }

    /** 自动生成：按诊断名反推判断条件（先 dryRun 预演，再 overwrite 落库） */
    @PostMapping("/conditions/auto-build")
    @Operation(summary = "按诊断库自动生成判断条件")
    public R<Map<String, Object>> autoBuild(@RequestBody(required = false) Map<String, Object> body) {
        boolean dryRun = body != null && Boolean.parseBoolean(s(body.get("dryRun"), "false"));
        boolean overwrite = body == null || Boolean.parseBoolean(s(body.get("overwrite"), "true"));
        return R.ok(autoService.autoBuild(dryRun, overwrite));
    }

    /** 把参考区间回填到体检项目（min_value/max_value/ref_value_text/normal_result），让项目自带判断条件 */
    @PostMapping("/conditions/backfill-item-ranges")
    @Operation(summary = "回填体检项目参考区间")
    public R<Map<String, Object>> backfillItemRanges(@RequestBody(required = false) Map<String, Object> body) {
        boolean dryRun = body != null && Boolean.parseBoolean(s(body.get("dryRun"), "false"));
        boolean overwrite = body != null && Boolean.parseBoolean(s(body.get("overwrite"), "false"));
        return R.ok(autoService.backfillItemRanges(dryRun, overwrite));
    }

    /** 把原系统阳性配置的判定口径回填到体检项目（阳性标记 + 异常提示） */
    @PostMapping("/conditions/backfill-item-positive")
    @Operation(summary = "回填体检项目阳性标记/异常提示")
    public R<Map<String, Object>> backfillItemPositive(@RequestBody(required = false) Map<String, Object> body) {
        boolean dryRun = body != null && Boolean.parseBoolean(s(body.get("dryRun"), "false"));
        boolean overwrite = body != null && Boolean.parseBoolean(s(body.get("overwrite"), "false"));
        return R.ok(autoService.backfillItemPositive(dryRun, overwrite));
    }

    /** 覆盖情况统计：有条件的诊断数 / 条件总数 */
    @GetMapping("/conditions/summary")
    @Operation(summary = "判断条件覆盖统计")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("diagTotal", jdbc.queryForObject("SELECT COUNT(*) FROM kb_diagnosis WHERE is_deleted=0", Integer.class));
        out.put("conditionTotal", jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_condition", Integer.class));
        out.put("diagWithCondition", jdbc.queryForObject("SELECT COUNT(DISTINCT diag_code) FROM diagnosis_condition", Integer.class));
        out.put("autoTotal", jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_condition WHERE source='AUTO'", Integer.class));
        out.put("byOperator", jdbc.queryForList("SELECT operator,COUNT(*) cnt FROM diagnosis_condition GROUP BY operator ORDER BY cnt DESC"));
        return R.ok(out);
    }

    /** 自动匹配：按体检项目结果值逐条计算条件，返回命中的诊断。 */
    @SuppressWarnings("unchecked")
    @PostMapping("/match")
    @Operation(summary = "按判断条件自动跳出诊断")
    public R<List<Map<String, Object>>> match(@RequestBody Map<String, Object> body) {
        Object raw = body.get("items");
        List<Map<String, Object>> items = raw instanceof List<?> ? (List<Map<String, Object>>) raw : new ArrayList<>();
        Map<String, Map<String, Object>> values = new LinkedHashMap<>();
        for (Map<String, Object> it : items) {
            String k = s(it.get("fieldName"), s(it.get("itemName"), "")).trim();
            if (!k.isEmpty()) values.put(k, it);
        }
        List<Map<String, Object>> conds = jdbc.queryForList("SELECT * FROM diagnosis_condition WHERE enabled=1 ORDER BY diag_code,sort_no,condition_id");
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> c : conds) grouped.computeIfAbsent(s(c.get("diag_code"), ""), k -> new ArrayList<>()).add(c);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : grouped.entrySet()) {
            Boolean hit = null;
            for (Map<String, Object> c : e.getValue()) {
                Map<String, Object> item = values.get(s(c.get("field_name"), ""));
                boolean one = item != null && compare(item, c);
                if (hit == null) hit = one;
                else if ("OR".equalsIgnoreCase(s(c.get("logic"), "AND"))) hit = hit || one;
                else hit = hit && one;
            }
            if (Boolean.TRUE.equals(hit)) {
                // 诊断管理界面维护的是 kb_diagnosis（诊断结果 / 诊断建议 / 所属科室），条件自动匹配直接取该表，
                // 保证「诊断管理设条件 → 科室录结果自动跳出」与界面数据同源。
                List<Map<String, Object>> d = jdbc.queryForList(
                        "SELECT diag_code diagCode,diag_result diagName,suggestion,dept_name deptName,star_level star "
                                + "FROM kb_diagnosis WHERE diag_code=? AND is_deleted=0", e.getKey());
                Map<String, Object> r = d.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(d.get(0));
                r.put("diagCode", e.getKey());
                r.put("conditionCount", e.getValue().size());
                out.add(r);
            }
        }
        return R.ok(out);
    }

    /**
     * 单条条件判定。item 可携带：value/rawText、refMin、refMax、positive（1/0 或 true）。
     */
    private static boolean compare(Map<String, Object> item, Map<String, Object> cond) {
        String value = s(item.get("value"), s(item.get("rawText"), "")).trim();
        String op = s(cond.get("operator"), "=").trim();
        String threshold = s(cond.get("threshold"), "").trim();
        String refMin = firstNonEmpty(s(item.get("refMin"), ""), s(cond.get("ref_min"), ""));
        String refMax = firstNonEmpty(s(item.get("refMax"), ""), s(cond.get("ref_max"), ""));
        String flag = s(item.get("positive"), s(item.get("positiveFlag"), ""));

        switch (op.toLowerCase(Locale.ROOT)) {
            case "abnormal" -> {
                return isAbnormal(value, refMin, refMax, flag, threshold);
            }
            case "contains" -> { return !value.isEmpty() && value.contains(threshold); }
            case "notcontains" -> { return !value.contains(threshold); }
            case "regex" -> {
                try { return Pattern.compile(threshold).matcher(value).find(); } catch (Exception ex) { return false; }
            }
            default -> { }
        }

        try {
            BigDecimal a = new BigDecimal(value), b = new BigDecimal(threshold);
            int c = a.compareTo(b);
            return switch (op) {
                case ">" -> c > 0;
                case ">=" -> c >= 0;
                case "<" -> c < 0;
                case "<=" -> c <= 0;
                case "!=", "<>" -> c != 0;
                default -> c == 0;
            };
        } catch (Exception ex) {
            boolean eq = value.equals(threshold);
            return switch (op) {
                case "!=", "<>" -> !eq;
                case "contains" -> value.contains(threshold);
                case ">" -> value.compareTo(threshold) > 0;
                case "<" -> value.compareTo(threshold) < 0;
                default -> eq;
            };
        }
    }

    /** 异常判定：优先阳性标记，其次数值与参考区间比较；文本类必须有阳性标记才算异常，避免误命中 */
    private static boolean isAbnormal(String value, String refMin, String refMax, String flag, String threshold) {
        if ("1".equals(flag) || "true".equalsIgnoreCase(flag) || "A".equalsIgnoreCase(flag)
                || "B".equalsIgnoreCase(flag) || "C".equalsIgnoreCase(flag)) return true;
        if ("0".equals(flag) || "false".equalsIgnoreCase(flag)) return false;
        String lo = refMin, hi = refMax;
        if ((lo.isEmpty() || hi.isEmpty()) && threshold.contains("~")) {
            String[] parts = threshold.split("~");
            if (lo.isEmpty()) lo = parts[0].trim();
            if (parts.length > 1 && hi.isEmpty()) hi = parts[1].trim();
        }
        try {
            BigDecimal v = new BigDecimal(value);
            if (!lo.isEmpty() && v.compareTo(new BigDecimal(lo)) < 0) return true;
            if (!hi.isEmpty() && v.compareTo(new BigDecimal(hi)) > 0) return true;
            return false;
        } catch (Exception ignore) {
            // 非数值（文本报告）：没有阳性标记就不判异常，文本类诊断请用「包含」运算符
            return false;
        }
    }

    private static String firstNonEmpty(String a, String b) { return a != null && !a.isBlank() ? a : (b == null ? "" : b); }
}
