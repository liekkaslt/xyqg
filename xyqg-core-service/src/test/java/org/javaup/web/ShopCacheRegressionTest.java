package org.javaup.web;

import org.h2.jdbcx.JdbcDataSource;
import org.javaup.core.*;
import org.javaup.entity.Shop;
import org.javaup.mapper.ShopMapper;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.redis.*;
import org.javaup.service.impl.ShopServiceImpl;
import org.javaup.util.ServiceLockTool;
import org.junit.jupiter.api.*;
import org.redisson.api.RLock;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real MP writes and transaction callbacks; independent JDBC verifies committed physical values. */
class ShopCacheRegressionTest {
    ShopServiceImpl service;
    RedisCache cache;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    RLock lock;
    Object previousContext;
    GenericApplicationContext context;
    @BeforeEach void setup() {
        previousContext=ReflectionTestUtils.getField(SpringUtil.class,"configurableApplicationContext");
        context=new GenericApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("cache",Map.of("prefix.distinction.name","shop-test")));
        new SpringUtil().initialize(context);
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:shop_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        jdbc=new JdbcTemplate(ds);jdbc.execute("CREATE TABLE tb_shop(id BIGINT PRIMARY KEY,name VARCHAR(100))");
        jdbc.update("INSERT INTO tb_shop(id,name) VALUES(1,'old')");
        var sessions=MyBatisTestSupport.sessions(ds);sessions.getConfiguration().addMapper(ShopMapper.class);
        service=new ShopServiceImpl();ReflectionTestUtils.setField(service,"baseMapper",sessions.getMapper(ShopMapper.class));
        cache=mock(RedisCache.class);ReflectionTestUtils.setField(service,"redisCache",cache);
        var locks=mock(ServiceLockTool.class);lock=mock(RLock.class);
        when(locks.getLock(any(),anyString(),any(String[].class))).thenReturn(lock);
        ReflectionTestUtils.setField(service,"serviceLockTool",locks);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
    }
    @AfterEach void clear() {
        context.close();ReflectionTestUtils.setField(SpringUtil.class,"configurableApplicationContext",previousContext);
    }
    Shop changed(long id) {var shop=new Shop();shop.setId(id);shop.setName("new");return shop;}
    @Test void invalidatesTheActualReadKeysOnlyAfterCommit() {
        doAnswer(call->{assertEquals("new",jdbc.queryForObject("SELECT name FROM tb_shop WHERE id=1",String.class));return null;})
                .when(cache).del(any(RedisKeyBuild.class));
        tx.execute(status->{
            assertTrue(service.update(changed(1)).getSuccess());
            verify(cache,never()).del(any(RedisKeyBuild.class));return null;
        });
        var ordered=inOrder(lock,cache);
        ordered.verify(lock).lock();
        ordered.verify(cache).del(RedisKeyBuild.createRedisKey(RedisKeyManage.CACHE_SHOP_KEY,1));
        ordered.verify(cache).del(RedisKeyBuild.createRedisKey(RedisKeyManage.CACHE_SHOP_KEY_NULL,1));
        ordered.verify(lock).unlock();
    }
    @Test void rollbackLeavesDatabaseAndCacheUnchanged() {
        tx.execute(status->{service.update(changed(1));status.setRollbackOnly();return null;});
        assertEquals("old",jdbc.queryForObject("SELECT name FROM tb_shop WHERE id=1",String.class));
        verifyNoInteractions(cache,lock);
    }
    @Test void missingShopIsNotReportedAsUpdated() {
        assertFalse(tx.execute(status->service.update(changed(99))).getSuccess());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM tb_shop",Integer.class));
        verifyNoInteractions(cache,lock);
    }
}
