package org.javaup.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties("id-generator")
public class IdGeneratorProperties {
    private int workerId=1;
    private int dataCenterId=0;
    private String prefix="xyqg-core:snowflake";
    private long leaseMillis=30000;
    private long renewMillis=5000;
    private long safetyMillis=5000;
    public void validate() {
        if(workerId<0 || workerId>31 || dataCenterId<0 || dataCenterId>31)
            throw new IllegalArgumentException("Snowflake worker-id 和 data-center-id 必须在 0～31 之间");
        if(prefix==null || !prefix.matches("[A-Za-z0-9:_-]{1,80}") || leaseMillis<10000 || leaseMillis>120000
                || renewMillis<100 || renewMillis>leaseMillis/3
                || safetyMillis<100 || safetyMillis>=leaseMillis-renewMillis)
            throw new IllegalArgumentException("Snowflake 节点租约配置不合法");
    }
}
