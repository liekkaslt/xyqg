package org.javaup.seckill;

import org.javaup.exception.XyqgFrameException;
import org.javaup.execute.RateLimitHandler;
import org.javaup.reconciliation.ReconcileRecords;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.javaup.waitlist.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoreWaitlistTest {
    final RedisWaitlistStore store=mock(RedisWaitlistStore.class);
    final ISeckillVoucherService vouchers=mock(ISeckillVoucherService.class);
    final SeckillEligibilityService audience=mock(SeckillEligibilityService.class);
    final RateLimitHandler limits=mock(RateLimitHandler.class);
    final SnowflakeIdGenerator ids=mock(SnowflakeIdGenerator.class);
    final CoreSeckillService seckill=mock(CoreSeckillService.class);
    final WaitlistProperties props=new WaitlistProperties();
    CoreWaitlistService service() { return new CoreWaitlistService(store,vouchers,audience,limits,ids,seckill,props); }
    WaitlistEntry entry(String status) {
        var e=new WaitlistEntry();e.setUserId("1001");e.setVoucherId("42");e.setRegistrationId("9007199254742001");
        e.setOrderId("9007199254741001");e.setTraceId(e.getRegistrationId());e.setStatus(status);return e;
    }
    org.javaup.model.SeckillVoucherFullModel activity() {
        var v=new org.javaup.model.SeckillVoucherFullModel();v.setVoucherId(42L);v.setStatus(1);
        v.setBeginTime(LocalDateTime.now().minusHours(1));v.setEndTime(LocalDateTime.now().plusHours(1));return v;
    }
    @Test void existingSignupReturnsItsOriginalTicketWithoutGeneratingIdsOrTouchingInventory() {
        when(store.current(42,1001)).thenReturn(new RedisWaitlistStore.View(entry("WAITING"),3,7));
        var result=service().join(42,1001);assertEquals("WAITING",result.status());assertEquals(3,result.position());
        assertEquals("9007199254742001",result.registrationId());assertNull(result.orderId());verifyNoInteractions(ids,vouchers,audience);
    }
    @Test void newSignupChecksQualificationAndPreissuesStringIdsWithoutSubmittingAnOrder() {
        var activity=activity();when(vouchers.queryByVoucherId(42L)).thenReturn(activity);
        when(ids.nextId()).thenReturn(9007199254741001L,9007199254742001L);
        when(store.join(eq(42L),any(),any(),eq(1000))).thenAnswer(call-> {
            WaitlistEntry e=call.getArgument(1);e.setStatus("WAITING");return new RedisWaitlistStore.Change("JOINED",new RedisWaitlistStore.View(e,1,1),null);
        });
        var result=service().join(42,1001);assertEquals("9007199254742001",result.registrationId());assertNull(result.orderId());
        verify(audience).verifyUserLevel(activity,1001L);verify(ids,times(2)).nextId();verifyNoInteractions(seckill);
    }
    @Test void canceledSignupCanRejoinWithANewRegistration() {
        when(store.current(42,1001)).thenReturn(new RedisWaitlistStore.View(entry("CANCELED"),0,0));
        when(vouchers.queryByVoucherId(42L)).thenReturn(activity());when(ids.nextId()).thenReturn(901L,902L);
        when(store.join(eq(42L),any(),any(),anyInt())).thenAnswer(call->{var e=(WaitlistEntry)call.getArgument(1);e.setStatus("WAITING");return new RedisWaitlistStore.Change("JOINED",new RedisWaitlistStore.View(e,2,2),null);});
        assertEquals("902",service().join(42,1001).registrationId());
    }
    @Test void allocatedSignupReadsTheAuthoritativeExistingOrderAndNeverResubmits() {
        var e=entry("RESERVED");e.setAllocatedAtMs(1);
        when(store.current(42,1001)).thenReturn(new RedisWaitlistStore.View(e,0,2));
        when(seckill.query(42,9007199254741001L,1001)).thenReturn(new SeckillResult(e.getOrderId(),"42","CREATED",null,null));
        assertEquals("CREATED",service().current(42,1001).status());verifyNoInteractions(ids);
        verify(seckill,never()).submit(anyLong(),anyLong(),any());
    }
    @Test void cancelLosingAllocationReturnsProcessingInsteadOfPretendingItExited() {
        var e=entry("RESERVED");e.setAllocatedAtMs(1);
        when(store.cancel(42,1001,9007199254742001L)).thenReturn(new RedisWaitlistStore.View(e,0,0));
        when(seckill.query(42,9007199254741001L,1001)).thenReturn(new SeckillResult(e.getOrderId(),"42","PROCESSING",null,null));
        assertEquals("PROCESSING",service().cancel(42,1001,9007199254742001L).status());
    }
    @Test void returnedEntryMustMatchTheAuthenticatedUserAndVoucher() {
        var e=entry("WAITING");e.setUserId("1002");when(store.current(42,1001)).thenReturn(new RedisWaitlistStore.View(e,1,1));
        assertThrows(RedisReservations.CorruptRedisStateException.class,()->service().current(42,1001));
    }
    @Test void disablingNewSignupKeepsCurrentAndCancelAvailable() {
        props.setEnabled(false);assertThrows(XyqgFrameException.class,()->service().join(42,1001));
        assertNull(service().current(42,1001));assertNull(service().cancel(42,1001,1));verifyNoInteractions(ids);
    }
    @Test void metadataFailureStillAllowsSafeOriginalRelease() {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        when(store.waiting(42)).thenReturn(1L);when(vouchers.queryByVoucherId(42L)).thenThrow(new IllegalStateException("cache unavailable"));
        var p=new OrderProcess();p.setVoucherId(42);p.setStatus("CANCELED");
        when(redis.settleWithWaitlist(p,null)).thenReturn(new RedisReservations.SettlementOutcome("DONE",null,null));
        assertEquals("DONE",new CoreWaitlistCoordinator(redis,store,vouchers,sender,records).settle(p));
        verify(redis).settleWithWaitlist(p,null);verifyNoInteractions(sender);
    }
    @Test void failedSendRetainsTheNewReservationForRecoveryWithoutARefund() throws Exception {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        when(store.waiting(42)).thenReturn(1L);when(vouchers.queryByVoucherId(42L)).thenReturn(activity());
        var r=CoreOrderTransactionTest.reservation(99);var p=new OrderProcess();p.setVoucherId(42);p.setStatus("CANCELED");
        when(redis.settleWithWaitlist(eq(p),any())).thenReturn(new RedisReservations.SettlementOutcome("DONE",r,null));
        doThrow(new java.util.concurrent.TimeoutException()).when(sender).send(r);
        assertEquals("DONE",new CoreWaitlistCoordinator(redis,store,vouchers,sender,records).settle(p));
        verify(sender).send(r);verify(redis,never()).settle(any());verify(redis,never()).initialize(anyLong(),anyInt());
    }
    @Test void corruptQueueAndFailedReportingDoNotBlockAnOtherwiseSafeRelease() {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        when(store.waiting(42)).thenThrow(new RedisReservations.CorruptRedisStateException("wait-state"));
        doThrow(new IllegalStateException("report database unavailable")).when(records).observe(anyString(),anyLong(),anyLong(),anyLong(),any(),anyString(),anyString());
        var p=new OrderProcess();p.setVoucherId(42);p.setStatus("CANCELED");
        when(redis.settleWithWaitlist(p,null)).thenReturn(new RedisReservations.SettlementOutcome("DONE",null,null));
        assertEquals("RETRY",new CoreWaitlistCoordinator(redis,store,vouchers,sender,records).settle(p));
        var sequence=inOrder(redis,records);
        sequence.verify(redis).settleWithWaitlist(p,null);
        sequence.verify(records).observe(eq("WAITLIST_STATE_INVALID"),eq(42L),anyLong(),anyLong(),any(),anyString(),anyString());
    }
    @Test void confirmedWaiterReportsItsExactTerminalRecordEvenWithoutAWindow() {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        var p=new OrderProcess();p.setVoucherId(42);p.setOrderId(91);p.setTraceId(92);p.setUserId(1001);p.setStatus("CREATED");
        when(redis.settleWithWaitlist(p,null)).thenReturn(new RedisReservations.SettlementOutcome("DONE",null,null,"wait-state"));
        assertEquals("DONE",new CoreWaitlistCoordinator(redis,store,vouchers,sender,records).settle(p));
        verify(records).observe(eq("WAITLIST_STATE_INVALID"),eq(42L),eq(91L),eq(92L),eq(1001L),eq("terminal"),anyString());
        verifyNoInteractions(store,vouchers,sender);
    }
    @Test void failedTerminalReportKeepsDatabaseSyncRetryableAfterRedisAlreadySettled() {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        var p=new OrderProcess();p.setVoucherId(42);p.setOrderId(91);p.setStatus("CREATED");
        when(redis.settleWithWaitlist(p,null)).thenReturn(new RedisReservations.SettlementOutcome("DONE",null,null,"wait-state"));
        doThrow(new IllegalStateException("database unavailable")).when(records).observe(anyString(),anyLong(),anyLong(),anyLong(),any(),anyString(),anyString());
        var orders=mock(CoreOrderRepository.class);var properties=new CoreSeckillProperties();
        var coordinator=new CoreWaitlistCoordinator(redis,store,vouchers,sender,records);
        var settlement=new CoreOrderSettlement(orders,coordinator,properties,new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        assertEquals("RETRY",settlement.synchronizeResult(p));verify(orders,never()).synced(any());
        verify(orders).retrySync(91,properties.getResendMillis());
        doNothing().when(records).observe(anyString(),anyLong(),anyLong(),anyLong(),any(),anyString(),anyString());
        assertEquals("DONE",settlement.synchronizeResult(p));verify(orders).synced(p);
    }
    @Test void replayedReleaseDispatchesItsSavedHandoffEvenWhenNoWaitersRemain() throws Exception {
        var redis=mock(RedisReservations.class);var records=mock(ReconcileRecords.class);var sender=mock(OrderMessageSender.class);
        var p=new OrderProcess();p.setVoucherId(42);p.setStatus("CANCELED");var r=CoreOrderTransactionTest.reservation(99);
        when(redis.settleWithWaitlist(p,null)).thenReturn(new RedisReservations.SettlementOutcome("DONE",r,null));
        assertEquals("DONE",new CoreWaitlistCoordinator(redis,store,vouchers,sender,records).settle(p));verify(sender).send(r);
    }
    @Test void backgroundRecoveryAdvancesPastACorruptVoucherAndDispatchesTheNextVoucher() {
        var orders=mock(CoreOrderRepository.class);var coordinator=mock(CoreWaitlistCoordinator.class);
        when(orders.voucherIds(0,1)).thenReturn(List.of(42L));when(orders.voucherIds(42,1)).thenReturn(List.of(43L));
        when(store.waiting(42)).thenThrow(new RedisReservations.CorruptRedisStateException("wait-state"));when(store.waiting(43)).thenReturn(1L);
        when(vouchers.queryByVoucherId(43L)).thenReturn(activity());var r=CoreOrderTransactionTest.reservation(99);r.setVoucherId("43");
        when(store.allocate(eq(43L),any())).thenReturn(new RedisWaitlistStore.Allocation("ALLOCATED",r),new RedisWaitlistStore.Allocation("EMPTY",null));
        var job=new CoreWaitlistRecoveryJob(orders,store,vouchers,coordinator,props);job.recover();job.recover();
        verify(coordinator).corrupt(42);verify(coordinator).dispatch(r);
    }
    @Test void consumerQualificationSeparatesPermanentRejectionFromTransientFailure() {
        var r=CoreOrderTransactionTest.reservation(99);r.setSource("WAITLIST");r.setReservedAtMs(System.currentTimeMillis());
        var activity=activity();when(vouchers.queryByVoucherId(42L)).thenReturn(activity);
        var planRedis=mock(RedisReservations.class);when(planRedis.currentWindow(42)).thenReturn(RedisReservations.window(activity));
        var qualification=new WaitlistQualification(vouchers,audience,planRedis);
        assertDoesNotThrow(()->qualification.verify(r));
        doThrow(new SeckillEligibilityService.UserIneligibleException("不满足会员等级")).when(audience).verifyUserLevel(activity,1001L);
        assertThrows(WaitlistQualification.Rejected.class,()->qualification.verify(r));
        doThrow(new XyqgFrameException("会员规则配置错误")).when(audience).verifyUserLevel(activity,1001L);
        assertThrows(XyqgFrameException.class,()->qualification.verify(r));
    }
}
