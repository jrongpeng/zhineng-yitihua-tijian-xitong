package com.hms.miniapp;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

/**
 * 微信小程序接口启动类（端口 8081）。
 *
 * @author hms
 */
@SpringBootApplication
@ComponentScan(basePackages = {"com.hms"})
@MapperScan("com.hms.dao.mapper")
public class MiniAppApplication {

    /**
     * 启动入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(MiniAppApplication.class, args);
    }
}
