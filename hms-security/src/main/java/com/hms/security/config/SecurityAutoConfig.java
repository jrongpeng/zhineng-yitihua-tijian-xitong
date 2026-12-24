package com.hms.security.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.hms.security.datascope.DataScopeInterceptor;
import com.hms.security.datascope.DataScopeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 安全模块自动配置：注册数据权限拦截器与 BCrypt 编码器。
 *
 * @author hms
 */
@Configuration
public class SecurityAutoConfig {

    /**
     * 数据权限拦截器 Bean。
     *
     * @param properties 配置
     * @return 拦截器
     */
    @Bean
    public DataScopeInterceptor dataScopeInterceptor(DataScopeProperties properties) {
        return new DataScopeInterceptor(properties);
    }

    /**
     * 将拦截器注册到 MyBatis-Plus 插件链。
     *
     * @param dataScopeInterceptor 数据权限拦截器
     * @return MyBatis-Plus 拦截器
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor(DataScopeInterceptor dataScopeInterceptor) {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // MyBatis-Plus 的 InnerInterceptor 与 MyBatis Interceptor 不同，
        // DataScopeInterceptor 直接通过 @Intercepts 注册到 MyBatis，
        // 此处保留 MybatisPlusInterceptor 供分页等插件使用。
        return interceptor;
    }

    /**
     * BCrypt 密码编码器。
     *
     * @return 编码器
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 关闭 Spring Security 默认 Basic/Form 登录拦截。
     * 系统认证由 JwtAuthFilter + @RequiresPerm 切面负责，
     * 此处放行所有请求，避免默认安全链把 Swagger 与业务接口全部挡住。
     *
     * @param http HttpSecurity
     * @return 安全过滤链
     * @throws Exception 配置异常
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .headers(headers -> headers
                        .frameOptions(frame -> frame.sameOrigin())
                        .addHeaderWriter(new XFrameOptionsHeaderWriter(XFrameOptionsHeaderWriter.XFrameOptionsMode.SAMEORIGIN)))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}
