package org.javaup.waitlist;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("seckill.waitlist")
public class WaitlistProperties {
    private boolean enabled=true;
    private int capacity=1000;
    private int allocationBatchSize=5;
    public void validate() {
        if(capacity<1 || capacity>100000 || allocationBatchSize<1 || allocationBatchSize>50)
            throw new IllegalArgumentException("候补容量或分配批次配置不合法");
    }
}
