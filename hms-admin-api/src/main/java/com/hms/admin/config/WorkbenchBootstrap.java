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
 * 现场登记照片 / 单位登记工作台 / 诊断判断条件 表结构自举。
 * 幂等执行 classpath:workbench-upgrade.sql，失败仅告警不阻断启动。
 */
@Component
public class WorkbenchBootstrap {

    private static final Logger log = LoggerFactory.getLogger(WorkbenchBootstrap.class);
    private final JdbcTemplate jdbc;

    public WorkbenchBootstrap(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @PostConstruct
    public void init() {
        try {
            ClassPathResource res = new ClassPathResource("workbench-upgrade.sql");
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
                catch (Exception e) { log.warn("[WORKBENCH-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[WORKBENCH-DDL] 扩展表结构就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[WORKBENCH-DDL] 自举失败（可手动执行 sql/workbench-upgrade.sql）: {}", e.getMessage());
        }
    }
}
