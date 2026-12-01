package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.id.OrderIdTime;
import org.javaup.mapper.*;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.recovery.*;
import org.javaup.seckill.*;
import org.javaup.waitlist.WaitlistQualification;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.javaup.orders.MonthlyOrderTestSupport.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReplayIntegrationTest {
    HikariDataSource source;
    JdbcTemplate db;
    CorePhysicalDatabase physical;
    MonthlyOrderRuntime runtime;
    CoreOrderRepository orders;
    CoreOrderMapper monthly;
    CoreMessageFailureMapper failures;
    CoreReplayTaskMapper tasks;
    TransactionTemplate tx;
    RedisReservations redis;
    FailureRecords records;
    ReplayInspector inspector;
    ReplayRequests requests;
    CoreOrderTransactionService transactions;
    RecoveryProperties props;
    SimpleMeterRegistry metrics;
    RecoveryPermit permit;
    Map<Long,Reservation> reservations;
    HikariDataSource physicalSource(){return physical();}
    @BeforeAll void init() throws Exception {
        source=physicalSource();db=new JdbcTemplate(source);
        db.execute("CREATE TABLE tb_voucher_order(id BIGINT PRIMARY KEY,user_id BIGINT NOT NULL,voucher_id BIGINT NOT NULL,pay_type TINYINT DEFAULT 1,status TINYINT DEFAULT 1,reconciliation_status INT DEFAULT 1,create_time TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),pay_time TIMESTAMP NULL,use_time TIMESTAMP NULL,refund_time TIMESTAMP NULL,update_time TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),trace_id BIGINT)");
        db.execute("CREATE TABLE tb_seckill_voucher(voucher_id BIGINT PRIMARY KEY,stock INT,core_redis_initialized INT DEFAULT 1,update_time TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3))");
        db.execute("CREATE TABLE tb_order_process(order_id BIGINT PRIMARY KEY,trace_id BIGINT,user_id BIGINT,voucher_id BIGINT,status VARCHAR(16),release_status VARCHAR(16),reason VARCHAR(255),reserved_at_ms BIGINT,valid_until_ms BIGINT,redis_synced TINYINT DEFAULT 0,next_sync_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3))");
        physical=new CorePhysicalDatabase(source);
        var schema=new MonthlyOrderSchema(source,physical,Clock.systemUTC(),1);schema.prepare();
        physical.mapper().createReconcileIssue(physical.isMysql());physical.mapper().createReconcileCursor(physical.isMysql());new RecoverySchema(physical).prepare(false);
        runtime=new MonthlyOrderRuntime(schema,source,new MonthlyOrderProperties(),"replay_"+UUID.randomUUID().toString().replace("-",""));
        var sessions=MyBatisTestSupport.sessions(runtime.dataSource());
        orders=MyBatisTestSupport.orders(sessions);monthly=sessions.getMapper(CoreOrderMapper.class);
        failures=sessions.getMapper(CoreMessageFailureMapper.class);tasks=sessions.getMapper(CoreReplayTaskMapper.class);
        tx=new TransactionTemplate(new DataSourceTransactionManager(runtime.dataSource()));
    }
    @BeforeEach void reset(){
        for(String m:runtime.registeredMonths())db.update("DELETE FROM tb_voucher_order_"+m);
        for(String t:List.of("tb_core_replay_task","tb_core_message_failure","tb_core_reconcile_cursor","tb_order_process","tb_user_order_index_0","tb_user_order_index_1","tb_seckill_voucher"))db.update("DELETE FROM "+t);
        db.update("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(42,100)");
        metrics=new SimpleMeterRegistry();props=new RecoveryProperties();redis=mock(RedisReservations.class);permit=mock(RecoveryPermit.class);
        when(permit.acquire(anyString())).thenReturn(true);reservations=new ConcurrentHashMap<>();
        when(redis.valid(any())).thenAnswer(call->{Reservation r=call.getArgument(0);return reservations.containsKey(Long.parseLong(r.getTraceId()));});
        when(redis.snapshot(anyLong(),anyLong(),anyLong())).thenAnswer(call->{var r=reservations.get(call.<Long>getArgument(1));return new RedisReservations.Snapshot(r,r==null?"":r.getTraceId(),true,"100");});
        records=proxy(new FailureRecords(failures,new CoreSeckillProperties(),metrics));
        inspector=new ReplayInspector(orders,monthly,redis,new OrderRouteGuard(runtime));
        requests=proxy(new ReplayRequests(failures,tasks,inspector,props,tx.getTransactionManager()));
        transactions=proxy(new CoreOrderTransactionService(orders,redis,mock(WaitlistQualification.class)));
    }
    @SuppressWarnings("unchecked") <T>T proxy(T target){var p=new ProxyFactory(target);p.setProxyTargetClass(true);p.addAdvice(new TransactionInterceptor(tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));return (T)p.getProxy();}
    Reservation reservation(int n){
        long base=OrderIdTime.lowerBound(Instant.now());var r=new Reservation();r.setOrderId(Long.toString(base+n*2L));r.setTraceId(Long.toString(base+n*2L+1));
        r.setUserId(Long.toString(1000+n));r.setVoucherId("42");r.setStatus("RESERVED");r.setReservedAtMs(System.currentTimeMillis()-500);r.setValidUntilMs(System.currentTimeMillis()+120000);
        reservations.put(Long.parseLong(r.getTraceId()),r);return r;
    }
    MessageFailure observe(Reservation r){var f=records.record(ReservationCodec.encode(r).getBytes(StandardCharsets.UTF_8),"original-message",false,"模拟消费失败");failures.observe(f);return failures.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MessageFailure>().eq("order_id",r.getOrderId())).get(0);}
    ReplayTask request(Reservation r){var f=observe(r);requests.create(List.of(f.getId()),7);return tasks.byFailure(f.getId());}
    ReplayWorker worker(ReplaySender sender){return new ReplayWorker(tasks,failures,inspector,permit,sender,props,metrics);}
    void due(long id){db.update("UPDATE tb_core_replay_task SET next_run_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)),lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",id);}
    int count(String table){return db.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class);}
    int stock(){return db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class);}
    @Test void repeatFailureDoesNotReplaceTheOriginalBodyAndConflictsAreQuarantined(){
        var r=reservation(1);var f=observe(r);observe(r);assertEquals(1,count("tb_core_message_failure"));assertEquals(2,failures.selectById(f.getId()).getObservations());
        String original=f.getPayload();r.setUserId("9000");observe(r);var conflicted=failures.selectById(f.getId());assertTrue(conflicted.isPayloadConflict());assertEquals(original,conflicted.getPayload());assertEquals("MANUAL",inspector.inspect(conflicted).code());
    }
    @Test void malformedMessagesCannotCreateTasks(){
        var f=records.record("{invalid".getBytes(StandardCharsets.UTF_8),"bad",true,"无法解析");failures.observe(f);f=failures.selectList(null).get(0);
        assertTrue(f.isMalformed());assertEquals("MANUAL",requests.create(List.of(f.getId()),7).get(0).code());assertEquals(0,count("tb_core_replay_task"));assertEquals(100,stock());
    }
    @Test void nullBrokerBodyIsArchivedAsMalformedInsteadOfBlockingTheWholePage(){
        var f=records.record(null,"empty-message",true,"空消息");failures.observe(f);assertTrue(f.isMalformed());assertEquals(1,count("tb_core_message_failure"));
    }
    @Test void duplicateRequestsPreserveTaskKeyPausedFlagAndAttempts(){
        var r=reservation(2);var task=request(r);tasks.pause(task.getId(),true,7);
        var repeated=requests.create(List.of(task.getFailureId()),8);var saved=tasks.selectById(task.getId());
        assertEquals("EXISTING",repeated.get(0).code());assertEquals(task.getTaskKey(),saved.getTaskKey());assertTrue(saved.isPaused());assertEquals(0,saved.getAttempts());assertEquals(1,count("tb_core_replay_task"));
    }
    @Test void redisPreflightRunsBeforeTheTaskCreationTransaction(){
        var r=reservation(21);var f=observe(r);var checked=spy(inspector);
        doAnswer(call->{assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());return call.callRealMethod();}).when(checked).inspect(any());
        var creator=new ReplayRequests(failures,tasks,checked,props,tx.getTransactionManager());assertEquals("CREATED",creator.create(List.of(f.getId()),7).get(0).code());
    }
    @Test void failedTaskInsertRollsBackTheShortCreationTransaction(){
        var f=observe(reservation(22));var broken=mock(CoreReplayTaskMapper.class,org.mockito.AdditionalAnswers.delegatesTo(tasks));
        doAnswer(call->{tasks.ensure(call.getArgument(0),call.getArgument(1),call.getArgument(2),call.getArgument(3));throw new IllegalStateException("after task write");}).when(broken).ensure(anyLong(),anyLong(),anyString(),anyLong());
        var creator=new ReplayRequests(failures,broken,inspector,props,tx.getTransactionManager());assertThrows(RuntimeException.class,()->creator.create(List.of(f.getId()),7));assertEquals(0,count("tb_core_replay_task"));assertEquals(100,stock());
    }
    @Test void concurrentOperatorsCreateOnlyOneTaskAndKeepItsOriginalIdentity() throws Exception {
        var f=observe(reservation(23));var executor=Executors.newFixedThreadPool(8);
        try{
            var jobs=new ArrayList<Future<List<ReplayRequests.Requested>>>();for(int n=0;n<8;n++)jobs.add(executor.submit(()->requests.create(List.of(f.getId()),7)));
            var keys=new HashSet<String>();for(var job:jobs)keys.add(job.get(10,TimeUnit.SECONDS).get(0).taskId());assertEquals(1,keys.size());assertEquals(1,count("tb_core_replay_task"));assertEquals(100,stock());
        }finally{executor.shutdownNow();}
    }
    @Test void confirmationIsNotSuccessUntilMySqlHasCommittedAndDuplicateConsumptionDeductsOnce(){
        var r=reservation(3);var task=request(r);var sent=new ArrayList<Reservation>();var worker=worker((t,value)->{sent.add(value);return "new-broker-message";});
        worker.tick();var waiting=tasks.selectById(task.getId());assertEquals("VERIFYING",waiting.getStatus());assertEquals("CONFIRMED",waiting.getDeliveryStatus());assertEquals(100,stock());
        assertEquals(r.getOrderId(),sent.get(0).getOrderId());assertEquals(r.getTraceId(),sent.get(0).getTraceId());
        transactions.consume(sent.get(0));transactions.consume(sent.get(0));assertEquals(99,stock());due(task.getId());worker.tick();
        assertEquals("SUCCEEDED",tasks.selectById(task.getId()).getStatus());assertEquals(1,sent.size());assertEquals(1,count("tb_user_order_index_1")+count("tb_user_order_index_0"));
    }
    @Test void uncertainSendRetainsOriginalReservationAndLaterCommitClosesTaskWithoutResending(){
        var r=reservation(4);var task=request(r);var sender=mock(ReplaySender.class);
        try{when(sender.send(any(),any())).thenThrow(new TimeoutException("ack lost"));}catch(Exception e){throw new AssertionError(e);}
        var worker=worker(sender);worker.tick();assertEquals("UNKNOWN",tasks.selectById(task.getId()).getDeliveryStatus());assertEquals(100,stock());assertEquals("RESERVED",r.getStatus());
        transactions.consume(r);due(task.getId());worker.tick();assertEquals("SUCCEEDED",tasks.selectById(task.getId()).getStatus());
        try{verify(sender,times(1)).send(any(),any());}catch(Exception e){throw new AssertionError(e);}
    }
    @Test void cancellationAfterPreflightPreventsReplayAndRetainsPendingRelease(){
        var r=reservation(5);var task=request(r);transactions.cancel(r,false);worker((t,v)->{fail("canceled order must not be sent");return "";}).tick();
        assertEquals("SKIPPED",tasks.selectById(task.getId()).getStatus());assertEquals("PENDING",orders.find(Long.parseLong(r.getOrderId())).getReleaseStatus());assertEquals(100,stock());
    }
    @Test void cancellationRacingAfterSendStillWinsAgainstTheSharedConsumerTransaction(){
        var r=reservation(6);var task=request(r);var worker=worker((t,v)->{transactions.cancel(v,false);assertEquals("CANCELED",transactions.consume(v).getStatus());return "late-message";});
        worker.tick();due(task.getId());worker.tick();assertEquals("SKIPPED",tasks.selectById(task.getId()).getStatus());assertEquals(100,stock());assertNull(monthly.selectById(Long.parseLong(r.getOrderId())));
    }
    @Test void expiredReservationsAreNeverExtendedOrRecreated(){
        var r=reservation(7);var task=request(r);r.setValidUntilMs(System.currentTimeMillis()-1);
        db.update("UPDATE tb_core_message_failure SET payload=?,payload_hash=? WHERE id=?",ReservationCodec.encode(r),ReservationCodec.hash(ReservationCodec.encode(r)),task.getFailureId());
        worker((t,v)->{fail("expired order must not be sent");return "";}).tick();assertEquals("SKIPPED",tasks.selectById(task.getId()).getStatus());assertEquals(100,stock());
    }
    @Test void pausedTaskAlsoSuppressesTheAutomaticResenderAndResumeRechecksEligibility() throws Exception {
        var r=reservation(8);var task=request(r);requests.pause(task.getId(),true,7);var original=mock(OrderMessageSender.class);
        assertEquals("DEFERRED",new BackgroundOrderDispatcher(original,tasks,permit).send(r));verifyNoInteractions(original);
        worker((t,v)->{fail("paused task must not run");return "";}).tick();assertEquals(0,tasks.selectById(task.getId()).getAttempts());
        requests.pause(task.getId(),false,7);worker((t,v)->"resumed").tick();assertEquals(1,tasks.selectById(task.getId()).getAttempts());
    }
    @Test void lostLeaseCannotSaveReceiptOrDuplicateTheTaskClaim(){
        var task=request(reservation(9));assertEquals(1,tasks.claim(task.getId(),"old",30));assertEquals(0,tasks.claim(task.getId(),"other",30));
        due(task.getId());assertEquals(1,tasks.claim(task.getId(),"new",30));
        assertEquals(0,tasks.finish(task.getId(),"old","SUCCEEDED","CONFIRMED","old-message","stale",1000));assertEquals("new",tasks.selectById(task.getId()).getLeaseToken());
    }
    @Test void crashAfterAttemptLeavesAnUnknownDeliveryAndFreshWorkerUsesOriginalIds() throws Exception {
        var r=reservation(10);var task=request(r);tasks.claim(task.getId(),"crashed",30);assertEquals(1,tasks.attempt(task.getId(),"crashed"));assertEquals("UNKNOWN",tasks.selectById(task.getId()).getDeliveryStatus());due(task.getId());
        worker((t,v)->{assertEquals(r.getOrderId(),v.getOrderId());assertEquals(r.getTraceId(),v.getTraceId());return "retry";}).tick();assertEquals(2,tasks.selectById(task.getId()).getAttempts());assertEquals(100,stock());
    }
    @Test void maxAttemptsStopsFurtherDispatchWithoutRefundingOrReopeningTheOrder(){
        var r=reservation(11);var task=request(r);props.setMaxAttempts(1);var worker=worker((t,v)->"first");worker.tick();due(task.getId());worker.tick();
        assertEquals("VERIFYING",tasks.selectById(task.getId()).getStatus());assertEquals(1,tasks.selectById(task.getId()).getAttempts());assertEquals(100,stock());assertEquals("RESERVED",r.getStatus());
        transactions.consume(r);due(task.getId());worker.tick();assertEquals("SUCCEEDED",tasks.selectById(task.getId()).getStatus());
    }
    @Test void dlqPageAndOffsetRollbackTogetherWhenScannerLosesOwnership(){
        var f=records.record(ReservationCodec.encode(reservation(12)).getBytes(StandardCharsets.UTF_8),"dlq",true,"dead letter");
        failures.ensureCursor("DLQ:test");assertEquals(1,failures.claimCursor("DLQ:test","owner",30));
        assertThrows(RuntimeException.class,()->records.archive("DLQ:test","stale",5,List.of(f)));
        assertEquals(0,count("tb_core_message_failure"));assertEquals(0,failures.cursor("DLQ:test").getLastId());
        records.archive("DLQ:test","owner",5,List.of(f));assertEquals(1,count("tb_core_message_failure"));assertEquals(5,failures.cursor("DLQ:test").getLastId());
    }
    @Test void expiredScannerRollsBackItsArchivePage(){
        failures.ensureCursor("DLQ:expired");assertEquals(1,failures.claimCursor("DLQ:expired","owner",30));db.update("UPDATE tb_core_reconcile_cursor SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE scan_key='DLQ:expired'");
        var f=records.record(ReservationCodec.encode(reservation(13)).getBytes(StandardCharsets.UTF_8),"dlq",true,"dead letter");
        assertThrows(RuntimeException.class,()->records.archive("DLQ:expired","owner",5,List.of(f)));assertEquals(0,count("tb_core_message_failure"));
    }
    @Test void generatedDlqCheckpointFitsTheExistingSchemaAndCommitsItsActualPage() throws Exception {
        var reader=mock(DlqReader.class);var queue=new DlqReader.Queue("%DLQ%xyqg-core-order-consumer","xyqg-core-broker",0);
        when(reader.queues()).thenReturn(List.of(queue));when(reader.read(any(),anyLong(),anyInt())).thenReturn(new DlqReader.Page(1,List.of(new DlqReader.Entry("bad".getBytes(StandardCharsets.UTF_8),"dlq")),false));
        new DlqArchiver(reader,records,failures,props,metrics).tick();assertEquals(1,count("tb_core_message_failure"));
        assertEquals(32,db.queryForObject("SELECT LENGTH(scan_key) FROM tb_core_reconcile_cursor",Integer.class));
        assertEquals(1L,db.queryForObject("SELECT last_id FROM tb_core_reconcile_cursor",Long.class));
    }
    @Test void malformedPrimaryIdsAndTamperedBodyAreNotEligible(){
        var r=reservation(14);var f=observe(r);db.update("UPDATE tb_core_message_failure SET user_id=9999 WHERE id=?",f.getId());assertEquals("MANUAL",inspector.inspect(failures.selectById(f.getId())).code());
    }
    @Test void redisOutageDefersTaskWithoutSendingOrChangingInventory(){
        var r=reservation(15);var task=request(r);when(redis.snapshot(anyLong(),anyLong(),anyLong())).thenThrow(new IllegalStateException("offline"));
        worker((t,v)->{fail("unverified reservation must not send");return "";}).tick();assertEquals("RETRY",tasks.selectById(task.getId()).getStatus());assertEquals(0,tasks.selectById(task.getId()).getAttempts());assertEquals(100,stock());
    }
    @Test void pausedTaskStillObservesAnAlreadyInflightCommitWithoutSending(){
        var r=reservation(16);var task=request(r);requests.pause(task.getId(),true,7);transactions.consume(r);
        worker((t,v)->{fail("paused task must only verify");return "";}).tick();assertEquals("SUCCEEDED",tasks.selectById(task.getId()).getStatus());assertEquals(99,stock());
    }
    @Test void completedMigrationRefusesToReplaceMissingHistory(){
        db.execute("DROP TABLE tb_core_replay_task");try{assertThrows(IllegalStateException.class,()->new RecoverySchema(physical).prepare(false));}
        finally{physical.mapper().createReplayTask(false);}
    }
    @AfterAll void close() throws Exception {runtime.close();source.close();}
}
