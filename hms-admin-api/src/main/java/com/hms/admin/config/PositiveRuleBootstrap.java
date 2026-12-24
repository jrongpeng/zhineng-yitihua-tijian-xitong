package com.hms.admin.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 阳性判定规则表结构自举 + 种子规则灌入。
 *
 * <p>步骤：① 幂等执行 classpath:positive-rule-upgrade.sql 建表建视图；
 * ② 给 exam_positive 补 rule_id / rule_name 两列（已存在则跳过）；
 * ③ exam_positive_rule 为空时，从 classpath:positive-rules-seed.json 灌入全部规则。</p>
 *
 * <p>全部失败只告警不阻断启动。</p>
 */
@Component
public class PositiveRuleBootstrap {

    private static final Logger log = LoggerFactory.getLogger(PositiveRuleBootstrap.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public PositiveRuleBootstrap(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void init() {
        runDdl();
        addColumnIfMissing("exam_positive", "rule_id", "bigint DEFAULT NULL COMMENT '命中的规则ID'");
        addColumnIfMissing("exam_positive", "rule_name", "varchar(128) DEFAULT '' COMMENT '命中的规则名'");
        seedRules();
    }

    /** 执行建表脚本。 */
    private void runDdl() {
        try {
            ClassPathResource res = new ClassPathResource("positive-rule-upgrade.sql");
            String text = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (String line : text.split("\\r?\\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("--")) {
                    continue;
                }
                cur.append(line).append('\n');
                if (t.endsWith(";")) {
                    statements.add(cur.toString().trim().replaceAll(";\\s*$", ""));
                    cur.setLength(0);
                }
            }
            if (!cur.toString().isBlank()) {
                statements.add(cur.toString().trim());
            }
            int ok = 0;
            for (String stmt : statements) {
                try {
                    jdbc.execute(stmt);
                    ok++;
                } catch (Exception e) {
                    log.warn("[POSITIVE-RULE-DDL] 跳过: {}", e.getMessage());
                }
            }
            log.info("[POSITIVE-RULE-DDL] 规则表结构就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE-DDL] 自举失败（可手动执行 sql/positive-rule-upgrade.sql）: {}", e.getMessage());
        }
    }

    /** 补列：按 information_schema 判断。 */
    private void addColumnIfMissing(String table, String column, String definition) {
        try {
            Integer cnt = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, column);
            if (cnt != null && cnt > 0) {
                return;
            }
            jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
            log.info("[POSITIVE-RULE-DDL] {} 增加列 {}", table, column);
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE-DDL] {}.{} 补列失败: {}", table, column, e.getMessage());
        }
    }

    /** 空表时灌种子规则。 */
    private void seedRules() {
        try {
            Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM exam_positive_rule", Integer.class);
            if (cnt != null && cnt > 0) {
                log.info("[POSITIVE-RULE-SEED] 已有 {} 条规则，跳过灌入", cnt);
                return;
            }
            ClassPathResource res = new ClassPathResource("positive-rules-seed.json");
            JsonNode root = objectMapper.readTree(res.getInputStream());
            int n = 0;
            JsonNode labs = root.path("labRules");
            for (JsonNode r : labs) {
                n += insertLab(r, n + 10);
            }
            JsonNode organs = root.path("imgRules");
            for (JsonNode r : organs) {
                n += insertOrgan(r, n + 10);
            }
            log.info("[POSITIVE-RULE-SEED] 灌入规则 {} 条（检验 {} + 影像 {}）",
                    n, labs.size(), organs.size());
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE-SEED] 种子灌入失败: {}", e.getMessage());
        }
    }

    /** 检验规则入库。 */
    private int insertLab(JsonNode r, int priority) {
        String mode = r.path("mode").asText("");
        String tiersJson;
        if ("abs_both".equals(mode)) {
            tiersJson = "{\"low\":" + r.path("low").toString() + ",\"high\":" + r.path("high").toString() + "}";
        } else if ("qual_positive".equals(mode)) {
            tiersJson = "{\"level\":\"" + r.path("level").asText("C") + "\"}";
        } else {
            tiersJson = "{\"tiers\":" + r.path("tiers").toString() + "}";
        }
        return insert("LAB", r.path("code").asText(""), r.path("name").asText(""), joinAliases(r.path("aliases")),
                mode, r.path("unit").asText(""), tiersJson, r.path("norefLevel").asText(""),
                r.path("level").asText(""), priority, r.path("evidence").asText(""));
    }

    /** 影像器官规则入库，整个器官配置作为 tiers_json。 */
    private int insertOrgan(JsonNode r, int priority) {
        return insert("IMG", "", r.path("organ").asText(""), "", "nodule", "",
                r.toString(), "", "", priority, r.path("evidence").asText(""));
    }

    private int insert(String scope, String code, String name, String aliases, String mode, String unit,
                       String tiersJson, String norefLevel, String level, int priority, String evidence) {
        try {
            jdbc.update("INSERT INTO exam_positive_rule (rule_scope, rule_code, rule_name, aliases, mode, unit, "
                            + "tiers_json, noref_level, level, priority, enabled, evidence, remark, is_deleted) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,1,?,'',0)",
                    scope, code, name, aliases, mode, unit, tiersJson, norefLevel, level, priority,
                    evidence == null ? "" : truncate(evidence, 480));
            return 1;
        } catch (Exception e) {
            log.warn("[POSITIVE-RULE-SEED] 规则「{}」入库失败: {}", name, e.getMessage());
            return 0;
        }
    }

    private static String joinAliases(JsonNode arr) {
        List<String> list = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            arr.forEach(a -> list.add(a.asText()));
        }
        String s = String.join(",", list);
        return s.length() > 240 ? s.substring(0, 240) : s;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
