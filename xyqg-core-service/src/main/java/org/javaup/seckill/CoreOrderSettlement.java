package org.javaup.seckill;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.waitlist.CoreWaitlistCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class CoreOrderSettlement {
    private static final Logger log = LoggerFactory.getLogger(CoreOrderSettlement.class);
    private final CoreOrderRepository orders;
    private final CoreWaitlistCoordinator waitlist;
    private final CoreSeckillProperties props;
    private final MeterRegistry metrics;

    public CoreOrderSettlement(CoreOrderRepository orders, CoreWaitlistCoordinator waitlist,
                               CoreSeckillProperties props, MeterRegistry metrics) {
        this.orders = orders;
        this.waitlist = waitlist;
        this.props = props;
        this.metrics = metrics;
    }

    /** Only call after the transaction service has returned (MySQL has committed). */
    public void synchronize(OrderProcess p) {
        synchronizeResult(p);
    }

    public String synchronizeResult(OrderProcess p) {
        if ("PENDING".equals(p.getStatus())) return "PENDING";
        String result="RETRY";
        try {
            orders.verifyTerminal(p);
            result = waitlist.settle(p);
            if ("DONE".equals(result)) {
                orders.synced(p);
                metrics.counter("seckill.core.settlement", "result", "success").increment();
                return "DONE";
            }
            log.warn("CORE_SETTLEMENT_PENDING orderId={} traceId={} result={}",
                    p.getOrderId(), p.getTraceId(), result);
        } catch (Exception e) {
            log.warn("CORE_SETTLEMENT_PENDING orderId={} traceId={}", p.getOrderId(), p.getTraceId(), e);
        }
        metrics.counter("seckill.core.settlement", "result", "pending").increment();
        orders.retrySync(p.getOrderId(), props.getResendMillis());
        return result;
    }
}
