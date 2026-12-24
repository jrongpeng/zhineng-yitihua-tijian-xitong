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
 * 体检系统扩展表结构自举：启动时幂等执行 classpath:medicare-upgrade.sql
 * （打印2 / 样本2 / 单位业务7 共 11 张新表，均为 CREATE TABLE IF NOT EXISTS）。
 * 执行失败仅告警，不阻断服务启动，也可手工执行 sql/medicare-upgrade.sql。
 *
 * @author hms
 */
@Component
public class MedicareBootstrap {

    private static final Logger log = LoggerFactory.getLogger(MedicareBootstrap.class);

    private final JdbcTemplate jdbc;

    public MedicareBootstrap(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            ClassPathResource res = new ClassPathResource("medicare-upgrade.sql");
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
                catch (Exception e) { log.warn("[MEDICARE-DDL] 跳过: {}", e.getMessage()); }
            }
            log.info("[MEDICARE-DDL] 扩展表结构就绪，执行 {}/{} 条语句", ok, statements.size());
        } catch (Exception e) {
            log.warn("[MEDICARE-DDL] 自举失败（可手动执行 sql/medicare-upgrade.sql）: {}", e.getMessage());
        }
    }
}
