package org.javaup.seckill;

import org.javaup.recovery.OrderMessageHandler;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.PushConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class RocketOrderConsumer {
    private static final Logger log = LoggerFactory.getLogger(RocketOrderConsumer.class);
    private final OrderMessageHandler handler;
    private final CoreSeckillProperties props;
    private PushConsumer consumer;

    public RocketOrderConsumer(OrderMessageHandler handler, CoreSeckillProperties props) {
        this.handler = handler;
        this.props = props;
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 15000)
    public synchronized void connect() {
        if (consumer != null) return;
        try {
            consumer = ClientServiceProvider.loadService().newPushConsumerBuilder()
                    .setClientConfiguration(RocketOrderMessageSender.configuration(props))
                    .setConsumerGroup(props.getConsumerGroup()).setConsumptionThreadCount(props.getConsumerThreads())
                    .setSubscriptionExpressions(Map.of(props.getTopic(), new FilterExpression("*")))
                    .setMessageListener(view -> handler.consume(view, false)).build();
        } catch (Exception e) {
            log.warn("RocketMQ 下单消费者尚未连接，将自动重试: {}", e.getMessage());
        }
    }

    @PreDestroy
    public synchronized void close() throws Exception {
        if (consumer != null) consumer.close();
    }
}
