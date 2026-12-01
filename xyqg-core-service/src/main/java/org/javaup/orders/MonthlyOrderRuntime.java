package org.javaup.orders;

import org.apache.shardingsphere.driver.api.ShardingSphereDataSourceFactory;
import org.apache.shardingsphere.driver.jdbc.core.connection.ShardingSphereConnection;
import org.apache.shardingsphere.infra.config.algorithm.AlgorithmConfiguration;
import org.apache.shardingsphere.sharding.api.config.ShardingRuleConfiguration;
import org.apache.shardingsphere.sharding.api.config.rule.ShardingTableRuleConfiguration;
import org.apache.shardingsphere.sharding.api.config.strategy.sharding.StandardShardingStrategyConfiguration;
import org.javaup.sharding.OrderMonthShardingAlgorithm;
import org.javaup.sharding.UserOrderIndexShardingAlgorithm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;

/** One physical datasource: stock, process, index and order remain a LOCAL transaction. */
public final class MonthlyOrderRuntime implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(MonthlyOrderRuntime.class);
    private final MonthlyOrderSchema schema;
    private final DataSource logical;
    private volatile List<String> registered;

    public MonthlyOrderRuntime(MonthlyOrderSchema schema, DataSource physical, MonthlyOrderProperties properties, String databaseName) throws SQLException {
        this.schema=schema;
        registered=List.copyOf(schema.months());
        Properties props=new Properties();
        props.setProperty("sql-show",Boolean.toString(properties.isSqlShow()));
        logical=ShardingSphereDataSourceFactory.createDataSource(databaseName,Map.of("core",physical),List.of(rule(registered)),props);
        log.info("ORDER_MONTH_READY months={} indexShards=2 localTransaction=true",registered);
    }
    public DataSource dataSource() { return logical; }
    public List<String> registeredMonths() { return registered; }

    static ShardingRuleConfiguration rule(List<String> months) {
        if (months.isEmpty()) throw new IllegalStateException("没有可用订单月表");
        var rule=new ShardingRuleConfiguration();
        var orders=new ShardingTableRuleConfiguration("tb_voucher_order",months.stream()
                .map(m -> "core.tb_voucher_order_"+m).collect(Collectors.joining(",")));
        orders.setTableShardingStrategy(new StandardShardingStrategyConfiguration("id","order_month"));
        rule.getTables().add(orders);
        var index=new ShardingTableRuleConfiguration("tb_user_order_index","core.tb_user_order_index_$->{0..1}");
        index.setTableShardingStrategy(new StandardShardingStrategyConfiguration("user_id","user_index"));
        rule.getTables().add(index);
        rule.getShardingAlgorithms().put("order_month",algorithm(OrderMonthShardingAlgorithm.class));
        rule.getShardingAlgorithms().put("user_index",algorithm(UserOrderIndexShardingAlgorithm.class));
        return rule;
    }
    private static AlgorithmConfiguration algorithm(Class<?> type) {
        Properties props=new Properties();
        props.setProperty("strategy","STANDARD"); props.setProperty("algorithmClassName",type.getName());
        return new AlgorithmConfiguration("CLASS_BASED",props);
    }
    public synchronized void refresh() throws SQLException {
        List<String> current=schema.maintain();
        if (registered.equals(current)) return;
        try(var connection=logical.getConnection()) {
            var sharding=(ShardingSphereConnection)connection;
            sharding.getContextManager().alterRuleConfiguration(sharding.getDatabaseName(),List.of(rule(current)));
        }
        registered=List.copyOf(current);
        log.info("ORDER_MONTH_ROUTES_UPDATED months={}",registered);
    }
    @Scheduled(fixedDelayString="${orders.monthly.maintenance-millis:60000}")
    public void maintain() {
        try { refresh(); }
        catch(Exception e) { log.error("ORDER_MONTH_MAINTENANCE_FAILED; existing routes retained",e); }
    }
    @Override public void close() throws Exception { ((AutoCloseable)logical).close(); }
}
