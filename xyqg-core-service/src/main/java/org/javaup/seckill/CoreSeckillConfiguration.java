package org.javaup.seckill;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(CoreSeckillProperties.class)
public class CoreSeckillConfiguration {
    public CoreSeckillConfiguration(CoreSeckillProperties properties) {
        if(!properties.isEnabled()) throw new IllegalStateException("旧交易链路已移除，请启用 seckill.core.enabled=true");
    }
}
