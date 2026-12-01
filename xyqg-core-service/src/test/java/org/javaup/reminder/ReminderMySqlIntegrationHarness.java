package org.javaup.reminder;

import org.apache.shardingsphere.driver.api.ShardingSphereDataSourceFactory;
import org.apache.shardingsphere.sharding.api.config.ShardingRuleConfiguration;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.mapper.*;
import org.javaup.orders.MonthlyOrderRuntime;
import org.javaup.persistence.MyBatisTestSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Opt-in real MySQL regression. Creates and drops only its own random schema; never uses xyqg_core. */
public final class ReminderMySqlIntegrationHarness {
    public static void main(String[] args) throws Exception {
        String host=args[0],user=args[2],password=System.getenv("XYQG_MYSQL_CHECK_PASSWORD");int port=Integer.parseInt(args[1]);
        if(!host.matches("[A-Za-z0-9.:-]+") || port<1 || port>65535 || password==null)throw new IllegalArgumentException("Explicit MySQL test connection required");
        String schema="xyqg_test_reminder_"+UUID.randomUUID().toString().replace("-","");
        if(!schema.matches("xyqg_test_reminder_[a-f0-9]{32}"))throw new AssertionError("Unowned schema");
        String base="jdbc:mysql://"+host+":"+port+"/";
        String options="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
        boolean created=false;AutoCloseable logical=null;
        try(var control=DriverManager.getConnection(base+options,user,password)) {
            try {
                try(var s=control.createStatement()){s.executeUpdate("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4");created=true;}
                System.out.println("REMINDER_MYSQL_OWNED_SCHEMA "+schema);
                var physical=new DriverManagerDataSource(base+schema+options,user,password);var db=new JdbcTemplate(physical);
                db.execute("CREATE TABLE tb_voucher(id BIGINT PRIMARY KEY,title VARCHAR(255),status INT) ENGINE=InnoDB");
                db.execute("CREATE TABLE tb_seckill_voucher(voucher_id BIGINT PRIMARY KEY,stock INT,begin_time TIMESTAMP(3),end_time TIMESTAMP(3),detail_version BIGINT DEFAULT 1,update_time TIMESTAMP) ENGINE=InnoDB");
                var f=new ReminderIntegrationTest();f.physical=new CorePhysicalDatabase(physical);new ReminderSchema(f.physical).prepare(false);
                db.execute("CREATE TABLE tb_voucher_order_202611(id BIGINT PRIMARY KEY,user_id BIGINT,voucher_id BIGINT)");
                for(int i=0;i<2;i++)db.execute("CREATE TABLE tb_user_order_index_"+i+"(user_id BIGINT,order_id BIGINT,PRIMARY KEY(user_id,order_id))");
                var factory=MonthlyOrderRuntime.class.getDeclaredMethod("rule",List.class);factory.setAccessible(true);
                var rule=(ShardingRuleConfiguration)factory.invoke(null,List.of("202611"));
                var source=ShardingSphereDataSourceFactory.createDataSource("reminder_mysql_test",Map.of("core",physical),List.of(rule),new Properties());
                logical=(AutoCloseable)source;f.db=new JdbcTemplate(source);
                var sessions=MyBatisTestSupport.sessions(source);sessions.getConfiguration().addMapper(ActivityNoticeMapper.class);
                f.real=sessions.getMapper(ReminderMapper.class);f.notices=sessions.getMapper(ActivityNoticeMapper.class);
                f.transaction=new TransactionTemplate(new DataSourceTransactionManager(source));
                System.out.println("REMINDER_MYSQL_DEFAULT_ISOLATION "+f.db.queryForObject("SELECT @@transaction_isolation",String.class));
                boundary(f,null,true,1,"new-subscription");
                boundary(f,true,false,0,"cancellation");
                boundary(f,false,true,1,"reactivation");
                f.reset();f.failedCursorOwnershipRollsBackAllNoticesAndDeliverySequences();passed("cursor-rollback");
                f.reset();f.expiredOldWorkerCannotWriteAfterAnotherWorkerClaimsTheTask();passed("lease-takeover");
                f.reset();f.aFailedBatchCanBeRetriedWithoutExtraNotificationsOrSequenceIncrements();passed("duplicate-batch");
                f.reset();f.sameUsersSequenceCommitsInOrderAcrossConcurrentActivityTasks();passed("user-commit-order");
                System.out.println("REMINDER_MYSQL_INTEGRATION_PASS scenarios=7 actualMonthlyRouting=true originalDataUntouched=true");
            } finally {
                try {if(logical!=null)logical.close();}
                finally {if(created)try(var s=control.createStatement()){s.executeUpdate("DROP DATABASE "+schema);System.out.println("REMINDER_MYSQL_OWNED_SCHEMA_DROPPED "+schema);}}
            }
        }
    }
    private static void passed(String name){System.out.println("REMINDER_MYSQL_SCENARIO_PASS "+name);}
    private static void boundary(ReminderIntegrationTest f,Boolean initial,boolean active,int expected,String name) throws Exception {
        f.reset();f.plan(42);
        if(initial!=null){f.tx.subscription(42,1001,true);if(!initial)f.tx.subscription(42,1001,false);}
        // Coordinate using the database clock, not the Windows clock, to tolerate VM clock skew.
        var begin=f.db.queryForObject("SELECT TIMESTAMPADD(SECOND,3,CURRENT_TIMESTAMP(3))",LocalDateTime.class);
        f.db.update("UPDATE tb_seckill_voucher SET begin_time=? WHERE voucher_id=42",begin);
        f.db.update("UPDATE tb_activity_reminder_task SET trigger_time=?,next_run_at=? WHERE voucher_id=42",begin,begin);
        long id=f.task(42,1).getId();var writing=new CountDownLatch(1);var release=new CountDownLatch(1);var attempting=new CountDownLatch(1);
        var executor=Executors.newFixedThreadPool(2);
        doAnswer(call->{writing.countDown();if(!release.await(12,TimeUnit.SECONDS))throw new AssertionError("Subscription release timed out");return f.real.subscribe(42,1001,active);})
                .when(f.mapper).subscribe(42,1001,active);
        doAnswer(call->{attempting.countDown();return f.real.lockPlan(42,false,true);}).when(f.mapper).lockPlan(42,false,true);
        try {
            var signup=executor.submit(()->f.tx.subscription(42,1001,active));assertTrue(writing.await(3,TimeUnit.SECONDS));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            while(!f.db.queryForObject("SELECT CURRENT_TIMESTAMP(3)",LocalDateTime.class).isAfter(begin)) {
                if(System.nanoTime()>deadline)throw new AssertionError("Database due time timed out");Thread.sleep(25);
            }
            var batch=executor.submit(()->f.tx.batch(id,f.claim(id)));assertTrue(attempting.await(3,TimeUnit.SECONDS));
            assertFalse(batch.isDone());release.countDown();signup.get(5,TimeUnit.SECONDS);batch.get(5,TimeUnit.SECONDS);
            assertEquals(expected,f.count("tb_activity_notice"),name);
            assertEquals("DONE",f.real.selectById(id).getStatus());assertEquals(active,f.real.subscribed(42,1001));
            assertEquals(100,f.db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class));passed(name);
        } finally {release.countDown();executor.shutdownNow();executor.awaitTermination(5,TimeUnit.SECONDS);}
    }
}
