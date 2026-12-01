package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import org.javaup.id.OrderIdTime;
import org.javaup.seckill.*;
import org.javaup.persistence.MyBatisTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import static org.javaup.orders.MonthlyOrderTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MonthlyOrderIntegrationTest {
    private HikariDataSource ds;
    private JdbcTemplate physical,jdbc;
    private MonthlyOrderRuntime runtime;
    private MonthlyOrderSchema schema;
    private CoreOrderTransactionService service;
    private MyOrderQueryService query;
    private TransactionTemplate tx;
    private final MovingClock clock=new MovingClock();
    static class MovingClock extends Clock {
        Instant instant=Instant.parse("2026-11-24T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
    @BeforeAll void init() throws Exception {
        ds=physical();physical=new JdbcTemplate(ds);orderTable(physical,"tb_voucher_order");
        oldOrder(physical,id("2026-10-10T00:00:00Z"),1001,42);
        physical.execute("""
            CREATE TABLE tb_seckill_voucher(voucher_id BIGINT PRIMARY KEY,stock INT,
              core_redis_initialized INT DEFAULT 1,update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        physical.execute("""
            CREATE TABLE tb_order_process(order_id BIGINT PRIMARY KEY,trace_id BIGINT,user_id BIGINT,voucher_id BIGINT,
              status VARCHAR(16),release_status VARCHAR(16),reason VARCHAR(255),reserved_at_ms BIGINT,valid_until_ms BIGINT,
              redis_synced TINYINT DEFAULT 0,next_sync_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        physical.execute("CREATE TABLE tb_voucher(id BIGINT PRIMARY KEY,shop_id BIGINT,title VARCHAR(100),sub_title VARCHAR(100),pay_value BIGINT,actual_value BIGINT)");
        physical.update("INSERT INTO tb_voucher(id,shop_id,title,pay_value,actual_value) VALUES(42,1,'测试券',50000,100000)");
        schema=new MonthlyOrderSchema(ds,clock,1);schema.prepare();
        runtime=new MonthlyOrderRuntime(schema,ds,new MonthlyOrderProperties(),"orders_test_"+UUID.randomUUID().toString().replace("-",""));
        jdbc=new JdbcTemplate(runtime.dataSource());
        tx=new TransactionTemplate(new DataSourceTransactionManager(runtime.dataSource()));
        var redis=mock(RedisReservations.class);when(redis.valid(any())).thenReturn(true);
        var sessions=MyBatisTestSupport.sessions(runtime.dataSource());
        service=new CoreOrderTransactionService(MyBatisTestSupport.orders(sessions),redis,mock(org.javaup.waitlist.WaitlistQualification.class));
        query=MyBatisTestSupport.queries(sessions);
    }
    @BeforeEach void clear() {
        for(String month:schema.months()) physical.update("DELETE FROM tb_voucher_order_"+month);
        for(int i=0;i<2;i++) physical.update("DELETE FROM tb_user_order_index_"+i);
        physical.update("DELETE FROM tb_order_process");physical.update("DELETE FROM tb_seckill_voucher");
        physical.update("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(42,20),(43,20)");
    }
    @AfterAll void close() throws Exception { if (runtime!=null) runtime.close(); else if(ds!=null) ds.close(); }
    private Reservation reservation(long order,long user,long voucher) {
        var r=new Reservation();r.setOrderId(Long.toString(order));r.setTraceId(Long.toString(order+1));
        r.setUserId(Long.toString(user));r.setVoucherId(Long.toString(voucher));r.setStatus("RESERVED");
        r.setReservedAtMs(OrderIdTime.issuedAtMillis(order));r.setValidUntilMs(System.currentTimeMillis()+60000);
        return r;
    }
    private void create(long id,long user) { tx.execute(s -> service.consume(reservation(id,user,42))); }
    private int count(String table) { return physical.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class); }
    @Test void delayedCrossMonthDeliveryAndRetryUseOriginalMonthAndOneIndex() {
        long order=id("2026-10-31T15:59:59.999Z");
        create(order,1001);create(order,1001);
        assertEquals(1,count("tb_voucher_order_202610"));assertEquals(0,count("tb_voucher_order_202611"));
        assertEquals(1,count("tb_user_order_index_1"));
        assertEquals(order+1,physical.queryForObject("SELECT trace_id FROM tb_voucher_order_202610 WHERE id=?",Long.class,order));
        assertEquals(19,physical.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class));
        assertEquals(OrderIdTime.issuedAt(order).atZone(OrderIdTime.ZONE).toLocalDateTime(),query.detail(1001,order).createTime());
    }
    @Test void indexFailureRollsBackOrderStockAndProcessingRecord() {
        physical.execute("ALTER TABLE tb_user_order_index_1 ADD CONSTRAINT index_failure CHECK(voucher_id<>43)");
        try {
            assertThrows(RuntimeException.class,()->tx.execute(s -> service.consume(reservation(id("2026-11-10T00:00:00Z"),1001,43))));
            assertEquals(20,physical.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=43",Integer.class));
            assertEquals(0,count("tb_voucher_order_202611"));assertEquals(0,count("tb_user_order_index_1"));assertEquals(0,count("tb_order_process"));
        } finally { physical.execute("ALTER TABLE tb_user_order_index_1 DROP CONSTRAINT index_failure"); }
    }
    @Test void paginationStaysStableWhenNewOrdersArriveAndEnforcesOwnership() {
        long first=id("2026-11-01T00:00:00Z"),second=id("2026-11-10T00:00:00Z"),third=id("2026-11-30T16:00:00Z"),newest=id("2026-12-02T00:00:00Z");
        create(first,1001);create(second,1001);create(third,1001);create(newest,1002);
        var page=query.page(1001,null,2,null,null);
        assertEquals(List.of(Long.toString(third),Long.toString(second)),page.items().stream().map(MyOrderQueryService.OrderView::orderId).toList());
        assertTrue(page.hasMore());create(newest+1,1001);
        var next=query.page(1001,Long.parseLong(page.nextCursor()),2,null,null);
        assertEquals(List.of(Long.toString(first)),next.items().stream().map(MyOrderQueryService.OrderView::orderId).toList());
        assertFalse(next.hasMore());assertThrows(RuntimeException.class,()->query.detail(1002,first));
        var november=query.page(1001,null,10,LocalDateTime.parse("2026-11-01T00:00:00"),LocalDateTime.parse("2026-12-01T00:00:00"));
        assertEquals(2,november.items().size());
    }
    @Test void inQueriesReadOnlyMonthsOfTheCurrentPage() {
        long november=id("2026-11-10T00:00:00Z"),december=id("2026-12-02T00:00:00Z");
        create(november,1001);create(december,1001);
        physical.execute("DROP TABLE tb_voucher_order_202610");
        try {
            assertEquals(2,query.page(1001,null,10,null,null).items().size());
            assertEquals(Long.toString(november),query.detail(1001,november).orderId());
        } finally { orderTable(physical,"tb_voucher_order_202610"); }
    }
    @Test void rangeSqlExcludesTheExactNextMonthBoundary() {
        long november=id("2026-11-10T00:00:00Z");create(november,1001);
        physical.execute("DROP TABLE tb_voucher_order_202612");
        try {
            var ids=jdbc.queryForList("SELECT id FROM tb_voucher_order WHERE id>=? AND id<?",Long.class,
                    OrderIdTime.lowerBound(Instant.parse("2026-10-31T16:00:00Z")),OrderIdTime.lowerBound(Instant.parse("2026-11-30T16:00:00Z")));
            assertEquals(List.of(november),ids);
        } finally { orderTable(physical,"tb_voucher_order_202612"); }
    }
    @Test void maintenancePrecreatesNextMonthAndRefreshesRoutesWithoutDroppingHistory() throws Exception {
        clock.instant=Instant.parse("2026-12-01T00:00:00Z");runtime.refresh();
        assertTrue(runtime.registeredMonths().containsAll(List.of("202610","202611","202612","202701")));
        long january=id("2027-01-01T00:00:00Z");create(january,1001);
        assertEquals(1,count("tb_voucher_order_202701"));assertEquals(Long.toString(january),query.detail(1001,january).orderId());
    }
    @Test void invalidPaginationAndTimeBoundsAreRejected() {
        assertThrows(org.javaup.exception.XyqgFrameException.class,()->query.detail(1001,1));
        assertThrows(RuntimeException.class,()->query.page(1001,null,51,null,null));
        assertThrows(RuntimeException.class,()->query.page(1001,-1L,10,null,null));
        assertThrows(RuntimeException.class,()->query.page(1001,null,10,LocalDateTime.now(),null));
        assertThrows(RuntimeException.class,()->query.page(1001,null,10,LocalDateTime.MAX,LocalDateTime.MIN));
    }
}
