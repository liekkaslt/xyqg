package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import org.javaup.seckill.CoreDatabaseGuard;
import org.javaup.database.CorePhysicalDatabase;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import javax.sql.DataSource;
import java.time.Clock;

@Configuration(proxyBeanMethods=false)
@Profile("core")
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
@EnableConfigurationProperties({DataSourceProperties.class,MonthlyOrderProperties.class})
public class MonthlyOrderConfiguration {
    @Bean(name="corePhysicalDataSource")
    @ConfigurationProperties("spring.datasource.hikari")
    public HikariDataSource physicalDataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }
    @Bean public CorePhysicalDatabase corePhysicalDatabase(@Qualifier("corePhysicalDataSource") DataSource physical) throws Exception {
        return new CorePhysicalDatabase(physical);
    }
    @Bean public MonthlyOrderSchema monthlyOrderSchema(@Qualifier("corePhysicalDataSource") DataSource physical,
                                                       MonthlyOrderProperties properties,CorePhysicalDatabase database) throws Exception {
        CoreDatabaseGuard.verifyPhysical(database,properties.getSchema());
        var schema=new MonthlyOrderSchema(physical,database,Clock.systemUTC(),properties.getPrecreateMonths(),"validate".equals(properties.getSchemaMode()));
        schema.prepare();
        if(!"validate".equals(properties.getSchemaMode())) database.locked(() -> {
            database.mapper().createReconcileIssue(database.isMysql());
            database.mapper().createReconcileCursor(database.isMysql());
            return null;
        });
        database.mapper().verifyReconcileIssue();database.mapper().verifyReconcileCursor();
        new org.javaup.reminder.ReminderSchema(database).prepare("validate".equals(properties.getSchemaMode()));
        new org.javaup.recovery.RecoverySchema(database).prepare("validate".equals(properties.getSchemaMode()));
        for(String table:java.util.List.of("tb_core_reconcile_issue","tb_core_reconcile_cursor"))
            if(!"InnoDB".equalsIgnoreCase(database.engine(table)))
                throw new IllegalStateException("对账表必须使用 InnoDB: "+table);
        return schema;
    }
    @Bean(destroyMethod="close") public MonthlyOrderRuntime monthlyOrderRuntime(MonthlyOrderSchema schema,
            @Qualifier("corePhysicalDataSource") DataSource physical,MonthlyOrderProperties properties) throws Exception {
        return new MonthlyOrderRuntime(schema,physical,properties,"xyqg_orders");
    }
    @Bean(name="dataSource",destroyMethod="") @Primary
    public DataSource dataSource(MonthlyOrderRuntime runtime) { return runtime.dataSource(); }
}
