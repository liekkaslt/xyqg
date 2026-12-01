package org.javaup.persistence;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.LocalCacheScope;
import org.javaup.mapper.*;
import org.javaup.orders.MyOrderQueryService;
import org.javaup.seckill.CoreOrderRepository;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import javax.sql.DataSource;

/** Use the real MP SQL engine; independent JDBC fixtures/assertions deliberately verify physical state. */
public final class MyBatisTestSupport {
    public static SqlSessionTemplate sessions(DataSource source) {
        try {
            var configuration=new MybatisConfiguration();configuration.setMapUnderscoreToCamelCase(true);
            configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);configuration.setCacheEnabled(false);
            var builder=new MybatisSqlSessionFactoryBean();builder.setConfiguration(configuration);builder.setDataSource(source);
            builder.setTransactionFactory(new SpringManagedTransactionFactory());
            builder.setGlobalConfig(new GlobalConfig().setBanner(false).setDbConfig(new GlobalConfig.DbConfig()));
            builder.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/*.xml"));
            var factory=builder.getObject();
            for(Class<?> mapper:new Class<?>[]{CoreOrderProcessMapper.class,CoreStockMapper.class,CoreOrderMapper.class,
                    CoreUserOrderIndexMapper.class,CoreActivityMapper.class,VoucherMapper.class}) {
                if(!factory.getConfiguration().hasMapper(mapper)) factory.getConfiguration().addMapper(mapper);
            }
            return new SqlSessionTemplate(factory);
        } catch(Exception e) { throw new IllegalStateException("MyBatis-Plus test factory failed",e); }
    }
    public static CoreOrderRepository orders(SqlSessionTemplate sessions) {
        return new CoreOrderRepository(sessions.getMapper(CoreOrderProcessMapper.class),sessions.getMapper(CoreStockMapper.class),
                sessions.getMapper(CoreOrderMapper.class),sessions.getMapper(CoreUserOrderIndexMapper.class));
    }
    public static MyOrderQueryService queries(SqlSessionTemplate sessions) {
        return new MyOrderQueryService(sessions.getMapper(CoreUserOrderIndexMapper.class),sessions.getMapper(CoreOrderMapper.class),sessions.getMapper(VoucherMapper.class));
    }
    private MyBatisTestSupport() { }
}
