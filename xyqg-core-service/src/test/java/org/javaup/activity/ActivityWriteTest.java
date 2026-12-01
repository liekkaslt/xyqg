package org.javaup.activity;

import org.h2.jdbcx.JdbcDataSource;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.mapper.CoreActivityMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ActivityWriteTest {
    @Configuration @EnableTransactionManagement static class Config {
        @Bean DataSource dataSource(){JdbcDataSource ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");return ds;}
        @Bean JdbcTemplate jdbc(DataSource ds){return new JdbcTemplate(ds);}
        @Bean PlatformTransactionManager tx(DataSource ds){return new DataSourceTransactionManager(ds);}
        @Bean SqlSessionTemplate sessions(DataSource ds){return MyBatisTestSupport.sessions(ds);}
        @Bean ActivityRepository repository(SqlSessionTemplate sessions){return spy(new ActivityRepository(sessions.getMapper(CoreActivityMapper.class)));}
        @Bean ActivityRedisCache redis(){return mock(ActivityRedisCache.class);}
        @Bean SnowflakeIdGenerator ids(){var ids=mock(SnowflakeIdGenerator.class);when(ids.nextId()).thenReturn(42L);return ids;}
        @Bean org.javaup.mapper.ReminderMapper reminders(){return mock(org.javaup.mapper.ReminderMapper.class);}
        @Bean ActivityWriteService writer(ActivityRepository db,ActivityRedisCache redis,SnowflakeIdGenerator ids,org.javaup.mapper.ReminderMapper reminders){return new ActivityWriteService(db,redis,ids,reminders);}
    }
    AnnotationConfigApplicationContext context;JdbcTemplate jdbc;ActivityWriteService writer;ActivityRepository db;ActivityRedisCache redis;
    @BeforeEach void setup(){
        context=new AnnotationConfigApplicationContext(Config.class);jdbc=context.getBean(JdbcTemplate.class);
        writer=context.getBean(ActivityWriteService.class);db=context.getBean(ActivityRepository.class);redis=context.getBean(ActivityRedisCache.class);
        jdbc.execute("CREATE TABLE tb_voucher(id BIGINT PRIMARY KEY,shop_id BIGINT,title VARCHAR(255) NOT NULL,sub_title VARCHAR(255),rules VARCHAR(1024),pay_value BIGINT,actual_value BIGINT,type INT,status INT,update_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE tb_seckill_voucher(id BIGINT PRIMARY KEY,voucher_id BIGINT,init_stock INT,stock INT,begin_time TIMESTAMP,end_time TIMESTAMP,allowed_levels VARCHAR(100),min_level INT,detail_version BIGINT,update_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE tb_activity_cache_task(voucher_id BIGINT,detail_version BIGINT,task_type VARCHAR(16),status VARCHAR(16) DEFAULT 'PENDING',attempts INT DEFAULT 0,next_attempt_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP,PRIMARY KEY(voucher_id,detail_version,task_type))");
    }
    @AfterEach void close(){context.close();}
    ActivityWriteService.Publish publication(){return new ActivityWriteService.Publish(1L,"title","sub","rules",500,1000,17,LocalDateTime.now().minusHours(1),LocalDateTime.now().plusHours(1),null,null);}
    int count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class);}
    @Test void publicationPersistsMetadataAndBloomTaskInOneTransaction(){
        assertEquals(42,writer.publish(publication()));assertEquals(1,count("tb_voucher"));assertEquals(1,count("tb_activity_cache_task"));
        verify(redis).markPending(42);verify(redis,never()).finishPending(42);
    }
    @Test void taskInsertFailureRollsBackPublicationAndCleansPendingMarker(){
        doThrow(new IllegalStateException("task insert failed")).when(db).addTask(42,1,"BLOOM");
        assertThrows(IllegalStateException.class,()->writer.publish(publication()));
        assertEquals(0,count("tb_voucher"));assertEquals(0,count("tb_seckill_voucher"));verify(redis).finishPending(42);
    }
    @Test void editUsesOptimisticVersionAndDoesNotChangeInventory(){
        writer.publish(publication());long v=writer.edit(42,new ActivityWriteService.Edit(1,"new","sub","rules",600,1000));
        assertEquals(2,v);assertEquals("new",db.find(42).title());assertEquals(17,jdbc.queryForObject("SELECT stock FROM tb_seckill_voucher",Integer.class));
        assertThrows(ActivityQueryException.class,()->writer.edit(42,new ActivityWriteService.Edit(1,"old","sub","rules",500,1000)));
        assertEquals("new",db.find(42).title());assertEquals(2,count("tb_activity_cache_task"));
    }
    @Test void failedInvalidationRemainsDurableAndCanBeRetried(){
        writer.publish(publication());ActivityQueryService local=mock(ActivityQueryService.class);
        doThrow(new IllegalStateException("notification failed")).when(redis).broadcast(42,1);
        var job=new ActivityCacheTaskJob(db,redis,local);job.run();
        assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM tb_activity_cache_task",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT attempts FROM tb_activity_cache_task",Integer.class));
        doNothing().when(redis).broadcast(42,1);jdbc.update("UPDATE tb_activity_cache_task SET next_attempt_at=CURRENT_TIMESTAMP");job.run();
        assertEquals("DONE",jdbc.queryForObject("SELECT status FROM tb_activity_cache_task",String.class));
    }
    @Test void publicationAcceptsCommaSeparatedLevelsWithWhitespace(){
        var p=publication();
        var withLevels=new ActivityWriteService.Publish(p.shopId(),p.title(),p.subTitle(),p.rules(),p.payValue(),p.actualValue(),p.stock(),p.beginTime(),p.endTime(),"1, 2",1);
        assertEquals(42,writer.publish(withLevels));assertEquals("1, 2",db.find(42).allowedLevels());
    }
    @Test void pendingRegistrationIsNotRemovedWhenDatabaseCannotBeChecked(){
        when(redis.abandonedPending()).thenReturn(java.util.Set.of("99"));
        doThrow(new IllegalStateException("database temporarily unavailable")).when(db).find(99);
        new ActivityCacheTaskJob(db,redis,mock(ActivityQueryService.class)).run();
        verify(redis,never()).finishPending(99);
    }
    @Test void reminderTaskFailureRollsBackTheSamePublicationTransaction() {
        var reminders=context.getBean(org.javaup.mapper.ReminderMapper.class);
        doThrow(new IllegalStateException("reminder task failed")).when(reminders).ensureTask(42);
        assertThrows(IllegalStateException.class,()->writer.publish(publication()));
        assertEquals(0,count("tb_voucher"));assertEquals(0,count("tb_seckill_voucher"));assertEquals(0,count("tb_activity_cache_task"));
        verify(redis).finishPending(42);
    }
}
