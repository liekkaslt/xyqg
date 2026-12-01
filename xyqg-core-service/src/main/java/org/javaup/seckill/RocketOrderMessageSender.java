package org.javaup.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.apache.rocketmq.client.apis.producer.SendReceipt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Component
@org.springframework.context.annotation.Primary
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class RocketOrderMessageSender implements OrderMessageSender {
    private static final Logger log = LoggerFactory.getLogger(RocketOrderMessageSender.class);
    private final CoreSeckillProperties props;
    private final MeterRegistry metrics;
    private final ObjectMapper json = new ObjectMapper();
    private final ClientServiceProvider provider = ClientServiceProvider.loadService();
    private volatile Producer producer;

    public RocketOrderMessageSender(CoreSeckillProperties props, MeterRegistry metrics) {
        this.props = props;
        this.metrics = metrics;
    }

    public static ClientConfiguration configuration(CoreSeckillProperties props) {
        return ClientConfiguration.newBuilder().setEndpoints(props.getEndpoints())
                .setRequestTimeout(Duration.ofMillis(props.getSendTimeoutMillis()))
                .enableSsl(props.isSslEnabled()).build();
    }

    private Producer producer() throws Exception {
        if (producer == null) {
            synchronized (this) {
                if (producer == null) {
                    producer = provider.newProducerBuilder().setClientConfiguration(configuration(props))
                            .setTopics(props.getTopic()).setMaxAttempts(1).build();
                }
            }
        }
        return producer;
    }

    @Override
    public String send(Reservation r) throws Exception {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "unknown";
        try {
            var message = provider.newMessageBuilder().setTopic(props.getTopic())
                    .setKeys(r.getOrderId()).addProperty("traceId", r.getTraceId())
                    .setBody(json.writeValueAsBytes(r)).build();
            var sending = producer().sendAsync(message);
            // Keep the original Future alive so a late acknowledgement is logged.
            sending.thenAccept(receipt -> log.info(
                    "CORE_SEND_CONFIRMED orderId={} traceId={} messageId={}",
                    r.getOrderId(), r.getTraceId(), receipt.getMessageId()));
            SendReceipt receipt = sending.get(props.getSendTimeoutMillis(), TimeUnit.MILLISECONDS);
            outcome = "confirmed";
            return receipt.getMessageId().toString();
        } finally {
            metrics.counter("seckill.core.send", "result", outcome).increment();
            sample.stop(Timer.builder("seckill.core.send.duration").tag("result", outcome).register(metrics));
        }
    }

    @PreDestroy
    public void close() throws Exception {
        if (producer != null) producer.close();
    }
}
