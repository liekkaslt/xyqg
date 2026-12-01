package org.javaup.seckill;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "seckill.core")
public class CoreSeckillProperties {
    private boolean enabled;
    private String redisPrefix = "xyqg-core";
    private long reservationSeconds = 120;
    private long resendMillis = 10000;
    private int recoveryBatchSize = 50;
    private String endpoints = "localhost:8081";
    private String topic = "xyqg-core-orders";
    private String consumerGroup = "xyqg-core-order-consumer";
    private int consumerThreads = 8;
    private long sendTimeoutMillis = 2000;
    private boolean sslEnabled;
}
