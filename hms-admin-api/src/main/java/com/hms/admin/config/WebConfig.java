package com.hms.admin.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Web 后台页面路由：根路径跳转登录页。
 * 静态资源（login.html/index.html/css/js/pages）由 Spring Boot 自动映射。
 *
 * <p>另注册全局 CORS：客服机器人原型可能以 file:// 直接打开（Origin 为 null），
 * 或跑在 5173/5172 之外的端口，需要允许跨域访问 /admin/assistant/**。
 * 只放行跨域调用，不带 Cookie。</p>
 *
 * <p>注意 bean 名必须是 {@code corsFilter} 且类型为 {@link CorsFilter}：
 * Spring Security 的 CorsConfigurer 会按这个名字按类型取用，写成
 * FilterRegistrationBean 会导致启动时 BeanNotOfRequiredTypeException。</p>
 *
 * @author hms
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/", "/login.html");
    }

    /**
     * 全局跨域放行。
     *
     * @return 跨域过滤器
     */
    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOriginPatterns(List.of("*"));
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("*"));
        cfg.setAllowCredentials(false);
        cfg.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return new CorsFilter(source);
    }
}
