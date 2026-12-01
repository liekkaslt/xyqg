package org.javaup.waitlist;

import org.javaup.reconciliation.ReconcileRecords;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** MySQL terminal proof stays in CoreOrderSettlement. This component only enriches the Redis settlement. */
@Component
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreWaitlistCoordinator {
    private static final Logger log=LoggerFactory.getLogger(CoreWaitlistCoordinator.class);
    private final RedisReservations redis;
    private final RedisWaitlistStore waitlist;
    private final ISeckillVoucherService vouchers;
    private final OrderMessageSender sender;
    private final ReconcileRecords records;
    public CoreWaitlistCoordinator(RedisReservations redis,RedisWaitlistStore waitlist,ISeckillVoucherService vouchers,
                                   @org.springframework.beans.factory.annotation.Qualifier("backgroundOrderSender") OrderMessageSender sender,ReconcileRecords records) {
        this.redis=redis;this.waitlist=waitlist;this.vouchers=vouchers;this.sender=sender;this.records=records;
    }
    public String settle(OrderProcess p) {
        RedisReservations.Window window=null;
        boolean queueInvalid=false;
        if("CANCELED".equals(p.getStatus())) {
            try {
                if(waitlist.waiting(p.getVoucherId())>0)window=RedisReservations.window(vouchers.queryByVoucherId(p.getVoucherId()));
            } catch(RedisReservations.CorruptRedisStateException e) { queueInvalid=true; }
            catch(RuntimeException e) { log.warn("CORE_WAITLIST_POLICY_RETRY voucherId={}; normal release retained",p.getVoucherId()); }
        }
        var outcome=redis.settleWithWaitlist(p,window);
        if("DONE".equals(outcome.code()) && outcome.allocation()!=null)dispatch(outcome.allocation());
        boolean reported=true;
        if(queueInvalid || outcome.queueError()!=null)reported=reportQueue(p.getVoucherId());
        if(outcome.terminalError()!=null)reported=reportTerminal(p,outcome.terminalError()) && reported;
        // Redis may already be settled. Retain the database retry flag until its diagnostic is durable.
        return reported?outcome.code():"RETRY";
    }
    public void dispatch(Reservation r) {
        try { sender.send(r); }
        catch(Exception e) {
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            // Redis already contains the original IDs and pending member. A send failure never returns inventory.
            log.warn("CORE_WAITLIST_SEND_UNKNOWN orderId={} traceId={}",r.getOrderId(),r.getTraceId(),e);
        }
    }
    public void corrupt(long voucher) {
        reportQueue(voucher);
    }
    private boolean reportQueue(long voucher) {
        try {
            records.observe("WAITLIST_STATE_INVALID",voucher,0,0,null,"","候补结构异常，保留原记录等待人工核对");
            return true;
        } catch(RuntimeException e) { log.warn("CORE_WAITLIST_REPORT_RETRY voucherId={}",voucher,e);return false; }
    }
    private boolean reportTerminal(OrderProcess p,String role) {
        try {
            records.observe("WAITLIST_STATE_INVALID",p.getVoucherId(),p.getOrderId(),p.getTraceId(),p.getUserId(),"terminal",
                    "候补终态记录异常: "+role+"，按原订单核对，保留原记录");
            return true;
        } catch(RuntimeException e) { log.warn("CORE_WAITLIST_REPORT_RETRY orderId={}",p.getOrderId(),e);return false; }
    }
}
