package org.javaup.seckill;

import org.javaup.exception.XyqgFrameException;
import org.javaup.waitlist.WaitlistQualification;
import org.javaup.observability.ConsumeObservation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class CoreOrderTransactionService {
    private final CoreOrderRepository orders;
    private final RedisReservations reservations;
    private final WaitlistQualification waitlist;

    public CoreOrderTransactionService(CoreOrderRepository orders, RedisReservations reservations,WaitlistQualification waitlist) {
        this.orders = orders;
        this.reservations = reservations;
        this.waitlist=waitlist;
    }

    @Transactional(rollbackFor = Exception.class)
    public OrderProcess consume(Reservation r) {
        OrderProcess p;
        try(var timing=ConsumeObservation.phase(ConsumeObservation.Phase.ORDER_LOCK)) {
            p=orders.lock(r);timing.returned();
        }
        if (!"PENDING".equals(p.getStatus())) return p;
        if (System.currentTimeMillis() >= p.getValidUntilMs()) {
            orders.cancel(p, "处理超时，已取消本次抢券");
        } else {
            // A Redis outage or missing reservation causes rollback/retry, never an immediate refund.
            try(var timing=ConsumeObservation.phase(ConsumeObservation.Phase.RESERVATION_CHECK)) {
                if (!reservations.valid(r)) throw new IllegalStateException("原预扣无法验证，等待恢复或对账");
                timing.returned();
            }
            if("WAITLIST".equals(r.getSource())) {
                try { waitlist.verify(r); }
                catch(WaitlistQualification.Rejected e) { orders.cancel(p,e.getMessage());return p; }
            }
            if (!orders.deduct(p.getVoucherId())) {
                orders.cancel(p, "正式库存不足，已取消本次抢券");
            } else {
                orders.createOrder(p);
            }
        }
        return p;
    }

    @Transactional(rollbackFor = Exception.class)
    public OrderProcess cancel(Reservation r, boolean expiredOnly) {
        OrderProcess p = orders.lock(r);
        if ("PENDING".equals(p.getStatus())
                && (!expiredOnly || System.currentTimeMillis() >= p.getValidUntilMs())) {
            orders.cancel(p, expiredOnly ? "处理超时，已取消本次抢券" : "用户取消本次抢券");
        }
        return p;
    }

    @Transactional(rollbackFor = Exception.class)
    public Integer prepareStock(long voucherId) {
        Map<String, Object> row = orders.lockStock(voucherId);
        if (reservations.hasStock(voucherId)) {
            orders.markInitialized(voucherId);
            return null;
        }
        if (((Number) row.get("core_redis_initialized")).intValue() != 0 || orders.hasOrders(voucherId)) {
            throw new XyqgFrameException("库存数据缺失，已暂停抢券，等待人工核对恢复");
        }
        // Commit the durable guard BEFORE initializing Redis. A crash in the gap
        // deliberately fails closed instead of silently reissuing inventory.
        orders.markInitialized(voucherId);
        return ((Number) row.get("stock")).intValue();
    }
}
