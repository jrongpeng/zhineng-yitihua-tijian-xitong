package com.hms.admin;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

/**
 * 院内 Web 后台启动类（端口 8079）。
 *
 * @author hms
 */
@SpringBootApplication
@ComponentScan(basePackages = {"com.hms", "org.jeecg.modules.jmreport"})
@MapperScan("com.hms.dao.mapper")
public class AdminApplication {

    /**
     * 启动入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(AdminApplication.class, args);
    }
}
