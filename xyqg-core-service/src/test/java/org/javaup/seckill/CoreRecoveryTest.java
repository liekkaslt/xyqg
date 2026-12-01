package org.javaup.seckill;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.execute.RateLimitHandler;
import org.javaup.service.ISeckillAccessTokenService;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoreRecoveryTest {
    @Test void uncertainSendKeepsOriginalReservation() throws Exception {
        var sender = mock(OrderMessageSender.class);
        var redis = mock(RedisReservations.class);
        var service = new CoreSeckillService(mock(CoreOrderRepository.class),
                mock(CoreOrderTransactionService.class), mock(CoreOrderSettlement.class),
                redis, sender, mock(ISeckillAccessTokenService.class), mock(RateLimitHandler.class),
                mock(ISeckillVoucherService.class), mock(SeckillEligibilityService.class),
                mock(SnowflakeIdGenerator.class));
        Reservation r = CoreOrderTransactionTest.reservation(1);
        when(sender.send(r)).thenThrow(new java.util.concurrent.TimeoutException());
        assertEquals("UNKNOWN", service.dispatch(r));
        verifyNoInteractions(redis);
    }

    @Test void committedCancellationRemainsRetryableWhenRedisFails() {
        var orders = mock(CoreOrderRepository.class);
        var redis = mock(RedisReservations.class);
        var props = new CoreSeckillProperties();
        var settlement = new CoreOrderSettlement(orders, CoreSettlementTestSupport.coordinator(redis), props, new SimpleMeterRegistry());
        OrderProcess p = new OrderProcess();
        p.setOrderId(1); p.setStatus("CANCELED");
        when(redis.settleWithWaitlist(p,null)).thenThrow(new IllegalStateException("connection lost"));
        settlement.synchronize(p);
        verify(orders, never()).synced(any());
        verify(orders).retrySync(1, props.getResendMillis());
        doReturn(new RedisReservations.SettlementOutcome("DONE",null,null)).when(redis).settleWithWaitlist(p,null);
        settlement.synchronize(p);
        verify(orders).synced(p);
    }

    @Test void freshJobResendsOriginalRequestAfterRestart() {
        var orders = mock(CoreOrderRepository.class);
        var redis = mock(RedisReservations.class);
        var transactions = mock(CoreOrderTransactionService.class);
        var settlement = mock(CoreOrderSettlement.class);
        var service = mock(org.javaup.recovery.BackgroundOrderDispatcher.class);
        var props = new CoreSeckillProperties();
        Reservation r = CoreOrderTransactionTest.reservation(9);
        when(orders.unsynced(anyInt())).thenReturn(List.of());
        when(orders.voucherIds(0, 1)).thenReturn(List.of(42L));
        when(redis.due(42, props.getRecoveryBatchSize())).thenReturn(Set.of(r.getTraceId()));
        when(redis.get("42", r.getTraceId())).thenReturn(r);
        new CoreRecoveryJob(orders, redis, transactions, settlement, service, props).recover();
        verify(service).send(r);
        verify(transactions, never()).cancel(any(), anyBoolean());
    }

    @Test void malformedTraceCannotRedirectRecoveryToAnotherReservation() {
        var orders=mock(CoreOrderRepository.class);var redis=mock(RedisReservations.class);
        var transactions=mock(CoreOrderTransactionService.class);var settlement=mock(CoreOrderSettlement.class);
        var service=mock(org.javaup.recovery.BackgroundOrderDispatcher.class);var props=new CoreSeckillProperties();
        Reservation r=CoreOrderTransactionTest.reservation(9);
        when(orders.unsynced(anyInt())).thenReturn(List.of());when(orders.voucherIds(0,1)).thenReturn(List.of(42L));
        when(redis.due(42,props.getRecoveryBatchSize())).thenReturn(Set.of("ORIGINAL_TRACE"));
        when(redis.get("42","ORIGINAL_TRACE")).thenReturn(r);
        new CoreRecoveryJob(orders,redis,transactions,settlement,service,props).recover();
        verify(redis).postponeTrace("42","ORIGINAL_TRACE");verify(redis,never()).postpone(any());
        verifyNoInteractions(transactions,settlement,service);verify(orders,never()).find(anyLong());
    }

    @Test void expiredRequestIsCanceledBeforeAnyRelease() {
        var orders = mock(CoreOrderRepository.class);
        var redis = mock(RedisReservations.class);
        var transactions = mock(CoreOrderTransactionService.class);
        var settlement = mock(CoreOrderSettlement.class);
        var service = mock(org.javaup.recovery.BackgroundOrderDispatcher.class);
        var props = new CoreSeckillProperties();
        Reservation r = CoreOrderTransactionTest.reservation(10);
        r.setValidUntilMs(System.currentTimeMillis() - 1000);
        OrderProcess canceled = new OrderProcess();
        canceled.setOrderId(10); canceled.setStatus("CANCELED");
        when(orders.unsynced(anyInt())).thenReturn(List.of());
        when(orders.voucherIds(0,1)).thenReturn(List.of(42L));
        when(redis.due(42, props.getRecoveryBatchSize())).thenReturn(Set.of(r.getTraceId()));
        when(redis.get("42", r.getTraceId())).thenReturn(r);
        when(transactions.cancel(r, true)).thenReturn(canceled);
        new CoreRecoveryJob(orders, redis, transactions, settlement, service, props).recover();
        var sequence = inOrder(transactions, settlement);
        sequence.verify(transactions).cancel(r, true);
        sequence.verify(settlement).synchronize(canceled);
        verify(service, never()).send(any());
    }
}
