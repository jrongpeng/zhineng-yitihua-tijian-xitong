package com.hms.enterprise;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

/**
 * 企业对接人网页端启动类（端口 8082）。
 *
 * @author hms
 */
@SpringBootApplication
@ComponentScan(basePackages = {"com.hms"})
@MapperScan("com.hms.dao.mapper")
public class EnterpriseApplication {

    /**
     * 启动入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(EnterpriseApplication.class, args);
    }
}
