package org.javaup.orders;

import org.javaup.database.CorePhysicalDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.time.*;
import static org.javaup.orders.MonthlyOrderTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class MonthlySchemaValidationTest {
    private static final Clock CLOCK=Clock.fixed(Instant.parse("2026-11-24T00:00:00Z"),ZoneOffset.UTC);
    // This connection rejects every non-SELECT statement, including accidental DDL in maintenance.
    private DataSource selectOnly(DataSource source) {
        return new AbstractDataSource() {
            @Override public Connection getConnection() throws SQLException {
                Connection delegate=source.getConnection();
                return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
                    if(method.getName().equals("createStatement")) throw new AssertionError("Validation cannot execute raw statements");
                    if(method.getName().equals("prepareStatement") && !((String)args[0]).stripLeading().toUpperCase(java.util.Locale.ROOT).startsWith("SELECT"))
                        throw new AssertionError("Validation attempted a database mutation: "+args[0]);
                    try { return method.invoke(delegate,args); }
                    catch(InvocationTargetException e) { throw e.getCause(); }
                });
            }
            @Override public Connection getConnection(String username,String password) throws SQLException { return getConnection(); }
        };
    }
    @Test void readyDatabaseStartsAndMaintainsWithSelectStatementsOnly() throws Exception {
        try(var ds=physical()) {
            var jdbc=new JdbcTemplate(ds);orderTable(jdbc,"tb_voucher_order");new MonthlyOrderSchema(ds,CLOCK,1).prepare();
            DataSource reads=selectOnly(ds);
            var validation=new MonthlyOrderSchema(reads,new CorePhysicalDatabase(reads),CLOCK,1,true);
            validation.prepare();assertEquals(java.util.List.of("202610","202611","202612"),validation.maintain());
        }
    }
    @Test void unmigratedDatabaseIsRejectedWithoutCreatingAnything() throws Exception {
        try(var ds=physical()) {
            var jdbc=new JdbcTemplate(ds);orderTable(jdbc,"tb_voucher_order");DataSource reads=selectOnly(ds);
            var validation=new MonthlyOrderSchema(reads,new CorePhysicalDatabase(reads),CLOCK,1,true);
            assertThrows(IllegalStateException.class,validation::prepare);
            assertFalse(validation.exists("tb_order_month_catalog"));assertTrue(validation.exists("tb_voucher_order"));
        }
    }
    @Test void missingMonthIsRejectedWithoutRecreatingAnEmptyTable() throws Exception {
        try(var ds=physical()) {
            var jdbc=new JdbcTemplate(ds);orderTable(jdbc,"tb_voucher_order");new MonthlyOrderSchema(ds,CLOCK,1).prepare();
            jdbc.execute("DROP TABLE tb_voucher_order_202611");DataSource reads=selectOnly(ds);
            var validation=new MonthlyOrderSchema(reads,new CorePhysicalDatabase(reads),CLOCK,1,true);
            assertThrows(IllegalStateException.class,validation::prepare);assertFalse(validation.exists("tb_voucher_order_202611"));
        }
    }
}
