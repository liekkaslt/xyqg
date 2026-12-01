package org.javaup.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.apache.rocketmq.client.java.message.MessageViewImpl;
import java.util.concurrent.TimeUnit;

/** Callback-local observations only. No business IDs are used as metric labels. */
public final class ConsumeObservation implements AutoCloseable {
    public enum Phase {
        TRANSACTION("transaction"),
        ORDER_LOCK("order_lock"), RESERVATION_CHECK("reservation_check"),
        STOCK_DEDUCT("stock_deduct"), SETTLEMENT("settlement");
        private final String tag;
        Phase(String tag) { this.tag=tag; }
    }
    private static final ThreadLocal<ConsumeObservation> CURRENT=new ThreadLocal<>();
    private final MeterRegistry registry;
    private final String lane;
    private final ConsumeObservation previous;
    private boolean closed;

    private ConsumeObservation(MeterRegistry registry,String lane) {
        if(!"normal".equals(lane) && !"replay".equals(lane))throw new IllegalArgumentException("Invalid consume lane");
        this.registry=registry;this.lane=lane;previous=CURRENT.get();CURRENT.set(this);
    }
    public static ConsumeObservation open(MeterRegistry registry,String lane) { return new ConsumeObservation(registry,lane); }
    public static PhaseTiming phase(Phase phase) { return new PhaseTiming(CURRENT.get(),phase); }

    /** SDK 5.0.8 decode-to-callback wait includes local retry/backoff, NOT pure executor queue time. */
    public void clientWait(MessageView view) {
        if(!(view instanceof MessageViewImpl message)) { unavailable("unsupported_view");return; }
        long decoded=message.getDecodeTimestamp(),now=registry.config().clock().wallTime();
        if(decoded<=0 || decoded>now) { unavailable("clock_or_timestamp");return; }
        Timer.builder("seckill.core.consume.client.wait.duration").tag("lane",lane)
                .tag("attempt",message.getDeliveryAttempt()<=1?"initial":"redelivery")
                .register(registry).record(now-decoded,TimeUnit.MILLISECONDS);
    }
    private void unavailable(String reason) {
        registry.counter("seckill.core.consume.client.wait.unavailable","lane",lane,"reason",reason).increment();
    }
    @Override public void close() {
        if(closed)return;
        closed=true;
        if(previous==null)CURRENT.remove();else CURRENT.set(previous);
    }
    public static final class PhaseTiming implements AutoCloseable {
        private final ConsumeObservation owner;
        private final Phase phase;
        private final long start;
        private boolean returned,closed;
        private PhaseTiming(ConsumeObservation owner,Phase phase) {
            this.owner=owner;this.phase=phase;start=owner==null?0:owner.registry.config().clock().monotonicTime();
        }
        public void returned() { returned=true; }
        @Override public void close() {
            if(closed || owner==null)return;
            closed=true;
            Timer.builder("seckill.core.consume.stage.duration").tag("lane",owner.lane).tag("stage",phase.tag)
                    .tag("result",returned?"returned":"threw").register(owner.registry)
                    .record(Math.max(0,owner.registry.config().clock().monotonicTime()-start),TimeUnit.NANOSECONDS);
        }
    }
}
