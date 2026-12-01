package org.javaup.seckill;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class CoreRecoveryJob {
    private static final Logger log = LoggerFactory.getLogger(CoreRecoveryJob.class);
    private final CoreOrderRepository orders;
    private final RedisReservations reservations;
    private final CoreOrderTransactionService transactions;
    private final CoreOrderSettlement settlement;
    private final org.javaup.recovery.BackgroundOrderDispatcher service;
    private final CoreSeckillProperties props;
    private long voucherCursor;

    public CoreRecoveryJob(CoreOrderRepository orders, RedisReservations reservations,
                           CoreOrderTransactionService transactions, CoreOrderSettlement settlement,
                           org.javaup.recovery.BackgroundOrderDispatcher service, CoreSeckillProperties props) {
        this.orders = orders;
        this.reservations = reservations;
        this.transactions = transactions;
        this.settlement = settlement;
        this.service = service;
        this.props = props;
    }

    @Scheduled(initialDelay = 5000, fixedDelayString = "${seckill.core.recovery-delay-millis:1000}")
    public void recover() {
        try {
            for (OrderProcess p : orders.unsynced(props.getRecoveryBatchSize())) {
                try { settlement.synchronize(p); }
                catch (Exception e) { log.warn("CORE_SYNC_RETRY orderId={}", p.getOrderId(), e); }
            }
            // One voucher per tick bounds recovery load; cursor eventually visits expired activities too.
            List<Long> ids = orders.voucherIds(voucherCursor, 1);
            if (ids.isEmpty()) { voucherCursor = 0; return; }
            long voucherId = ids.get(0);
            voucherCursor = voucherId;
            Set<String> due = reservations.due(voucherId, props.getRecoveryBatchSize());
            if (due == null) return;
            for (String trace : due) {
                try {
                    Reservation r = reservations.get(Long.toString(voucherId), trace);
                    if (r == null || !trace.equals(r.getTraceId()) || !Long.toString(voucherId).equals(r.getVoucherId())) {
                        reservations.postponeTrace(Long.toString(voucherId), trace);
                        log.error("CORE_RESERVATION_INVALID voucherId={} traceId={}", voucherId, trace);
                        continue;
                    }
                    reservations.postpone(r);
                    OrderProcess p = orders.find(Long.parseLong(r.getOrderId()));
                    if (p != null && !"PENDING".equals(p.getStatus())) {
                        settlement.synchronize(p);
                    } else if (System.currentTimeMillis() >= r.getValidUntilMs()) {
                        settlement.synchronize(transactions.cancel(r, true));
                    } else if ("RESERVED".equals(r.getStatus())) {
                        service.send(r);
                    }
                } catch (Exception e) {
                    log.warn("CORE_RECOVERY_RETRY voucherId={} traceId={}", voucherId, trace, e);
                }
            }
        } catch (Exception e) {
            log.warn("核心抢券恢复任务等待中间件恢复: {}", e.getMessage());
        }
    }
}
