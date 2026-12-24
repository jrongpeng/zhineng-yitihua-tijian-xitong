package com.hms.admin.config;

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
 * 检查单设置表结构自举：启动时幂等执行 classpath:check-sheet-upgrade.sql
 * （三张表 DDL + 权限点初始化）。执行失败仅告警，不阻断服务启动，
 * 也可手工执行 sql/check-sheet-upgrade.sql。
 *
 * @author hms
 */
@Component
public class CheckSheetBootstrap {

    private static final Logger log = LoggerFactory.getLogger(CheckSheetBootstrap.class);

    private final JdbcTemplate jdbc;

    public CheckSheetBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            ClassPathResource res = new ClassPathResource("check-sheet-upgrade.sql");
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
                    log.warn("[CHECK-SHEET-DDL] 跳过: {}", e.getMessage());
                }
            }
            log.info("[CHECK-SHEET-DDL] 检查单设置表结构就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[CHECK-SHEET-DDL] 自举失败（可手动执行 sql/check-sheet-upgrade.sql）: {}", e.getMessage());
        }
    }
}
