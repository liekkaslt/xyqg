package org.javaup.recovery;

import io.micrometer.core.instrument.*;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.javaup.seckill.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class ReplayTransport implements ReplaySender,AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(ReplayTransport.class);
    private final RecoveryProperties props;
    private final CoreSeckillProperties core;
    private final OrderMessageHandler handler;
    private final MeterRegistry metrics;
    private final ClientServiceProvider provider=ClientServiceProvider.loadService();
    private Producer producer;
    private PushConsumer consumer;
    public ReplayTransport(RecoveryProperties props,CoreSeckillProperties core,OrderMessageHandler handler,MeterRegistry metrics){this.props=props;this.core=core;this.handler=handler;this.metrics=metrics;}
    private synchronized Producer producer() throws Exception {
        if(producer==null)producer=provider.newProducerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core))
                .setTopics(props.getReplayTopic()).setMaxAttempts(1).build();return producer;
    }
    @Override public String send(ReplayTask task,Reservation r) throws Exception {
        Timer.Sample timer=Timer.start(metrics);String outcome="unknown";
        try {
            var message=provider.newMessageBuilder().setTopic(props.getReplayTopic()).setKeys(r.getOrderId())
                    .addProperty("traceId",r.getTraceId()).addProperty("replayTask",task.getTaskKey())
                    .setBody(ReservationCodec.encode(r).getBytes(StandardCharsets.UTF_8)).build();
            var future=producer().sendAsync(message);
            future.thenAccept(receipt->log.info("CORE_REPLAY_CONFIRMED taskId={} orderId={} traceId={} messageId={}",task.getId(),r.getOrderId(),r.getTraceId(),receipt.getMessageId()));
            var receipt=future.get(core.getSendTimeoutMillis(),TimeUnit.MILLISECONDS);outcome="confirmed";return receipt.getMessageId().toString();
        }finally{metrics.counter("seckill.core.replay.send","result",outcome).increment();timer.stop(Timer.builder("seckill.core.replay.send.duration").tag("result",outcome).register(metrics));}
    }
    @Scheduled(initialDelay=3000,fixedDelay=15000)
    public synchronized void connect(){
        if(!props.isEnabled() || consumer!=null)return;
        try {
            consumer=provider.newPushConsumerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core))
                    .setConsumerGroup(props.getReplayConsumerGroup()).setConsumptionThreadCount(1)
                    .setSubscriptionExpressions(Map.of(props.getReplayTopic(),new FilterExpression("*")))
                    .setMessageListener(view->handler.consume(view,true)).build();
        }catch(Exception e){log.debug("Replay topic is not ready: {}",e.getMessage());}
    }
    @PreDestroy @Override public synchronized void close() throws Exception {if(consumer!=null)consumer.close();if(producer!=null)producer.close();}
}
