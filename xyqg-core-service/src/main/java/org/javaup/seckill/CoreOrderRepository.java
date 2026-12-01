package org.javaup.seckill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.javaup.id.OrderIdTime;
import org.javaup.mapper.*;
import org.javaup.entity.SeckillVoucher;
import org.javaup.orders.CoreVoucherOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;
import java.time.*;
import java.util.List;
import java.util.Map;

@Repository
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreOrderRepository {
    private final CoreOrderProcessMapper processes;
    private final CoreStockMapper stocks;
    private final CoreOrderMapper orders;
    private final CoreUserOrderIndexMapper index;
    public CoreOrderRepository(CoreOrderProcessMapper processes,CoreStockMapper stocks,CoreOrderMapper orders,CoreUserOrderIndexMapper index) {
        this.processes=processes;this.stocks=stocks;this.orders=orders;this.index=index;
    }
    public OrderProcess find(long id) { return processes.selectById(id); }
    public OrderProcess latest(long userId,long voucherId) {
        return processes.selectList(new LambdaQueryWrapper<OrderProcess>().eq(OrderProcess::getUserId,userId)
                .eq(OrderProcess::getVoucherId,voucherId).orderByDesc(OrderProcess::getOrderId).last("LIMIT 1"))
                .stream().findFirst().orElse(null);
    }
    public OrderProcess lock(Reservation r) {
        processes.insertPending(r);
        OrderProcess p=processes.lockByOrderId(Long.parseLong(r.getOrderId()));
        if(p==null || !Long.toString(p.getTraceId()).equals(r.getTraceId())
                || !Long.toString(p.getUserId()).equals(r.getUserId()) || !Long.toString(p.getVoucherId()).equals(r.getVoucherId()))
            throw new IllegalArgumentException("订单与预扣流水归属不匹配");
        return p;
    }
    public boolean deduct(long voucherId) {
        try(var timing=org.javaup.observability.ConsumeObservation.phase(org.javaup.observability.ConsumeObservation.Phase.STOCK_DEDUCT)) {
            boolean deducted=stocks.update(null,new UpdateWrapper<SeckillVoucher>().eq("voucher_id",voucherId).gt("stock",0)
                    .setSql("stock=stock-1,update_time=CURRENT_TIMESTAMP"))==1;
            timing.returned();return deducted;
        }
    }
    public void createOrder(OrderProcess p) {
        LocalDateTime issued=LocalDateTime.ofInstant(OrderIdTime.issuedAt(p.getOrderId()),OrderIdTime.ZONE);
        CoreVoucherOrder order=new CoreVoucherOrder();
        order.setId(p.getOrderId());order.setUserId(p.getUserId());order.setVoucherId(p.getVoucherId());
        order.setTraceId(p.getTraceId());order.setCreateTime(issued);
        if(orders.insert(order)!=1 || index.insert(p.getUserId(),p.getOrderId(),p.getVoucherId(),issued)!=1)
            throw new IllegalStateException("订单或用户索引写入失败");
        if(processes.update(null,new UpdateWrapper<OrderProcess>().eq("order_id",p.getOrderId()).eq("status","PENDING")
                .set("status","CREATED").set("redis_synced",0).setSql("updated_at=CURRENT_TIMESTAMP"))!=1)
            throw new IllegalStateException("订单处理状态发生冲突");
        p.setStatus("CREATED");
    }
    public void cancel(OrderProcess p,String reason) {
        if(processes.update(null,new UpdateWrapper<OrderProcess>().eq("order_id",p.getOrderId()).eq("status","PENDING")
                .set("status","CANCELED").set("release_status","PENDING").set("reason",reason).set("redis_synced",0)
                .setSql("updated_at=CURRENT_TIMESTAMP"))!=1) throw new IllegalStateException("订单处理状态发生冲突");
        p.setStatus("CANCELED");p.setReleaseStatus("PENDING");p.setReason(reason);
    }
    public void synced(OrderProcess p) {
        var update=new UpdateWrapper<OrderProcess>().eq("order_id",p.getOrderId()).eq("status",p.getStatus())
                .set("redis_synced",1).setSql("updated_at=CURRENT_TIMESTAMP");
        if("CANCELED".equals(p.getStatus())) update.set("release_status","DONE");
        processes.update(null,update);
    }
    public void retrySync(long orderId,long retryMillis) {
        processes.update(null,new UpdateWrapper<OrderProcess>().eq("order_id",orderId).set("next_sync_at",
                LocalDateTime.ofInstant(Instant.ofEpochMilli(System.currentTimeMillis()+retryMillis),OrderIdTime.ZONE)));
    }
    public List<OrderProcess> unsynced(int limit) {
        if(limit<1) throw new IllegalArgumentException("批次大小必须为正数");
        return processes.selectList(new QueryWrapper<OrderProcess>().eq("redis_synced",0).ne("status","PENDING")
                .apply("next_sync_at<=CURRENT_TIMESTAMP").orderByAsc("next_sync_at","order_id").last("LIMIT "+limit));
    }
    public List<Long> voucherIds(long after,int limit) { return stocks.voucherIds(after,limit); }
    public Map<String,Object> lockStock(long voucherId) { return stocks.lockStock(voucherId); }
    public void markInitialized(long voucherId) {
        stocks.update(null,new UpdateWrapper<SeckillVoucher>().eq("voucher_id",voucherId).set("core_redis_initialized",1));
    }
    public boolean hasOrders(long voucherId) { return !index.findByVoucher(voucherId).isEmpty(); }
    /** Terminal decisions and the actual monthly order must agree before Redis inventory is changed. */
    public void verifyTerminal(OrderProcess expected) {
        OrderProcess current=find(expected.getOrderId());
        if(current==null || current.getTraceId()!=expected.getTraceId() || current.getUserId()!=expected.getUserId()
                || current.getVoucherId()!=expected.getVoucherId() || !current.getStatus().equals(expected.getStatus()))
            throw new IllegalStateException("处理流水归属或状态发生冲突");
        CoreVoucherOrder order=orders.selectById(current.getOrderId());
        if("CREATED".equals(current.getStatus())) {
            if(order==null || !java.util.Objects.equals(order.getUserId(),current.getUserId())
                    || !java.util.Objects.equals(order.getVoucherId(),current.getVoucherId())
                    || !java.util.Objects.equals(order.getTraceId(),current.getTraceId())
                    || !java.util.Objects.equals(order.getStatus(),1))
                throw new IllegalStateException("成单流水与正式订单不一致，等待核对");
        } else if(!"CANCELED".equals(current.getStatus()) || order!=null) {
            throw new IllegalStateException("取消流水与正式订单不一致，等待核对");
        }
    }
}
