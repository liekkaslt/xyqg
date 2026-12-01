package org.javaup;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

/**
 * @description: 服务启动-黑马点评普通版本和plus版本使用
 * @author: 阿星不是程序员
 **/
@EnableAspectJAutoProxy(exposeProxy = true)
@MapperScan("org.javaup.mapper")
@SpringBootApplication
public class XyqgApplication {

    public static void main(String[] args) {
        // Legacy JDBC/LocalDateTime adapters and business calendars use Beijing wall time.
        // Snowflake timestamps remain epoch milliseconds; monthly routing also names this zone explicitly.
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(org.javaup.id.OrderIdTime.ZONE));
        SpringApplication.run(XyqgApplication.class, args);
    }

}
