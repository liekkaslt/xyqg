package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import org.javaup.id.OrderIdTime;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.UUID;

final class MonthlyOrderTestSupport {
    static HikariDataSource physical() {
        var ds=new HikariDataSource();
        ds.setJdbcUrl("jdbc:h2:mem:orders_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=10000");
        ds.setUsername("sa");ds.setPassword("");ds.setMaximumPoolSize(8);ds.setMinimumIdle(1);
        return ds;
    }
    static long id(String instant) { return OrderIdTime.lowerBound(Instant.parse(instant))+123; }
    static void orderTable(JdbcTemplate jdbc,String table) {
        jdbc.execute("""
            CREATE TABLE %s (
              id BIGINT PRIMARY KEY,user_id BIGINT NOT NULL,voucher_id BIGINT NOT NULL,
              pay_type TINYINT DEFAULT 1,status TINYINT DEFAULT 1,reconciliation_status INT DEFAULT 1,
              create_time TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP,pay_time TIMESTAMP,use_time TIMESTAMP,
              refund_time TIMESTAMP,update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,trace_id BIGINT)
            """.formatted(table));
    }
    static void oldOrder(JdbcTemplate jdbc,long id,long user,long voucher) {
        jdbc.update("INSERT INTO tb_voucher_order(id,user_id,voucher_id,trace_id,create_time) VALUES(?,?,?,?,?)",
                id,user,voucher,id+1,java.sql.Timestamp.from(Instant.parse("2026-11-24T00:00:00Z")));
    }
    private MonthlyOrderTestSupport() { }
}
