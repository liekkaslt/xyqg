package org.javaup.seckill;

import org.javaup.reconciliation.ReconcileRecords;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.waitlist.*;
import static org.mockito.Mockito.mock;

public final class CoreSettlementTestSupport {
    private CoreSettlementTestSupport() { }
    public static CoreWaitlistCoordinator coordinator(RedisReservations redis) {
        return new CoreWaitlistCoordinator(redis,mock(RedisWaitlistStore.class),mock(ISeckillVoucherService.class),
                mock(OrderMessageSender.class),mock(ReconcileRecords.class));
    }
}
