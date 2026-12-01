package org.javaup.database;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.*;
import org.javaup.database.mapper.CoreSchemaMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.core.io.ClassPathResource;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.function.Supplier;

/** Bootstrap needs its own factory BEFORE the sharded datasource exists. It is not a SqlSessionFactory Spring bean. */
public final class CorePhysicalDatabase {
    private final SqlSessionFactory factory;
    private final CoreSchemaMapper mapper;
    private final boolean mysql;
    private final String catalog;
    private final String schema;
    public CorePhysicalDatabase(DataSource physical) throws SQLException {
        try(var c=physical.getConnection()) {
            mysql=c.getMetaData().getURL().startsWith("jdbc:mysql:");catalog=c.getCatalog();schema=mysql?catalog:c.getSchema();
        }
        try {
            var configuration=new MybatisConfiguration();configuration.setMapUnderscoreToCamelCase(true);
            configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);configuration.setCacheEnabled(false);
            var builder=new MybatisSqlSessionFactoryBean();builder.setDataSource(physical);builder.setConfiguration(configuration);
            builder.setTransactionFactory(new SpringManagedTransactionFactory());
            var global=new GlobalConfig().setDbConfig(new GlobalConfig.DbConfig());global.setBanner(false);builder.setGlobalConfig(global);
            builder.setMapperLocations(new ClassPathResource("bootstrap-mapper/CoreSchemaMapper.xml"));
            factory=builder.getObject();
            mapper=new SqlSessionTemplate(factory).getMapper(CoreSchemaMapper.class);
        } catch(Exception e) { throw new SQLException("无法初始化物理库 MyBatis-Plus Mapper",e); }
    }
    public CoreSchemaMapper mapper() { return mapper; }
    public boolean isMysql() { return mysql; }
    public String catalog() { return catalog; }
    public boolean columnExists(String table,String column) { return mapper.columnExists(schema,table,column)>0; }
    public boolean exists(String table) { return mapper.exists(schema,table)>0; }
    public String engine(String table) { return mapper.engine(catalog,table); }
    public synchronized <T> T locked(Supplier<T> action) {
        if(!mysql) return action.get();
        // The raw SqlSession retains ONE connection for acquisition and release. Batch work uses the template on another connection.
        try(SqlSession lease=factory.openSession(ExecutorType.SIMPLE,true)) {
            CoreSchemaMapper lock=lease.getMapper(CoreSchemaMapper.class);
            if(!Integer.valueOf(1).equals(lock.acquireLock("xyqg_core_order_month_schema")))
                throw new IllegalStateException("另一实例正在迁移订单，请稍后重启");
            try { return action.get(); }
            finally { lock.releaseLock("xyqg_core_order_month_schema"); }
        }
    }
}
