package org.javaup.orders;

import org.javaup.database.*;
import org.javaup.database.mapper.CoreSchemaMapper;
import org.javaup.id.OrderIdTime;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

/** Physical DDL and checkpointed migration use a private MyBatis-Plus factory, not the logical order datasource. */
public final class MonthlyOrderSchema {
    public static final String LEGACY="tb_voucher_order_legacy";
    private final CorePhysicalDatabase database;
    private final CoreSchemaMapper mapper;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int precreateMonths;
    private final boolean validateOnly;
    public MonthlyOrderSchema(DataSource physical,Clock clock,int precreateMonths) throws SQLException {
        this(physical,new CorePhysicalDatabase(physical),clock,precreateMonths);
    }
    public MonthlyOrderSchema(DataSource physical,CorePhysicalDatabase database,Clock clock,int precreateMonths) {
        this(physical,database,clock,precreateMonths,false);
    }
    public MonthlyOrderSchema(DataSource physical,CorePhysicalDatabase database,Clock clock,int precreateMonths,boolean validateOnly) {
        this.validateOnly=validateOnly;
        this.database=database;this.mapper=database.mapper();this.tx=new TransactionTemplate(new DataSourceTransactionManager(physical));
        this.clock=clock;this.precreateMonths=precreateMonths;
    }
    public void prepare() {
        if(validateOnly) { validateExisting();return; }
        database.locked(()->{
            if(exists("tb_voucher_order") && exists(LEGACY))
                throw new IllegalStateException("原订单表与归档同时存在，拒绝自动覆盖；请检查是否误跑了初始化 SQL");
            if(exists(LEGACY) && (!exists("tb_order_month_catalog") || !exists("tb_order_month_migration")
                    || !exists("tb_user_order_index_0") || !exists("tb_user_order_index_1")))
                throw new IllegalStateException("已迁移订单的目录、检查点或用户索引丢失，拒绝创建空表，请从备份恢复");
            mapper.createCatalog(database.isMysql());mapper.createCheckpoint(database.isMysql());
            mapper.createOrderTable(new SqlTableName("tb_voucher_order_template"),database.isMysql());
            for(int i=0;i<2;i++) mapper.createIndexTable(new SqlTableName("tb_user_order_index_"+i),database.isMysql());
            requireInnoDB("tb_user_order_index_0");requireInnoDB("tb_user_order_index_1");
            requireInnoDB("tb_order_month_catalog");requireInnoDB("tb_order_month_migration");
            mapper.insertCheckpoint();
            if(exists("tb_voucher_order")) mapper.archiveOriginal();
            migrate();ensureUpcoming();
            for(String month:months()) if(!exists(table(month).getName()))
                throw new IllegalStateException("已登记的订单月表丢失，拒绝创建空表: "+month);
            return null;
        });
    }
    private void migrate() {
        SchemaCheckpoint checkpoint=mapper.checkpoint();
        if("DONE".equals(checkpoint.getStatus())) return;
        if(exists(LEGACY) && mapper.invalidLegacyIds()!=0) throw new IllegalStateException("归档包含不合法的订单号，迁移未完成");
        long after=checkpoint.getLastOrderId();
        while(exists(LEGACY)) {
            List<CoreVoucherOrder> rows=mapper.legacyPage(after);
            if(rows.isEmpty()) break;
            rows.stream().map(r->OrderIdTime.suffix(OrderIdTime.month(r.getId()))).distinct().forEach(this::ensureMonth);
            tx.executeWithoutResult(status->{
                for(CoreVoucherOrder row:rows) copy(row);
                mapper.advanceCheckpoint(rows.get(rows.size()-1).getId(),rows.size());
            });
            after=rows.get(rows.size()-1).getId();
        }
        long source=exists(LEGACY)?mapper.legacyCount():0;
        if(source!=mapper.checkpoint().getCopiedRows()) throw new IllegalStateException("归档行数与迁移检查点不一致，拒绝上线");
        mapper.finishCheckpoint();
    }
    private void copy(CoreVoucherOrder row) {
        row.setCreateTime(LocalDateTime.ofInstant(OrderIdTime.issuedAt(row.getId()),OrderIdTime.ZONE));
        SqlTableName target=new SqlTableName(OrderIdTime.table(row.getId()));
        try { mapper.insertOrder(target,row); }
        catch(DuplicateKeyException duplicate) {
            if(!row.equals(mapper.findOrder(target,row.getId())))
                throw new IllegalStateException("已有月表订单与归档冲突: "+row.getId(),duplicate);
        }
        SqlTableName index=new SqlTableName("tb_user_order_index_"+Math.floorMod(row.getUserId(),2));
        mapper.insertIndex(index,row);
        UserOrderIndexRow indexed=mapper.findIndex(index,row.getUserId(),row.getId());
        if(indexed==null || indexed.getVoucherId()!=row.getVoucherId() || !Objects.equals(indexed.getCreateTime(),row.getCreateTime()))
            throw new IllegalStateException("用户订单索引与归档冲突: "+row.getId());
    }
    public List<String> months() { return mapper.months(); }
    public List<String> maintain() {
        if(validateOnly) { validateExisting();return months(); }
        return database.locked(()->{ensureUpcoming();return months();});
    }
    private void validateExisting() {
        if(exists("tb_voucher_order") || !exists(LEGACY))
            throw new IllegalStateException("只校验模式要求已有月表迁移完成，请先在受控升级中完成迁移");
        for(String name:List.of("tb_order_month_catalog","tb_order_month_migration","tb_user_order_index_0","tb_user_order_index_1")) {
            if(!exists(name)) throw new IllegalStateException("只校验模式发现表缺失: "+name);
            requireInnoDB(name);
        }
        SchemaCheckpoint checkpoint=mapper.checkpoint();
        if(checkpoint==null || !"DONE".equals(checkpoint.getStatus())) throw new IllegalStateException("订单迁移尚未完成");
        List<String> registered=months();
        for(String month:registered) {
            String target=table(month).getName();
            if(!exists(target)) throw new IllegalStateException("只校验模式发现月表丢失: "+target);
            requireInnoDB(target);
        }
        YearMonth current=YearMonth.from(clock.instant().atZone(OrderIdTime.ZONE));
        for(int i=-1;i<=precreateMonths;i++) {
            String month=OrderIdTime.suffix(current.plusMonths(i));
            if(!registered.contains(month)) throw new IllegalStateException("只校验模式缺少预建月份: "+month);
        }
    }
    private void ensureUpcoming() {
        YearMonth current=YearMonth.from(clock.instant().atZone(OrderIdTime.ZONE));
        for(int i=-1;i<=precreateMonths;i++) ensureMonth(OrderIdTime.suffix(current.plusMonths(i)));
    }
    private void ensureMonth(String month) {
        SqlTableName target=table(month);
        if(mapper.registered(month)>0) {
            if(!exists(target.getName())) throw new IllegalStateException("已登记的订单月表丢失: "+target.getName());
            requireInnoDB(target.getName());return;
        }
        mapper.createOrderTable(target,database.isMysql());requireInnoDB(target.getName());mapper.registerMonth(month);
    }
    private void requireInnoDB(String table) {
        if(database.isMysql() && !"InnoDB".equalsIgnoreCase(database.engine(table)))
            throw new IllegalStateException("订单相关表必须使用 InnoDB: "+table);
    }
    private static SqlTableName table(String month) { return new SqlTableName("tb_voucher_order_"+month); }
    public boolean exists(String table) { return database.exists(table); }
}
