package com.hms.admin.config;

import com.hms.admin.service.DiagnosisConditionAutoService;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 诊断判断条件自举：
 * 1) 幂等执行 classpath:diagnosis-condition-upgrade.sql（条件表扩展字段 + 阳性配置表）；
 * 2) positive_config 为空时，从 classpath:positive-config.csv 导入原系统 444 条阳性配置；
 * 3) 条件表为空时，自动按「项目名+方向」与「阳性配置关键字」推导诊断判断条件。
 */
@Component
public class DiagnosisConditionBootstrap {

    private static final Logger log = LoggerFactory.getLogger(DiagnosisConditionBootstrap.class);
    private final JdbcTemplate jdbc;
    private final DiagnosisConditionAutoService autoService;

    public DiagnosisConditionBootstrap(JdbcTemplate jdbc, DiagnosisConditionAutoService autoService) {
        this.jdbc = jdbc;
        this.autoService = autoService;
    }

    @PostConstruct
    public void init() {
        runDdl();
        importPositiveConfig();
        try {
            Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_condition", Integer.class);
            if (cnt == null || cnt == 0) {
                Map<String, Object> r = autoService.autoBuild(false, false);
                log.info("[DIAG-COND] 首次自动生成判断条件：诊断 {} 条 → 条件 {} 条（写入 {}）",
                        r.get("diagTotal"), r.get("plannedConditions"), r.get("inserted"));
            } else {
                log.info("[DIAG-COND] 判断条件已存在 {} 条，跳过自动生成（可调用接口重建）", cnt);
            }
        } catch (Exception e) {
            log.warn("[DIAG-COND] 自动生成判断条件失败: {}", e.getMessage());
        }
    }

    private void runDdl() {
        try {
            ClassPathResource res = new ClassPathResource("diagnosis-condition-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (String line : text.split("\\r?\\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("--")) continue;
                cur.append(line).append('\n');
                if (t.endsWith(";")) {
                    statements.add(cur.toString().trim().replaceAll(";\\s*$", ""));
                    cur.setLength(0);
                }
            }
            if (!cur.toString().isBlank()) statements.add(cur.toString().trim());
            int ok = 0;
            for (String stmt : statements) {
                try { jdbc.execute(stmt); ok++; }
                catch (Exception e) { log.debug("[DIAG-COND-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[DIAG-COND-DDL] 条件表扩展就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[DIAG-COND-DDL] 自举失败（可手动执行 sql/diagnosis-condition-upgrade.sql）: {}", e.getMessage());
        }
    }

    private void importPositiveConfig() {
        try {
            Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM positive_config", Integer.class);
            if (cnt != null && cnt > 0) return;
            ClassPathResource res = new ClassPathResource("positive-config.csv");
            if (!res.exists()) { log.warn("[DIAG-COND] 未找到 positive-config.csv，跳过导入"); return; }
            List<String[]> rows = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank()) continue;
                    rows.add(splitCsv(line));
                }
            }
            if (rows.isEmpty()) return;
            rows.remove(0); // 表头
            int n = 0;
            for (String[] r : rows) {
                if (r.length < 5) continue;
                jdbc.update("INSERT INTO positive_config (config_code,dept_name,item_name,data_type,grade,keyword,sub_keyword,"
                                + "exclude_keyword,min_value,max_value,ratio,sex_limit,age_limit_flag,min_age,max_age,"
                                + "need_bind,bind_item,abnormal_suggest) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        at(r, 0), at(r, 1), at(r, 2), at(r, 3), at(r, 4), at(r, 5), at(r, 6), at(r, 7),
                        at(r, 8), at(r, 9), at(r, 10), at(r, 11), at(r, 12), at(r, 13), at(r, 14), at(r, 15), at(r, 16), at(r, 17));
                n++;
            }
            log.info("[DIAG-COND] 导入原系统阳性配置 {} 条", n);
        } catch (Exception e) {
            log.warn("[DIAG-COND] 阳性配置导入失败: {}", e.getMessage());
        }
    }

    private static String at(String[] arr, int i) { return i < arr.length && arr[i] != null ? arr[i].trim() : ""; }

    /** 支持双引号包裹的简易 CSV 拆分 */
    private static String[] splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                else q = !q;
            } else if (c == ',' && !q) { out.add(sb.toString()); sb.setLength(0); }
            else sb.append(c);
        }
        out.add(sb.toString());
        return out.toArray(new String[0]);
    }
}
