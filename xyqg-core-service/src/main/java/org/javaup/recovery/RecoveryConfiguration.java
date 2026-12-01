package org.javaup.recovery;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(RecoveryProperties.class)
public class RecoveryConfiguration {
    public RecoveryConfiguration(RecoveryProperties props,org.javaup.seckill.CoreSeckillProperties core){
        props.validate();
        if(props.getReplayTopic().equals(core.getTopic()) || props.getReplayConsumerGroup().equals(core.getConsumerGroup()))
            throw new IllegalArgumentException("恢复 Topic 和消费组必须与正常下单独立");
    }
    @Bean public ThreadPoolTaskExecutor replayExecutor(){return executor("replay-");}
    @Bean public ThreadPoolTaskExecutor dlqExecutor(){return executor("dlq-archive-");}
    private static ThreadPoolTaskExecutor executor(String prefix){
        var e=new ThreadPoolTaskExecutor();e.setCorePoolSize(1);e.setMaxPoolSize(1);e.setQueueCapacity(0);e.setThreadNamePrefix(prefix);
        e.setWaitForTasksToCompleteOnShutdown(false);e.setAwaitTerminationSeconds(0);return e;
    }
}
