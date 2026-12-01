package org.javaup.reconciliation;

import org.javaup.mapper.*;
import org.javaup.orders.CoreVoucherOrder;
import org.javaup.seckill.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Objects;

@Service
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class ReconcileTransactions {
    private final CoreOrderRepository repository;
    private final CoreOrderProcessMapper processes;
    private final CoreOrderMapper orders;
    private final CoreUserOrderIndexMapper indexes;
    private final RedisReservations redis;
    public ReconcileTransactions(CoreOrderRepository repository,CoreOrderProcessMapper processes,CoreOrderMapper orders,
                                 CoreUserOrderIndexMapper indexes,RedisReservations redis) {
        this.repository=repository;this.processes=processes;this.orders=orders;this.indexes=indexes;this.redis=redis;
    }
    public static boolean matches(OrderProcess p,CoreVoucherOrder order) {
        return order!=null && Objects.equals(order.getId(),p.getOrderId()) && Objects.equals(order.getUserId(),p.getUserId())
                && Objects.equals(order.getVoucherId(),p.getVoucherId()) && Objects.equals(order.getTraceId(),p.getTraceId())
                && Objects.equals(order.getStatus(),1);
    }
    @Transactional(rollbackFor=Exception.class)
    public OrderProcess verifyAndRepairIndex(long orderId) {
        OrderProcess p=processes.lockByOrderId(orderId);
        if(p==null) throw new ReconciliationConflict("正式订单缺少处理流水，需人工核对");
        CoreVoucherOrder order=orders.selectById(orderId);
        if("CREATED".equals(p.getStatus())) {
            if(!matches(p,order)) throw new ReconciliationConflict("成单流水与月表订单不一致，需人工核对");
            indexes.insertIfAbsent(p.getUserId(),p.getOrderId(),p.getVoucherId(),order.getCreateTime());
            var row=indexes.findRow(p.getUserId(),p.getOrderId());
            if(row==null || row.getVoucherId()!=p.getVoucherId() || !Objects.equals(row.getCreateTime(),order.getCreateTime()))
                throw new ReconciliationConflict("用户索引与正式订单冲突，已保留原记录");
        } else if(order!=null) throw new ReconciliationConflict("非成单流水存在正式订单，需人工核对");
        return p;
    }
    @Transactional(rollbackFor=Exception.class)
    public OrderProcess cancelExpired(Reservation r) {
        // Same row lock as consumption; re-read after obtaining it, never act on a scan snapshot.
        OrderProcess p=repository.lock(r);
        if(p.getReservedAtMs()!=r.getReservedAtMs() || p.getValidUntilMs()!=r.getValidUntilMs())
            throw new ReconciliationConflict("预扣时间与数据库原流水不一致");
        CoreVoucherOrder order=orders.selectById(p.getOrderId());
        if("CREATED".equals(p.getStatus())) {
            if(!matches(p,order)) throw new ReconciliationConflict("成单流水与正式订单冲突");
            return p;
        }
        if(order!=null) throw new ReconciliationConflict("取消前发现正式订单，已停止释放");
        if("PENDING".equals(p.getStatus()) && System.currentTimeMillis()>=p.getValidUntilMs()) {
            if(!redis.valid(r)) throw new ReconciliationConflict("原预扣无法验证，已停止释放");
            repository.cancel(p,"处理超时，对账任务取消本次抢券");
        }
        return p;
    }
}
