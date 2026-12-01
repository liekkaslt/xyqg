package org.javaup.seckill;

import org.h2.jdbcx.JdbcDataSource;
import org.javaup.persistence.MyBatisTestSupport;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoreOrderTransactionTest {
    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private CoreOrderTransactionService service;
    private RedisReservations redis;

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            return ds;
        }
        @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean PlatformTransactionManager tx(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean RedisReservations redis() { return mock(RedisReservations.class); }
        @Bean org.javaup.waitlist.WaitlistQualification qualification() { return mock(org.javaup.waitlist.WaitlistQualification.class); }
        @Bean SqlSessionTemplate sessions(DataSource ds) { return MyBatisTestSupport.sessions(ds); }
        @Bean CoreOrderRepository repo(SqlSessionTemplate sessions) { return MyBatisTestSupport.orders(sessions); }
        @Bean CoreOrderTransactionService service(CoreOrderRepository repo, RedisReservations redis,org.javaup.waitlist.WaitlistQualification qualification) {
            return new CoreOrderTransactionService(repo, redis, qualification);
        }
    }

    @BeforeEach void setup() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = context.getBean(JdbcTemplate.class);
        service = context.getBean(CoreOrderTransactionService.class);
        redis = context.getBean(RedisReservations.class);
        jdbc.execute("""
            CREATE TABLE tb_seckill_voucher (
              voucher_id BIGINT PRIMARY KEY,stock INT,core_redis_initialized INT DEFAULT 0,
              update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        jdbc.execute("""
            CREATE TABLE tb_voucher_order (
              id BIGINT PRIMARY KEY,user_id BIGINT,voucher_id BIGINT,trace_id BIGINT,create_time TIMESTAMP)
            """);
        jdbc.execute("""
            CREATE TABLE tb_user_order_index (
              user_id BIGINT,order_id BIGINT,voucher_id BIGINT,create_time TIMESTAMP,
              PRIMARY KEY(user_id,order_id))
            """);
        jdbc.execute("""
            CREATE TABLE tb_order_process (
              order_id BIGINT PRIMARY KEY,trace_id BIGINT,user_id BIGINT,voucher_id BIGINT,
              status VARCHAR(16),release_status VARCHAR(16),reason VARCHAR(255),
              reserved_at_ms BIGINT,valid_until_ms BIGINT,redis_synced TINYINT DEFAULT 0,
              next_sync_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        jdbc.update("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(42,2)");
        when(redis.valid(any())).thenReturn(true);
    }

    @AfterEach void close() { context.close(); }

    static Reservation reservation(long id) {
        Reservation r = new Reservation();
        r.setOrderId(Long.toString(id)); r.setTraceId(Long.toString(id + 1000));
        r.setUserId("1001"); r.setVoucherId("42"); r.setStatus("RESERVED");
        r.setReservedAtMs(System.currentTimeMillis());
        r.setValidUntilMs(System.currentTimeMillis() + 60000);
        return r;
    }

    int stock() { return jdbc.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42", Integer.class); }
    int orderCount() { return jdbc.queryForObject("SELECT COUNT(*) FROM tb_voucher_order", Integer.class); }

    @Test void repeatedDeliveryDeductsOnce() {
        Reservation r = reservation(1);
        assertEquals("CREATED", service.consume(r).getStatus());
        assertEquals("CREATED", service.consume(r).getStatus());
        assertEquals(1, stock());
        assertEquals(1, orderCount());
        verify(redis, times(1)).valid(any());
    }

    @Test void concurrentDeliveriesShareTheSameDatabaseLock() throws Exception {
        Reservation r = reservation(2);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            var futures = new java.util.ArrayList<Future<OrderProcess>>();
            for (int i=0; i<16; i++) futures.add(pool.submit(() -> service.consume(r)));
            for (var f : futures) assertEquals("CREATED", f.get(15, TimeUnit.SECONDS).getStatus());
            assertEquals(1, stock()); assertEquals(1, orderCount());
        } finally { pool.shutdownNow(); }
    }

    @Test void cancellationPreventsLateConsumer() {
        Reservation r = reservation(3);
        assertEquals("CANCELED", service.cancel(r, false).getStatus());
        assertEquals("CANCELED", service.consume(r).getStatus());
        assertEquals(2, stock()); assertEquals(0, orderCount());
    }

    @Test void committedOrderCannotBeCanceledAsPending() {
        Reservation r = reservation(4);
        service.consume(r);
        assertEquals("CREATED", service.cancel(r, false).getStatus());
        assertEquals(1, stock()); assertEquals(1, orderCount());
    }

    @Test void simultaneousCancelAndConsumeHaveOneTerminalResult() throws Exception {
        Reservation r = reservation(5);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<OrderProcess> consuming = pool.submit(() -> { start.await(); return service.consume(r); });
            Future<OrderProcess> canceling = pool.submit(() -> { start.await(); return service.cancel(r, false); });
            start.countDown();
            OrderProcess a = consuming.get(15, TimeUnit.SECONDS);
            OrderProcess b = canceling.get(15, TimeUnit.SECONDS);
            assertEquals(a.getStatus(), b.getStatus());
            assertEquals("CREATED".equals(a.getStatus()) ? 1 : 2, stock());
            assertEquals("CREATED".equals(a.getStatus()) ? 1 : 0, orderCount());
        } finally { pool.shutdownNow(); }
    }

    @Test void failedOrderInsertRollsBackInventoryAndProcessingRecord() {
        Reservation r = reservation(6);
        jdbc.update("INSERT INTO tb_voucher_order(id,user_id,voucher_id) VALUES(6,99,42)");
        assertThrows(RuntimeException.class, () -> service.consume(r));
        assertEquals(2, stock());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM tb_order_process", Integer.class));
    }

    @Test void redisFailureLeavesInventoryUntouchedForRetry() {
        when(redis.valid(any())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertThrows(IllegalStateException.class, () -> service.consume(reservation(7)));
        assertEquals(2, stock()); assertEquals(0, orderCount());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM tb_order_process", Integer.class));
    }

    @Test void expiredReservationCreatesDurableCancellation() {
        Reservation r = reservation(8);
        r.setValidUntilMs(System.currentTimeMillis() - 1000);
        OrderProcess p = service.consume(r);
        assertEquals("CANCELED", p.getStatus());
        assertEquals("PENDING", p.getReleaseStatus());
        assertEquals(2, stock());
    }

    @Test void missingInitializedStockFailsClosed() {
        jdbc.update("UPDATE tb_seckill_voucher SET core_redis_initialized=1");
        assertThrows(RuntimeException.class, () -> service.prepareStock(42));
        verify(redis, never()).initialize(anyLong(), anyInt());
    }

    @Test void firstInitializationGuardCommitsBeforeRedisIsSeeded() {
        assertEquals(2, service.prepareStock(42));
        assertThrows(RuntimeException.class, () -> service.prepareStock(42));
    }
    @Test void ineligibleWaitlistRequestIsDurablyCanceledWithoutDeductingFormalStock() {
        var r=reservation(91);r.setSource("WAITLIST");
        var qualification=context.getBean(org.javaup.waitlist.WaitlistQualification.class);
        doThrow(new org.javaup.waitlist.WaitlistQualification.Rejected("会员资格已变化")).when(qualification).verify(r);
        assertEquals("CANCELED",service.consume(r).getStatus());assertEquals(2,stock());assertEquals(0,orderCount());
        assertEquals("PENDING",jdbc.queryForObject("SELECT release_status FROM tb_order_process WHERE order_id=91",String.class));
    }
    @Test void transientQualificationFailureRollsBackAndSameWaitlistIdsCanRetry() {
        var r=reservation(92);r.setSource("WAITLIST");
        var qualification=context.getBean(org.javaup.waitlist.WaitlistQualification.class);
        doThrow(new IllegalStateException("database offline")).when(qualification).verify(r);
        assertThrows(IllegalStateException.class,()->service.consume(r));assertEquals(2,stock());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM tb_order_process",Integer.class));
        doNothing().when(qualification).verify(r);assertEquals("CREATED",service.consume(r).getStatus());
        assertEquals(1,stock());assertEquals(1,orderCount());
    }
}
