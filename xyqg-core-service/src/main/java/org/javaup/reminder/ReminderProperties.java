package org.javaup.reminder;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("seckill.reminder")
public class ReminderProperties {
    private boolean enabled=true;
    private String topic="xyqg-core-reminders";
    private String consumerGroup="xyqg-core-reminder-consumer";
    private int batchSize=200;
    private int leaseSeconds=30;
    private int sendWindowSeconds=3600;
    private int maxConnections=256;
    private int connectionsPerUser=3;
    public void validate() {
        if(batchSize<1 || batchSize>500 || leaseSeconds<10 || leaseSeconds>120
                || sendWindowSeconds<1 || sendWindowSeconds>3600 || maxConnections<1 || maxConnections>10000
                || connectionsPerUser<1 || connectionsPerUser>10)
            throw new IllegalArgumentException("提醒批次、租约或连接限制不合法");
    }
}
