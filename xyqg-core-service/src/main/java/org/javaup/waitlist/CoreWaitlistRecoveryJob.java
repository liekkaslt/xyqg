package org.javaup.waitlist;

import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** One voucher per tick, bounded allocations; Redis atomically chooses each FIFO winner across instances. */
@Component
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreWaitlistRecoveryJob {
    private static final Logger log=LoggerFactory.getLogger(CoreWaitlistRecoveryJob.class);
    private final CoreOrderRepository orders;
    private final RedisWaitlistStore store;
    private final ISeckillVoucherService vouchers;
    private final CoreWaitlistCoordinator coordinator;
    private final WaitlistProperties props;
    private long cursor;
    public CoreWaitlistRecoveryJob(CoreOrderRepository orders,RedisWaitlistStore store,ISeckillVoucherService vouchers,
                                   CoreWaitlistCoordinator coordinator,WaitlistProperties props) {
        this.orders=orders;this.store=store;this.vouchers=vouchers;this.coordinator=coordinator;this.props=props;
    }
    @Scheduled(initialDelay=5000,fixedDelayString="${seckill.waitlist.recovery-delay-millis:1000}")
    public void recover() {
        try {
            var ids=orders.voucherIds(cursor,1);if(ids.isEmpty()){cursor=0;return;}
            long voucher=ids.get(0);cursor=voucher;
            try {
                if(store.waiting(voucher)==0)return;
                var window=RedisReservations.window(vouchers.queryByVoucherId(voucher));
                for(int i=0;i<props.getAllocationBatchSize();i++) {
                    var allocation=store.allocate(voucher,window);
                    if(allocation.reservation()!=null)coordinator.dispatch(allocation.reservation());
                    if("EMPTY".equals(allocation.code()))break;
                    if(!java.util.Set.of("ALLOCATED","CLEANED").contains(allocation.code())) {coordinator.corrupt(voucher);break;}
                }
            } catch(RedisReservations.CorruptReservationException e) { coordinator.corrupt(voucher); }
        } catch(Exception e) { log.warn("CORE_WAITLIST_RECOVERY_RETRY; existing requests retained: {}",e.getMessage()); }
    }
}
