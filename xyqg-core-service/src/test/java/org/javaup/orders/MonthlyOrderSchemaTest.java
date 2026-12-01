package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import org.javaup.id.OrderIdTime;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.javaup.orders.MonthlyOrderTestSupport.*;

class MonthlyOrderSchemaTest {
    private HikariDataSource ds;
    private JdbcTemplate jdbc;
    private MonthlyOrderSchema schema;
    @BeforeEach void init() throws Exception {
        ds=physical();jdbc=new JdbcTemplate(ds);orderTable(jdbc,"tb_voucher_order");
        schema=new MonthlyOrderSchema(ds,Clock.fixed(Instant.parse("2026-11-24T00:00:00Z"),ZoneOffset.UTC),1);
    }
    @AfterEach void close() { ds.close(); }
    @Test void migrationPreservesArchiveAndNormalizesTimeFromOriginalId() {
        long november=id("2026-11-10T00:00:00.123Z"),december=id("2026-12-01T00:00:00Z");
        oldOrder(jdbc,november,1001,42);oldOrder(jdbc,december,1002,42);
        schema.prepare();schema.prepare();
        assertFalse(schema.exists("tb_voucher_order"));assertTrue(schema.exists(MonthlyOrderSchema.LEGACY));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM tb_voucher_order_legacy",Integer.class));
        assertEquals(OrderIdTime.issuedAt(november),jdbc.queryForObject("SELECT create_time FROM tb_voucher_order_202611 WHERE id=?",java.sql.Timestamp.class,november).toInstant());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_order_index_1 WHERE order_id=?",Integer.class,november));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_order_index_0 WHERE order_id=?",Integer.class,december));
        assertEquals("DONE",jdbc.queryForObject("SELECT status FROM tb_order_month_migration",String.class));
    }
    @Test void conflictRollsBackBatchAndResumesAfterCorrection() {
        schema.prepare();
        long order=id("2026-11-10T00:00:00Z");
        jdbc.update("INSERT INTO tb_voucher_order_legacy(id,user_id,voucher_id,trace_id) VALUES(?,1001,42,7)",order);
        jdbc.update("INSERT INTO tb_voucher_order_202611(id,user_id,voucher_id,trace_id,create_time) VALUES(?,999,42,8,CURRENT_TIMESTAMP)",order);
        jdbc.update("UPDATE tb_order_month_migration SET status='COPYING',last_order_id=0,copied_rows=0");
        assertThrows(IllegalStateException.class,schema::prepare);
        assertEquals(0,jdbc.queryForObject("SELECT copied_rows FROM tb_order_month_migration",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_order_index_1",Integer.class));
        jdbc.update("DELETE FROM tb_voucher_order_202611 WHERE id=?",order);
        schema.prepare();
        assertEquals(1001L,jdbc.queryForObject("SELECT user_id FROM tb_voucher_order_202611 WHERE id=?",Long.class,order));
        assertEquals("DONE",jdbc.queryForObject("SELECT status FROM tb_order_month_migration",String.class));
    }
    @Test void neverRecreatesAnEmptyRegisteredHistoryTable() {
        schema.prepare();jdbc.execute("DROP TABLE tb_voucher_order_202611");
        assertThrows(IllegalStateException.class,schema::prepare);
        assertFalse(schema.exists("tb_voucher_order_202611"));
    }
    @Test void missingDurableIndexFailsClosedInsteadOfSilentlyRecreatingIt() {
        schema.prepare();jdbc.execute("DROP TABLE tb_user_order_index_1");
        assertThrows(IllegalStateException.class,schema::prepare);
        assertFalse(schema.exists("tb_user_order_index_1"));
    }
    @Test void firstDeploymentPrecreatesPreviousMonthForInflightReservations() {
        schema.prepare();assertTrue(schema.months().containsAll(java.util.List.of("202610","202611","202612")));
    }
    @Test void rejectsReinitializedOldTableWithoutOverwritingEitherCopy() {
        schema.prepare();orderTable(jdbc,"tb_voucher_order");
        assertThrows(IllegalStateException.class,schema::prepare);
        assertTrue(schema.exists(MonthlyOrderSchema.LEGACY));assertTrue(schema.exists("tb_voucher_order"));
    }
    @Test void failedSecondMigrationRowRollsBackFirstOrderIndexAndCheckpoint() {
        schema.prepare();
        long first=id("2026-11-10T00:00:00Z"),second=id("2026-11-11T00:00:00Z");
        jdbc.update("INSERT INTO tb_voucher_order_legacy(id,user_id,voucher_id,trace_id) VALUES(?,1001,42,7),(?,1001,42,8)",first,second);
        jdbc.update("INSERT INTO tb_voucher_order_202611(id,user_id,voucher_id,trace_id,create_time) VALUES(?,999,42,8,CURRENT_TIMESTAMP)",second);
        jdbc.update("UPDATE tb_order_month_migration SET status='COPYING',last_order_id=0,copied_rows=0");
        assertThrows(IllegalStateException.class,schema::prepare);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM tb_voucher_order_202611 WHERE id=?",Integer.class,first));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_order_index_1",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT copied_rows FROM tb_order_month_migration",Integer.class));
        jdbc.update("DELETE FROM tb_voucher_order_202611 WHERE id=?",second);schema.prepare();
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_order_index_1",Integer.class));
    }

}
