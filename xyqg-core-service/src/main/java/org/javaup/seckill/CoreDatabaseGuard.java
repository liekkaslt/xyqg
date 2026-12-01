package org.javaup.seckill;

import org.javaup.database.*;
import javax.sql.DataSource;

/** Physical validation runs before DDL. All explicit SQL goes through the bootstrap MP mapper. */
public final class CoreDatabaseGuard {
    private CoreDatabaseGuard() { }
    public static void verifyPhysical(CorePhysicalDatabase database,String expectedSchema) {
        if(!database.isMysql() || !expectedSchema.equals(database.catalog()))
            throw new IllegalStateException("核心交易必须使用同一物理 MySQL 库: "+expectedSchema);
        var mapper=database.mapper();mapper.verifyProcess();mapper.verifyStock();
        try { mapper.verifyVersion();mapper.verifyCacheTask(); }
        catch(org.springframework.dao.DataAccessException e) {
            throw new IllegalStateException("请先执行增量 SQL：sql/core/02_activity_cache.sql，不要重跑初始化 SQL",e);
        }
        for(EngineInfo row:mapper.coreEngines(expectedSchema)) if(!"InnoDB".equalsIgnoreCase(row.getEngine()))
            throw new IllegalStateException("核心交易表必须使用 InnoDB: "+row.getTableName());
        String source=database.exists("tb_voucher_order")?"tb_voucher_order":"tb_voucher_order_legacy";
        mapper.verifyOrder(new SqlTableName(source));
    }
}
