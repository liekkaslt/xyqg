package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.dto.UserDTO;
import org.javaup.id.OrderIdTime;
import org.javaup.mapper.*;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.reconciliation.*;
import org.javaup.seckill.*;
import org.javaup.utils.UserHolder;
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
import static org.javaup.orders.MonthlyOrderTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoreReconciliationIntegrationTest {
    HikariDataSource source;
    JdbcTemplate db;
    CorePhysicalDatabase physical;
    MonthlyOrderRuntime runtime;
    CoreOrderRepository repository;
    CoreOrderProcessMapper processes;
    CoreOrderMapper orders;
    CoreStockMapper stocks;
    CoreUserOrderIndexMapper indexes;
    CoreReconciliationMapper mapper;
    CoreReconcileCursorMapper cursors;
    RedisReservations redis;
    ReconcileRecords records;
    ReconcileTransactions repair;
    CoreReconciliationService service;
    ReconciliationProperties properties;
    TransactionTemplate tx;
    @BeforeAll void init() throws Exception {
        source=physical();db=new JdbcTemplate(source);orderTable(db,"tb_voucher_order");
        db.execute("CREATE TABLE tb_seckill_voucher(voucher_id BIGINT PRIMARY KEY,stock INT,core_redis_initialized INT DEFAULT 1,update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        db.execute("CREATE TABLE tb_order_process(order_id BIGINT PRIMARY KEY,trace_id BIGINT,user_id BIGINT,voucher_id BIGINT,status VARCHAR(16),release_status VARCHAR(16),reason VARCHAR(255),reserved_at_ms BIGINT,valid_until_ms BIGINT,redis_synced TINYINT DEFAULT 0,next_sync_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        physical=new CorePhysicalDatabase(source);
        var schema=new MonthlyOrderSchema(source,physical,Clock.fixed(Instant.parse("2026-11-24T00:00:00Z"),ZoneOffset.UTC),1);schema.prepare();
        physical.mapper().createReconcileIssue(false);physical.mapper().createReconcileCursor(false);
        runtime=new MonthlyOrderRuntime(schema,source,new MonthlyOrderProperties(),"reconcile_"+UUID.randomUUID().toString().replace("-",""));
        var sessions=MyBatisTestSupport.sessions(runtime.dataSource());
        sessions.getConfiguration().addMapper(CoreReconcileCursorMapper.class);
        processes=sessions.getMapper(CoreOrderProcessMapper.class);orders=sessions.getMapper(CoreOrderMapper.class);
        stocks=sessions.getMapper(CoreStockMapper.class);indexes=sessions.getMapper(CoreUserOrderIndexMapper.class);
        mapper=sessions.getMapper(CoreReconciliationMapper.class);cursors=sessions.getMapper(CoreReconcileCursorMapper.class);
        repository=MyBatisTestSupport.orders(sessions);
        tx=new TransactionTemplate(new DataSourceTransactionManager(runtime.dataSource()));
    }
    @BeforeEach void setup() {
        for(String month:runtime.registeredMonths()) db.update("DELETE FROM tb_voucher_order_"+month);
        for(String table:List.of("tb_order_process","tb_user_order_index_0","tb_user_order_index_1","tb_core_reconcile_issue","tb_core_reconcile_cursor","tb_seckill_voucher")) db.update("DELETE FROM "+table);
        db.update("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(42,100)");
        redis=mock(RedisReservations.class);when(redis.valid(any())).thenReturn(true);when(redis.stockValue(42)).thenReturn("100");
        when(redis.settleWithWaitlist(any(),any())).thenReturn(new RedisReservations.SettlementOutcome("DONE",null,null));when(redis.restorePending(any())).thenReturn("DONE");
        when(redis.scan(anyLong(),anyString(),anyInt())).thenReturn(new RedisReservations.ScanPage("0",List.of()));
        properties=new ReconciliationProperties();records=new ReconcileRecords(mapper);
        var target=new ReconcileTransactions(repository,processes,orders,indexes,redis);
        var proxy=new ProxyFactory(target);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));
        repair=(ReconcileTransactions)proxy.getProxy();
        var settlement=new CoreOrderSettlement(repository,CoreSettlementTestSupport.coordinator(redis),new CoreSeckillProperties(),new SimpleMeterRegistry());
        service=new CoreReconciliationService(processes,orders,indexes,mapper,redis,repair,settlement,records,properties,new OrderRouteGuard(runtime),physical);
    }
    @AfterEach void clearUser() { UserHolder.removeUser(); }
    @AfterAll void close() throws Exception { runtime.close(); }
    Reservation reservation(long sequence,boolean expired) {
        var r=new Reservation();r.setOrderId(Long.toString(id("2026-11-24T00:00:00Z")+sequence));r.setTraceId(Long.toString(Long.parseLong(r.getOrderId())+1000));
        r.setVoucherId("42");r.setUserId("1001");r.setStatus("RESERVED");r.setReservedAtMs(System.currentTimeMillis()-5000);
        r.setValidUntilMs(System.currentTimeMillis()+(expired?-1000:60000));
        when(redis.get("42",r.getTraceId())).thenReturn(r);
        when(redis.snapshot(42,Long.parseLong(r.getTraceId()),1001)).thenReturn(new RedisReservations.Snapshot(r,r.getTraceId(),false,"99"));
        return r;
    }
    Reservation create(long sequence) {
        var r=reservation(sequence,false);
        tx.execute(s->new CoreOrderTransactionService(repository,redis,mock(org.javaup.waitlist.WaitlistQualification.class)).consume(r));
        var confirmed=new Reservation();confirmed.setOrderId(r.getOrderId());confirmed.setTraceId(r.getTraceId());confirmed.setVoucherId("42");confirmed.setUserId("1001");
        confirmed.setStatus("CONFIRMED");confirmed.setReservedAtMs(r.getReservedAtMs());confirmed.setValidUntilMs(r.getValidUntilMs());
        when(redis.snapshot(42,Long.parseLong(r.getTraceId()),1001)).thenReturn(new RedisReservations.Snapshot(confirmed,r.getTraceId(),false,"99"));
        db.update("UPDATE tb_order_process SET redis_synced=1 WHERE order_id=?",r.getOrderId());return r;
    }
    int count(String table) { return db.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class); }
    String issueStatus(String type) { return db.queryForObject("SELECT status FROM tb_core_reconcile_issue WHERE issue_type=?",String.class,type); }
    int stock() { return db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class); }
    @Test void terminalWaitlistIssueCannotResolveMerelyBecauseTheQueueIsEmpty() {
        var r=create(93);long order=Long.parseLong(r.getOrderId());
        redis.snapshot(42,Long.parseLong(r.getTraceId()),1001).reservation().setSource("WAITLIST");
        doThrow(new RedisReservations.CorruptRedisStateException("wait-state")).when(redis).validateWaitlistTerminal(any());
        service.inspectOrder(order);
        var row=mapper.selectList(null).get(0);
        assertEquals("WAITLIST_STATE_INVALID",row.getIssueType());assertEquals("terminal",row.getSubject());
        assertEquals(order,row.getOrderId());assertEquals(1001L,row.getUserId());
        service.work();assertEquals("MANUAL",issueStatus("WAITLIST_STATE_INVALID"));
        verify(redis,never()).validateSchema(anyLong(),anyBoolean());
        doNothing().when(redis).validateWaitlistTerminal(any());
        db.update("UPDATE tb_core_reconcile_issue SET next_attempt_at=CURRENT_TIMESTAMP");
        service.work();assertEquals("RESOLVED",issueStatus("WAITLIST_STATE_INVALID"));
        assertEquals(99,stock());assertEquals(1,count("tb_voucher_order_202611"));
    }
    @Test void terminalWaitlistIssueWithAnotherUsersIdentityStaysManual() {
        var r=create(94);
        records.observe("WAITLIST_STATE_INVALID",42,Long.parseLong(r.getOrderId()),Long.parseLong(r.getTraceId()),1002L,"terminal","wrong user");
        service.work();assertEquals("MANUAL",issueStatus("WAITLIST_STATE_INVALID"));
        verify(redis,never()).validateWaitlistTerminal(any());assertEquals(99,stock());
    }
    @Test void missingIndexIsRestoredUsingOriginalOrderAndRepeatedRepairDoesNotDeductAgain() {
        var r=create(1);db.update("DELETE FROM tb_user_order_index_1");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("RESOLVED",issueStatus("INDEX_MISSING"));assertEquals(1,count("tb_user_order_index_1"));assertEquals(99,stock());
        records.observe("INDEX_MISSING",42,Long.parseLong(r.getOrderId()),Long.parseLong(r.getTraceId()),1001L,"","重复观察");service.work();
        assertEquals(1,count("tb_core_reconcile_issue"));assertEquals(1,count("tb_voucher_order_202611"));assertEquals(99,stock());
        assertEquals(Long.parseLong(r.getOrderId()),db.queryForObject("SELECT order_id FROM tb_user_order_index_1",Long.class));
    }
    @Test void missingMonthlyOrderBecomesManualAndIsNeverRecreatedOrRefunded() {
        var r=create(2);db.update("DELETE FROM tb_voucher_order_202611");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("ORDER_MISSING"));assertEquals(99,stock());assertEquals(0,count("tb_voucher_order_202611"));
        verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void canceledProcessWithExistingOrderNeverReleasesInventory() {
        var r=create(3);db.update("UPDATE tb_order_process SET status='CANCELED',redis_synced=0");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("ORDER_CONFLICT"));assertEquals(99,stock());verify(redis,never()).settleWithWaitlist(any(),any());
        new CoreOrderSettlement(repository,CoreSettlementTestSupport.coordinator(redis),new CoreSeckillProperties(),new SimpleMeterRegistry()).synchronize(processes.selectById(Long.parseLong(r.getOrderId())));
        verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void existingOrderWithoutProcessIsReportedWithoutSynthesizingHistory() {
        var r=create(4);db.update("DELETE FROM tb_order_process");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("PROCESS_MISSING"));assertEquals(0,count("tb_order_process"));assertEquals(99,stock());
    }
    @Test void conflictingIndexIsPreserved() {
        var r=create(5);db.update("UPDATE tb_user_order_index_1 SET voucher_id=43");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("INDEX_CONFLICT"));assertEquals(43,db.queryForObject("SELECT voucher_id FROM tb_user_order_index_1",Integer.class));
    }
    @Test void expiredRedisOnlyReservationIsDurablyCanceledBeforeSettlement() {
        var r=reservation(6,true);service.inspectReservation(42,r.getTraceId());service.work();
        var p=processes.selectById(Long.parseLong(r.getOrderId()));assertEquals("CANCELED",p.getStatus());assertTrue(p.isRedisSynced());
        assertEquals(Long.parseLong(r.getTraceId()),p.getTraceId());assertEquals(100,stock());assertEquals(0,count("tb_voucher_order_202611"));
        verify(redis).settleWithWaitlist(argThat(value->"CANCELED".equals(value.getStatus())),isNull());
        service.work();verify(redis,times(1)).settleWithWaitlist(any(),any());
    }
    @Test void validReservationWithLostQueueMemberIsRequeuedWithoutCanceling() {
        var r=reservation(7,false);service.inspectReservation(42,r.getTraceId());service.work();
        assertEquals("RESOLVED",issueStatus("PENDING_MISSING"));verify(redis).restorePending(r);
        verify(redis,never()).settleWithWaitlist(any(),any());assertEquals(0,count("tb_order_process"));assertEquals(100,stock());
    }
    @Test void missingStockIsRecordedWithoutResettingItFromMysql() {
        when(redis.stockValue(42)).thenReturn(null);service.inspectStock(42);service.work();
        assertEquals("MANUAL",issueStatus("STOCK_MISSING"));assertEquals(100,stock());verify(redis,never()).initialize(anyLong(),anyInt());
    }
    @Test void consumerCommittingAfterScanIsConfirmedRatherThanCanceled() {
        var r=reservation(70,false);service.inspectReservation(42,r.getTraceId());
        tx.execute(s->new CoreOrderTransactionService(repository,redis,mock(org.javaup.waitlist.WaitlistQualification.class)).consume(r));
        service.work();assertEquals("CREATED",processes.selectById(Long.parseLong(r.getOrderId())).getStatus());
        assertEquals(99,stock());assertEquals(1,count("tb_voucher_order_202611"));
        verify(redis).settleWithWaitlist(argThat(p->"CREATED".equals(p.getStatus())),isNull());verify(redis,never()).restorePending(any());
    }
    @Test void invalidReservationRollsBackNewCancellationProcess() {
        var r=reservation(71,true);when(redis.valid(r)).thenReturn(false);
        assertThrows(ReconciliationConflict.class,()->repair.cancelExpired(r));
        assertEquals(0,count("tb_order_process"));assertEquals(100,stock());verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void cursorLeaseRejectsStaleProgressAndRelease() {
        mapper.ensureCursor("PROCESS");assertEquals(1,mapper.claimCursor("PROCESS","OLD",120));
        var old=cursors.selectById("PROCESS");old.setLastId(900L);
        assertEquals(0,mapper.claimCursor("PROCESS","NEW",120));
        db.update("UPDATE tb_core_reconcile_cursor SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP)");
        assertEquals(1,mapper.claimCursor("PROCESS","NEW",120));
        assertEquals(0,mapper.saveCursor(old));assertEquals(0,mapper.releaseCursor("PROCESS","OLD"));
        assertEquals(0,cursors.selectById("PROCESS").getLastId());assertEquals("NEW",cursors.selectById("PROCESS").getLeaseToken());
    }
    @Test void lostReleaseHistoryNeverRefundsByGuessing() {
        var r=reservation(8,true);tx.execute(s->new CoreOrderTransactionService(repository,redis,mock(org.javaup.waitlist.WaitlistQualification.class)).cancel(r,true));
        when(redis.snapshot(42,Long.parseLong(r.getTraceId()),1001)).thenReturn(new RedisReservations.Snapshot(null,"",false,"99"));
        when(redis.settleWithWaitlist(any(),any())).thenReturn(new RedisReservations.SettlementOutcome("MISSING",null,null));service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("REDIS_STATE"));assertFalse(processes.selectById(Long.parseLong(r.getOrderId())).isRedisSynced());
    }
    @Test void scannedTraceWithMissingHistoryStaysManual() {
        service.inspectReservation(42,"123");service.work();
        assertEquals("MANUAL",issueStatus("RESERVATION_INVALID"));assertEquals(100,stock());
        verify(redis,never()).settleWithWaitlist(any(),any());verify(redis,never()).restorePending(any());
    }
    @Test void repairFailureRollsBackIndexInsert() {
        var r=create(9);db.update("DELETE FROM tb_user_order_index_1");
        db.execute("ALTER TABLE tb_user_order_index_1 ADD CONSTRAINT reject_repair CHECK(voucher_id<>42)");
        try { assertThrows(RuntimeException.class,()->repair.verifyAndRepairIndex(Long.parseLong(r.getOrderId())));assertEquals(0,count("tb_user_order_index_1"));assertEquals(99,stock()); }
        finally { db.execute("ALTER TABLE tb_user_order_index_1 DROP CONSTRAINT reject_repair"); }
    }
    @Test void concurrentWorkersClaimAnIssueOnceAndOldLeaseCannotFinishNewAttempt() throws Exception {
        records.observe("STOCK_MISSING",42,0,0,null,"","missing");long issue=records.due(10).get(0).getId();
        var pool=Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls=List.of(()->mapper.claimIssue(issue,"A",120),()->mapper.claimIssue(issue,"B",120));
            var futures=pool.invokeAll(calls);
            assertEquals(1,futures.get(0).get()+futures.get(1).get());
            String old=mapper.selectById(issue).getLeaseToken();
            db.update("UPDATE tb_core_reconcile_issue SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP) WHERE id=?",issue);
            assertEquals(1,mapper.claimIssue(issue,"NEW",120));
            assertEquals(0,mapper.finishIssue(issue,old,"RESOLVED","stale",0));assertEquals("PROCESSING",mapper.selectById(issue).getStatus());
        } finally { pool.shutdownNow(); }
    }
    @Test void crashAfterRepairBeforeAcknowledgementCanBeReplayed() {
        var r=create(10);db.update("DELETE FROM tb_user_order_index_1");service.inspectOrder(Long.parseLong(r.getOrderId()));
        var candidate=records.due(10).get(0);records.claim(candidate.getId(),"CRASHED",120);
        repair.verifyAndRepairIndex(Long.parseLong(r.getOrderId()));
        db.update("UPDATE tb_core_reconcile_issue SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP)");
        service.work();assertEquals("RESOLVED",issueStatus("INDEX_MISSING"));assertEquals(1,count("tb_user_order_index_1"));assertEquals(99,stock());
    }
    @Test void scanCheckpointsSurviveRestartAndOversizedHscanPagesAreNotSkipped() {
        properties.setBatchSize(1);
        when(redis.scan(42,"0",1)).thenReturn(new RedisReservations.ScanPage("0",List.of("R1","R2","R3")));
        var observer=mock(CoreReconciliationService.class);
        for(int i=0;i<3;i++) new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,observer,properties).reconcile();
        verify(observer).inspectReservation(42,"R1");verify(observer).inspectReservation(42,"R2");verify(observer).inspectReservation(42,"R3");
        verify(redis,times(1)).scan(42,"0",1);assertEquals(42,cursors.selectById("REDIS").getLastId());
        assertNull(cursors.selectById("REDIS").getPendingTraces());
    }
    @Test void scansWrapSoLateInsertedLowerIdsAreEventuallyVisited() {
        create(20);var observer=mock(CoreReconciliationService.class);properties.setBatchSize(1);
        new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,observer,properties).reconcile();
        create(19);
        for(int i=0;i<3;i++) new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,observer,properties).reconcile();
        verify(observer,atLeastOnce()).inspectOrder(id("2026-11-24T00:00:00Z")+19);
    }
    @Test void reportEnforcesOwnershipAndGlobalAccessAndDoesNotLeakLeaseTokens() {
        records.observe("REDIS_STATE",42,1,2,1001L,"","mine");records.observe("REDIS_STATE",42,3,4,1002L,"","other");
        var access=new ActivityCacheProperties();var controller=new ReconciliationController(mapper,cursors,access,properties);
        var user=new UserDTO();user.setId(1001L);UserHolder.saveUser(user);
        var report=controller.list(null,20,false,null,null).getData();assertEquals(1,report.items().size());assertEquals("mine",report.items().get(0).detail());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.list(null,20,true,null,null));
        access.setManagerUserIds(List.of(1001L));assertEquals(2,controller.list(null,20,true,null,null).getData().items().size());
        assertThrows(RuntimeException.class,()->controller.list(null,51,false,null,null));
    }
    @Test void expiredClaimDoesNotBorrowAnotherWorkersToken() {
        var isolated=mock(CoreReconciliationMapper.class);when(isolated.claimIssue(1,"OLD",120)).thenReturn(1);
        var row=new ReconcileIssue();row.setLeaseToken("NEW");row.setStatus("PROCESSING");when(isolated.selectById(1L)).thenReturn(row);
        assertNull(new ReconcileRecords(isolated).claim(1,"OLD",120));
    }
    @Test void strayTracePointingAtAHealthyOrderIsReportedRatherThanSilentlyIgnored() {
        var healthy=create(81);var stray=reservation(82,false);stray.setOrderId(healthy.getOrderId());stray.setUserId("2002");
        service.inspectReservation(42,stray.getTraceId());service.work();
        assertEquals("MANUAL",issueStatus("RESERVATION_IDENTITY_CONFLICT"));
        assertEquals(1001L,db.queryForObject("SELECT user_id FROM tb_core_reconcile_issue",Long.class));
        assertEquals(99,stock());assertEquals(1,count("tb_voucher_order_202611"));
        verify(redis,never()).settleWithWaitlist(any(),any());verify(redis,never()).restorePending(any());
    }
    @Test void unregisteredRedisOrderMonthBecomesManualWithoutQueryingMissingMonthlyTable() {
        var r=reservation(83,true);r.setOrderId(Long.toString(id("2027-06-01T00:00:00Z")));
        service.inspectReservation(42,r.getTraceId());service.work();
        assertEquals("MANUAL",issueStatus("UNROUTABLE_ORDER"));assertEquals(100,stock());
        assertEquals(0,count("tb_order_process"));verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void unregisteredProcessRouteIsPreservedForManualReview() {
        var r=reservation(84,true);r.setOrderId(Long.toString(id("2027-06-01T00:00:00Z")));
        tx.execute(s->repository.lock(r));
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("UNROUTABLE_ORDER"));
        assertEquals("PENDING",processes.selectById(Long.parseLong(r.getOrderId())).getStatus());
        assertEquals(100,stock());verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void nonCanonicalInventoryMatchesLuaRejectionAndStaysManual() {
        when(redis.stockValue(42)).thenReturn("01");service.inspectStock(42);service.work();
        assertEquals("MANUAL",issueStatus("STOCK_INVALID"));assertEquals(100,stock());
        verify(redis,never()).settleWithWaitlist(any(),any());verify(redis,never()).initialize(anyLong(),anyInt());
    }
    @Test void unregisteredIndexRouteKeepsTheOriginalIndexForManualReview() {
        long unknown=id("2027-06-01T00:00:00Z");
        indexes.insert(1001,unknown,42,LocalDateTime.of(2027,6,1,8,0));
        service.inspectIndex(indexes.findRow(1001,unknown));service.work();
        assertEquals("MANUAL",issueStatus("UNROUTABLE_ORDER"));assertEquals(1,count("tb_user_order_index_1"));
        assertEquals(100,stock());verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void unknownMonthDoesNotBlockTheFollowingTraceOrItsPersistentCheckpoint() {
        properties.setBatchSize(1);
        var bad=reservation(85,true);bad.setOrderId(Long.toString(id("2027-06-01T00:00:00Z")));
        var good=reservation(86,false);
        when(redis.scan(42,"0",1)).thenReturn(new RedisReservations.ScanPage("0",List.of(bad.getTraceId(),good.getTraceId())));
        for(int i=0;i<2;i++)new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        assertEquals("MANUAL",issueStatus("UNROUTABLE_ORDER"));assertEquals("RESOLVED",issueStatus("PENDING_MISSING"));
        verify(redis).restorePending(good);assertNull(cursors.selectById("REDIS").getPendingTraces());
        assertEquals(42,cursors.selectById("REDIS").getLastId());assertEquals("",cursors.selectById("REDIS").getLastError());
    }
    @Test void temporaryRedisOutageRetainsOnlyUnprocessedTailForNextRun() {
        properties.setBatchSize(2);var first=reservation(87,false);var second=reservation(88,false);
        when(redis.scan(42,"0",2)).thenReturn(new RedisReservations.ScanPage("0",List.of(first.getTraceId(),second.getTraceId())));
        when(redis.get("42",second.getTraceId())).thenThrow(new IllegalStateException("Redis offline")).thenReturn(second);
        new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        assertEquals("[\""+second.getTraceId()+"\"]",cursors.selectById("REDIS").getPendingTraces());
        assertFalse(cursors.selectById("REDIS").getLastError().isEmpty());
        new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        verify(redis).scan(42,"0",2);assertNull(cursors.selectById("REDIS").getPendingTraces());
        verify(redis).restorePending(second);
    }
    @Test void invalidStockSettlementIsManualAndKeepsCancellationRetryable() {
        var r=reservation(89,true);when(redis.settleWithWaitlist(any(),any())).thenReturn(new RedisReservations.SettlementOutcome("STOCK_INVALID",null,null));
        service.inspectReservation(42,r.getTraceId());service.work();
        assertEquals("MANUAL",issueStatus("EXPIRED_RESERVATION"));assertEquals(100,stock());
        assertFalse(processes.selectById(Long.parseLong(r.getOrderId())).isRedisSynced());
    }
    @Test void misplacedPhysicalOrderIsReportedUsingItsActualMonthAndNeverMoved() {
        long misplaced=id("2026-11-24T00:00:00Z")+901;
        db.update("INSERT INTO tb_voucher_order_202610(id,user_id,voucher_id,trace_id,create_time) VALUES(?,?,?,?,?)",
                misplaced,1001,42,misplaced+1000,LocalDateTime.of(2026,11,24,8,0));
        new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        assertEquals("MANUAL",issueStatus("ORDER_ROUTE_CONFLICT"));assertEquals(1,count("tb_voucher_order_202610"));
        assertEquals(0,count("tb_voucher_order_202611"));assertEquals(misplaced,cursors.selectById("ORDERS").getLastId());
    }
    @Test void wrongRedisKeyTypeIsIsolatedAndTheNextVoucherStillGetsScanned() {
        db.update("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(43,100)");
        when(redis.stockValue(43)).thenReturn("100");
        when(redis.stockValue(42)).thenThrow(new RedisReservations.CorruptRedisStateException("stock"));
        doThrow(new RedisReservations.CorruptRedisStateException("stock")).when(redis).validateSchema(42,false);
        for(int i=0;i<3;i++)new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        verify(redis).stockValue(43);assertEquals("MANUAL",issueStatus("REDIS_KEY_INVALID"));
        assertEquals("",cursors.selectById("REDIS").getLastError());assertEquals(100,stock());
        doNothing().when(redis).validateSchema(42,false);
        db.update("UPDATE tb_core_reconcile_issue SET next_attempt_at=CURRENT_TIMESTAMP");service.work();
        assertEquals("RESOLVED",issueStatus("REDIS_KEY_INVALID"));
    }
    @Test void unknownAndNullProcessStatusesCannotPassAsReleasedTerminalStates() {
        var r=reservation(903,true);tx.execute(s->repository.lock(r));r.setStatus("RELEASED");
        when(redis.snapshot(42,Long.parseLong(r.getTraceId()),1001)).thenReturn(new RedisReservations.Snapshot(r,"",false,"100"));
        db.update("UPDATE tb_order_process SET status='BROKEN',redis_synced=1");
        service.inspectOrder(Long.parseLong(r.getOrderId()));service.work();
        assertEquals("MANUAL",issueStatus("PROCESS_STATE_INVALID"));
        db.update("UPDATE tb_order_process SET status=NULL");assertDoesNotThrow(()->service.inspectOrder(Long.parseLong(r.getOrderId())));
        assertEquals(100,stock());verify(redis,never()).settleWithWaitlist(any(),any());
    }
    @Test void wrongPendingTypeIsDetectedEvenWhenThereAreNoReservationRows() {
        doThrow(new RedisReservations.CorruptRedisStateException("pending")).when(redis).validateSchema(42,false);
        new CoreReconciliationJob(mapper,cursors,processes,stocks,physical,runtime,redis,service,properties).reconcile();
        assertEquals("MANUAL",issueStatus("REDIS_KEY_INVALID"));assertEquals("",cursors.selectById("REDIS").getLastError());
        verify(redis,never()).scan(eq(42L),anyString(),anyInt());assertEquals(100,stock());
    }
    @Test void httpReportRejectsGlobalAccessAndIgnoresClientUserId() throws Exception {
        records.observe("REDIS_STATE",42,1,2,1001L,"","mine");records.observe("REDIS_STATE",42,3,4,1002L,"","other");
        var user=new UserDTO();user.setId(1001L);UserHolder.saveUser(user);
        var controller=new ReconciliationController(mapper,cursors,new ActivityCacheProperties(),properties);
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/reconciliation").param("userId","1002"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.items.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.items[0].detail").value("mine"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.items[0].leaseToken").doesNotExist());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/reconciliation").param("all","true"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    }
}
