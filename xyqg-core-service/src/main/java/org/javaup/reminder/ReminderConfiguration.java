package org.javaup.reminder;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableConfigurationProperties(ReminderProperties.class)
public class ReminderConfiguration {
    public ReminderConfiguration(ReminderProperties props){props.validate();}
    @Bean public ThreadPoolTaskExecutor noticeListenerExecutor() {
        var e=new ThreadPoolTaskExecutor();e.setCorePoolSize(1);e.setMaxPoolSize(2);e.setQueueCapacity(64);e.setThreadNamePrefix("notice-redis-");return e;
    }
    @Bean public RedisMessageListenerContainer noticeHints(RedisConnectionFactory connection,RedisNoticeSignal signal,
            @org.springframework.beans.factory.annotation.Qualifier("noticeListenerExecutor") ThreadPoolTaskExecutor executor) {
        var c=new RedisMessageListenerContainer();c.setConnectionFactory(connection);c.setTaskExecutor(executor);c.setRecoveryInterval(5000);
        c.addMessageListener((message,pattern)->signal.receive(message.getBody()),new ChannelTopic(signal.channel()));return c;
    }
}
