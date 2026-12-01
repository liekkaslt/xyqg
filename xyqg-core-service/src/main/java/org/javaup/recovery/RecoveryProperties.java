package org.javaup.recovery;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("seckill.recovery")
public class RecoveryProperties {
    private boolean enabled=true;
    private boolean dlqEnabled=true;
    private String nameserver="127.0.0.1:9876";
    private String replayTopic="xyqg-core-orders-replay";
    private String replayConsumerGroup="xyqg-core-replay-consumer";
    private String dlqReaderGroup="xyqg-core-dlq-reader";
    private int batchSize=10;
    private int leaseSeconds=30;
    private int maxAttempts=3;
    private int sharedQps=2;
    private int cooldownMillis=10000;
    private long retryMillis=3000;
    private String metricsToken="";
    public void validate() {
        if(batchSize<1 || batchSize>20 || leaseSeconds<15 || leaseSeconds>120 || maxAttempts<1 || maxAttempts>10
                || sharedQps<1 || sharedQps>20 || cooldownMillis<1000 || cooldownMillis>60000
                || retryMillis<1000 || retryMillis>60000 || nameserver==null || nameserver.isBlank()
                || replayTopic==null || !replayTopic.matches("[a-zA-Z0-9_-]{1,100}")
                || replayConsumerGroup==null || !replayConsumerGroup.matches("[a-zA-Z0-9_-]{1,100}")
                || dlqReaderGroup==null || !dlqReaderGroup.matches("[a-zA-Z0-9_-]{1,100}"))
            throw new IllegalArgumentException("恢复任务配置不合法");
    }
}
