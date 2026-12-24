package com.hms.security.datascope;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 数据权限配置：是否启用拦截器、是否记录越权访问。
 *
 * @author hms
 */
@Component
@ConfigurationProperties(prefix = "hms.data-scope")
public class DataScopeProperties {

    /** 是否启用自动 SQL 改写 */
    private boolean enabled = true;
    /** 是否记录越权访问尝试 */
    private boolean logDeny = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isLogDeny() {
        return logDeny;
    }

    public void setLogDeny(boolean logDeny) {
        this.logDeny = logDeny;
    }
}
