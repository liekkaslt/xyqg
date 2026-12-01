package org.javaup.reminder;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.javaup.id.OrderIdTime;
import org.javaup.seckill.CoreSeckillProperties;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class ReminderTransport {
    private static final Logger log=LoggerFactory.getLogger(ReminderTransport.class);
    private final CoreSeckillProperties core;
    private final ReminderProperties props;
    private final ReminderTransactions transactions;
    private final MeterRegistry metrics;
    private final ObjectMapper json=new ObjectMapper();
    private final ClientServiceProvider provider=ClientServiceProvider.loadService();
    private Producer producer;
    private PushConsumer consumer;
    public record Wake(String taskId,String voucherId,long saleVersion) { }
    public ReminderTransport(CoreSeckillProperties core,ReminderProperties props,ReminderTransactions transactions,MeterRegistry metrics) {
        this.core=core;this.props=props;this.transactions=transactions;this.metrics=metrics;
    }
    private ClientConfiguration config(){return ClientConfiguration.newBuilder().setEndpoints(core.getEndpoints()).enableSsl(core.isSslEnabled()).setRequestTimeout(Duration.ofMillis(core.getSendTimeoutMillis())).build();}
    private synchronized Producer producer() throws Exception {
        if(producer==null)producer=provider.newProducerBuilder().setClientConfiguration(config()).setTopics(props.getTopic()).setMaxAttempts(1).build();
        return producer;
    }
    public boolean send(ReminderTask task) throws Exception {
        long timestamp=task.getTriggerTime().atZone(OrderIdTime.ZONE).toInstant().toEpochMilli();
        // The dispatcher uses a conservative one-hour window; due tasks are executed from the durable database.
        if(timestamp<=System.currentTimeMillis() || timestamp-System.currentTimeMillis()>props.getSendWindowSeconds()*1000L)return false;
        var body=new Wake(Long.toString(task.getId()),Long.toString(task.getVoucherId()),task.getSaleVersion());
        var message=provider.newMessageBuilder().setTopic(props.getTopic()).setKeys("reminder:"+task.getId())
                .setDeliveryTimestamp(timestamp).setBody(json.writeValueAsBytes(body)).build();
        try {producer().sendAsync(message).get(core.getSendTimeoutMillis(),TimeUnit.MILLISECONDS);metrics.counter("reminder.send","result","confirmed").increment();return true;}
        catch(Exception e){metrics.counter("reminder.send","result","unknown").increment();throw e;}
    }
    @Scheduled(initialDelay=1500,fixedDelay=15000)
    public synchronized void connect() {
        if(consumer!=null)return;
        try {
            consumer=provider.newPushConsumerBuilder().setClientConfiguration(config()).setConsumerGroup(props.getConsumerGroup()).setConsumptionThreadCount(2)
                .setSubscriptionExpressions(Map.of(props.getTopic(),new FilterExpression("*"))).setMessageListener(view->{
                    try {
                        var buf=view.getBody();byte[] bytes=new byte[buf.remaining()];buf.get(bytes);var wake=json.readValue(bytes,Wake.class);
                        long id=Long.parseLong(wake.taskId()),voucher=Long.parseLong(wake.voucherId());
                        if(id<=0 || voucher<=0 || wake.saleVersion()<1 || wake.saleVersion()>Integer.MAX_VALUE)throw new IllegalArgumentException("Invalid reminder identity");
                        transactions.wake(id,voucher,wake.saleVersion());metrics.counter("reminder.wake","result","accepted").increment();return ConsumeResult.SUCCESS;
                    }catch(Exception e){log.debug("REMINDER_WAKE_RETRY messageId={}: {}",view.getMessageId(),e.getMessage());return ConsumeResult.FAILURE;}
                }).build();
        }catch(Exception e){log.debug("Reminder consumer waiting for DELAY topic: {}",e.getMessage());}
    }
    @PreDestroy public synchronized void close() throws Exception {if(consumer!=null)consumer.close();if(producer!=null)producer.close();}
}
