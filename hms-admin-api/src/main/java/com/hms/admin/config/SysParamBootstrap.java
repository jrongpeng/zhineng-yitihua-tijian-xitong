package com.hms.admin.config;

import com.hms.service.v2.SysParamService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 系统参数装载：把 sys_param 表里已保存的参数值回填到 {@link SysParamService} 的机构覆盖表。
 *
 * <p>SysParamService 本身只维护「内置默认值 + 内存覆盖」，重启后覆盖会丢失。本组件在应用就绪时
 * 读一次 sys_param，把与内置定义一致的参数键（含导检单打印方式 print.guide.engine、导检单版式
 * print.guide.layout、体检中心抬头 print.center.* 等）重新灌回覆盖表，保证「参数中心改完 → 重启后仍生效」。</p>
 *
 * <p>只装载已知参数键，历史脏键（例如报告模式里存的中文别名）直接跳过，不影响默认值。</p>
 */
@Component
public class SysParamBootstrap {

    private static final Logger LOGGER = LoggerFactory.getLogger(SysParamBootstrap.class);

    private final SysParamService paramService;
    private final JdbcTemplate jdbc;

    public SysParamBootstrap(SysParamService paramService, JdbcTemplate jdbc) {
        this.paramService = paramService;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void load() {
        int applied = 0;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT institution_id, param_key, param_value FROM sys_param WHERE IFNULL(is_deleted, 0) = 0");
            for (Map<String, Object> row : rows) {
                String key = str(row.get("param_key"));
                String value = str(row.get("param_value"));
                if (key.isEmpty() || value.isEmpty() || !paramService.knows(key)) continue;
                long inst = row.get("institution_id") == null ? 0L : Long.parseLong(str(row.get("institution_id")));
                if (paramService.save(inst, key, value)) applied++;
                else LOGGER.warn("[SYS-PARAM] 参数 {}={} 未通过校验，保留默认值", key, value);
            }
            paramService.refreshAll();
            LOGGER.info("[SYS-PARAM] 已从 sys_param 装载 {} 个参数", applied);
        } catch (Exception e) {
            // 表未建或数据库暂不可用时不影响启动，全部参数回落内置默认值
            LOGGER.warn("[SYS-PARAM] 参数装载失败（使用默认值）：{}", e.getMessage());
        }
    }

    private String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
