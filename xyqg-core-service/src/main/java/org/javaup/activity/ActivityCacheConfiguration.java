package org.javaup.activity;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import java.nio.charset.StandardCharsets;

@Configuration
@EnableConfigurationProperties(ActivityCacheProperties.class)
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityCacheConfiguration {
    @Bean public RedisMessageListenerContainer activityInvalidations(RedisConnectionFactory connection,
            ActivityRedisCache cache,ActivityQueryService service) {
        RedisMessageListenerContainer container=new RedisMessageListenerContainer();
        container.setConnectionFactory(connection);
        container.addMessageListener((message,pattern)->{
            try {
                String[] parts=new String(message.getBody(),StandardCharsets.UTF_8).split(":",2);
                service.invalidate(Long.parseLong(parts[0]),Long.parseLong(parts[1]));
            }catch(RuntimeException ignored){/* Malformed notifications cannot change cache state. */}
        },new ChannelTopic(cache.channel()));
        container.setRecoveryInterval(3000);
        return container;
    }
}
