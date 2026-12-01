package org.javaup.reminder;

import org.h2.jdbcx.JdbcDataSource;
import org.javaup.activity.*;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.mapper.*;
import org.javaup.persistence.MyBatisTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReminderIntegrationTest {
    JdbcTemplate db;CorePhysicalDatabase physical;ReminderMapper real,mapper;ActivityNoticeMapper notices;
    TransactionTemplate transaction;ReminderTransactions tx;NoticeService inbox;SalePlanGate gate;NoticeSignal signal;
    ActivityRepository activities;ActivityRedisCache cache;ActivityQueryService local;ReminderProperties props;
    @BeforeAll void init() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:reminder_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=2000");db=new JdbcTemplate(ds);
        db.execute("CREATE TABLE tb_voucher(id BIGINT PRIMARY KEY,title VARCHAR(255),status INT)");
        db.execute("CREATE TABLE tb_seckill_voucher(voucher_id BIGINT PRIMARY KEY,stock INT,begin_time TIMESTAMP(3),end_time TIMESTAMP(3),detail_version BIGINT DEFAULT 1,update_time TIMESTAMP)");
        physical=new CorePhysicalDatabase(ds);new ReminderSchema(physical).prepare(false);
        var sessions=MyBatisTestSupport.sessions(ds);sessions.getConfiguration().addMapper(ActivityNoticeMapper.class);
        real=sessions.getMapper(ReminderMapper.class);notices=sessions.getMapper(ActivityNoticeMapper.class);
        transaction=new TransactionTemplate(new DataSourceTransactionManager(ds));
    }
    @BeforeEach void reset() {
        for(String name:List.of("tb_activity_notice","tb_notice_user_cursor","tb_activity_subscription","tb_activity_reminder_task","tb_seckill_voucher","tb_voucher"))db.update("DELETE FROM "+name);
        mapper=mock(ReminderMapper.class,delegatesTo(real));gate=mock(SalePlanGate.class);signal=mock(NoticeSignal.class);
        activities=mock(ActivityRepository.class);cache=mock(ActivityRedisCache.class);local=mock(ActivityQueryService.class);props=new ReminderProperties();props.setBatchSize(2);
        tx=proxy(new ReminderTransactions(mapper,activities,cache,local,gate,physical,signal,props));
        inbox=proxy(new NoticeService(notices,signal));
    }
    @SuppressWarnings("unchecked") <T>T proxy(T target) {
        var proxy=new ProxyFactory(target);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transaction.getTransactionManager(),new AnnotationTransactionAttributeSource()));return (T)proxy.getProxy();
    }
    void plan(long id) {
        db.update("INSERT INTO tb_voucher(id,title,status) VALUES(?, ?,1)",id,"活动"+id);
        db.update("INSERT INTO tb_seckill_voucher(voucher_id,stock,begin_time,end_time) VALUES(?,100,?,?)",id,LocalDateTime.now().plusHours(1),LocalDateTime.now().plusHours(2));
        real.ensureTask(id);real.markPlanSynced(id,1);
    }
    ReminderTask task(long id,long version){return real.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ReminderTask>().eq("voucher_id",id).eq("sale_version",version)).get(0);}
    void due(long id) {
        db.update("UPDATE tb_seckill_voucher SET begin_time=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE voucher_id=?",id);
        db.update("UPDATE tb_activity_reminder_task SET trigger_time=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)),next_run_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE voucher_id=?",id);
    }
    String claim(long id){String token=UUID.randomUUID().toString();assertEquals(1,real.claimRun(id,token,30));return token;}
    int count(String name){return db.queryForObject("SELECT COUNT(*) FROM "+name,Integer.class);}
    @Test void duplicateSubscriptionIsOneRowAndCancelCanRejoinBeforeCutoff() {
        plan(42);tx.subscription(42,1001,true);tx.subscription(42,1001,true);assertEquals(1,count("tb_activity_subscription"));
        tx.subscription(42,1001,false);assertFalse(real.subscribed(42,1001));tx.subscription(42,1001,true);assertTrue(real.subscribed(42,1001));
        due(42);assertThrows(RuntimeException.class,()->tx.subscription(42,1002,true));assertEquals(1,count("tb_activity_subscription"));
    }
    @Test void disablingNewSubscriptionsPreservesExistingStatusAndCancellation() {
        plan(42);tx.subscription(42,1001,true);props.setEnabled(false);
        tx.subscription(42,1001,true);assertThrows(RuntimeException.class,()->tx.subscription(42,1002,true));
        tx.subscription(42,1001,false);assertFalse(real.subscribed(42,1001));
    }
    @Test void oneBoundedBatchCommitsNoticesAndCursorThenFreshWorkerResumes() {
        plan(42);for(long u:List.of(1001L,1002L,1003L))tx.subscription(42,u,true);due(42);long id=task(42,1).getId();
        tx.batch(id,claim(id));var first=real.selectById(id);assertTrue(first.isFrozen());assertEquals("READY",first.getStatus());assertEquals(2,count("tb_activity_notice"));
        tx.batch(id,claim(id));assertEquals(3,count("tb_activity_notice"));assertEquals("DONE",real.selectById(id).getStatus());
        assertEquals(0,real.claimRun(id,UUID.randomUUID().toString(),30));assertEquals(first.getMaxSubscriptionId(),real.selectById(id).getLastSubscriptionId());
        assertEquals(100,db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class));
    }
    @Test void failedCursorOwnershipRollsBackAllNoticesAndDeliverySequences() {
        plan(42);tx.subscription(42,1001,true);due(42);long id=task(42,1).getId();String token=claim(id);
        doReturn(0).when(mapper).advance(anyLong(),anyString(),anyLong(),anyBoolean());
        assertThrows(RuntimeException.class,()->tx.batch(id,token));assertEquals(0,count("tb_activity_notice"));assertEquals(0,count("tb_notice_user_cursor"));
        assertEquals(0,real.selectById(id).getLastSubscriptionId());assertFalse(real.selectById(id).isFrozen());verifyNoInteractions(signal);
    }
    @Test void expiredOldWorkerCannotWriteAfterAnotherWorkerClaimsTheTask() {
        plan(42);tx.subscription(42,1001,true);due(42);long id=task(42,1).getId();String old=claim(id);
        db.update("UPDATE tb_activity_reminder_task SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",id);
        String current=claim(id);assertThrows(RuntimeException.class,()->tx.batch(id,old));assertEquals(0,count("tb_activity_notice"));
        tx.batch(id,current);assertEquals(1,count("tb_activity_notice"));
    }
    @Test void repeatedMessagesWakePersistedTaskButNeverDuplicateMessagesOrReopenDoneTask() {
        plan(42);tx.subscription(42,1001,true);var t=task(42,1);
        tx.wake(t.getId(),42,1);assertEquals("WAITING",real.selectById(t.getId()).getStatus());assertTrue(real.runnable(10).isEmpty());
        due(42);tx.wake(t.getId(),42,1);tx.wake(t.getId(),42,1);tx.batch(t.getId(),claim(t.getId()));
        tx.wake(t.getId(),42,1);assertEquals("DONE",real.selectById(t.getId()).getStatus());assertEquals(1,count("tb_activity_notice"));
    }
    @Test void rescheduleKeepsSubscriptionsAndObsoletesTheOldVersion() {
        plan(42);tx.subscription(42,1001,true);long old=task(42,1).getId();
        var updated=tx.reschedule(42,new ReminderTransactions.Change(1,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4)));
        assertEquals(2,updated.getSaleVersion());assertEquals(2,updated.getDetailVersion());assertTrue(real.subscribed(42,1001));
        assertEquals("OBSOLETE",real.selectById(old).getStatus());assertEquals("WAITING",task(42,2).getStatus());
        tx.wake(old,42,1);assertEquals(0,count("tb_activity_notice"));verify(activities).addTask(42,2,"INVALIDATE");
    }
    @Test void rescheduleRollbackRetainsOldPlanAndSyncCanSafelyReopenItsGate() {
        plan(42);doThrow(new IllegalStateException("cache task failed")).when(activities).addTask(anyLong(),anyLong(),anyString());
        assertThrows(RuntimeException.class,()->tx.reschedule(42,new ReminderTransactions.Change(1,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4))));
        assertEquals(1,real.plan(42).getSaleVersion());assertEquals(1,count("tb_activity_reminder_task"));
        verify(gate).beginChange(any(),anyString());tx.syncPlan(42);
        verify(gate).activate(argThat(p->p.getSaleVersion()==1),isNull());
    }
    @Test void oldVersionAndStartedPlansCannotBeRescheduled() {
        plan(42);assertThrows(RuntimeException.class,()->tx.reschedule(42,new ReminderTransactions.Change(2,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4))));
        due(42);assertThrows(RuntimeException.class,()->tx.reschedule(42,new ReminderTransactions.Change(1,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4))));verifyNoInteractions(gate);
    }
    @Test void finishedMigrationRefusesToReplaceLostNotificationHistory() {
        db.execute("DROP TABLE tb_activity_notice");
        try {assertThrows(IllegalStateException.class,()->new ReminderSchema(physical).prepare(false));}
        finally {physical.mapper().createNotice(false);}
    }
    @Test void inboxIsPrivateReadIsIdempotentAndDeliveryCursorIsSeparateFromNoticeId() {
        plan(42);for(long u:List.of(1001L,1002L))tx.subscription(42,u,true);due(42);long id=task(42,1).getId();tx.batch(id,claim(id));
        var page=inbox.page(1001,null,0L,20);assertEquals(1,page.items().size());var item=page.items().get(0);
        assertEquals(1,item.getSequence());assertEquals("1",inbox.summary(1001).latestSequence());assertEquals(1,inbox.summary(1001).unread());
        assertTrue(inbox.page(1003,null,null,20).items().isEmpty());assertThrows(RuntimeException.class,()->inbox.read(1002,item.getId()));
        inbox.read(1001,item.getId());inbox.read(1001,item.getId());assertEquals(0,inbox.summary(1001).unread());
        assertTrue(inbox.page(1001,null,1L,20).items().isEmpty());assertEquals(1,inbox.page(1001,null,null,20).items().size());
    }
    @Test void aFailedBatchCanBeRetriedWithoutExtraNotificationsOrSequenceIncrements() {
        plan(42);tx.subscription(42,1001,true);due(42);long id=task(42,1).getId();tx.batch(id,claim(id));
        db.update("UPDATE tb_activity_reminder_task SET status='READY',last_subscription_id=0,lease_until=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        tx.batch(id,claim(id));assertEquals(1,count("tb_activity_notice"));assertEquals(1L,db.queryForObject("SELECT delivery_sequence FROM tb_notice_user_cursor",Long.class));
    }
    @Test void sameUsersSequenceCommitsInOrderAcrossConcurrentActivityTasks() throws Exception {
        plan(42);plan(43);var first=real.plan(42);var second=real.plan(43);
        var inserted=new CountDownLatch(1);var release=new CountDownLatch(1);var attempting=new CountDownLatch(1);
        var executor=Executors.newFixedThreadPool(2);
        try {
            var a=executor.submit(()->transaction.executeWithoutResult(s->{
                real.ensureNoticeUsers(List.of(1001L));real.advanceNoticeSequences(first,List.of(1001L));real.insertNotices(first,List.of(1001L));inserted.countDown();
                try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("release timeout");}catch(InterruptedException e){throw new RuntimeException(e);}
            }));
            assertTrue(inserted.await(2,TimeUnit.SECONDS));
            var b=executor.submit(()->transaction.executeWithoutResult(s->{
                attempting.countDown();real.ensureNoticeUsers(List.of(1001L));real.advanceNoticeSequences(second,List.of(1001L));real.insertNotices(second,List.of(1001L));
            }));
            assertTrue(attempting.await(2,TimeUnit.SECONDS));Thread.sleep(100);assertFalse(b.isDone());
            assertEquals("0",inbox.summary(1001).latestSequence());release.countDown();a.get(5,TimeUnit.SECONDS);b.get(5,TimeUnit.SECONDS);
            var rows=inbox.page(1001,null,0L,20).items();assertEquals(List.of(1L,2L),rows.stream().map(ActivityNotice::getSequence).toList());
            assertEquals(43,inbox.page(1001,null,1L,20).items().get(0).getVoucherId());
        }finally{release.countDown();executor.shutdownNow();executor.awaitTermination(5,TimeUnit.SECONDS);}
    }
    @Test void freezeWaitsForAnAcceptedUncommittedSubscription() throws Exception {
        plan(42);var begin=LocalDateTime.now().plusSeconds(2);
        db.update("UPDATE tb_seckill_voucher SET begin_time=? WHERE voucher_id=42",begin);
        db.update("UPDATE tb_activity_reminder_task SET trigger_time=?,next_run_at=? WHERE voucher_id=42",begin,begin);
        long id=task(42,1).getId();var writing=new CountDownLatch(1);var release=new CountDownLatch(1);var executor=Executors.newFixedThreadPool(2);
        doAnswer(call->{writing.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("subscription timeout");return real.subscribe(42,1001,true);}).when(mapper).subscribe(42,1001,true);
        try {
            var signup=executor.submit(()->tx.subscription(42,1001,true));assertTrue(writing.await(2,TimeUnit.SECONDS));
            long target=begin.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()+20;
            while(System.currentTimeMillis()<target)Thread.sleep(10);
            String token=claim(id);var batch=executor.submit(()->tx.batch(id,token));Thread.sleep(100);assertFalse(batch.isDone());
            release.countDown();signup.get(5,TimeUnit.SECONDS);batch.get(5,TimeUnit.SECONDS);assertEquals(1,count("tb_activity_notice"));
        }finally{release.countDown();executor.shutdownNow();executor.awaitTermination(5,TimeUnit.SECONDS);}
    }
    @Test void lateSendAcknowledgementCannotClaimAnotherSendersOwnership() {
        plan(42);long id=task(42,1).getId();String old=UUID.randomUUID().toString(),current=UUID.randomUUID().toString();
        assertEquals(1,real.claimSend(id,old,30));db.update("UPDATE tb_activity_reminder_task SET send_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",id);
        assertEquals(1,real.claimSend(id,current,30));assertEquals(0,real.sent(id,old));assertEquals(1,real.sent(id,current));
        due(42);assertTrue(real.runnable(10).contains(id));assertEquals(0,count("tb_activity_notice"));
    }
}
