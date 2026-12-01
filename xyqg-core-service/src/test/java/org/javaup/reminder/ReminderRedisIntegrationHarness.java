package org.javaup.reminder;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.config.WebExceptionAdvice;
import org.javaup.execute.RateLimitHandler;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.seckill.*;
import org.javaup.utils.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/** Opt-in test: its own Redis, H2 and two independent SSE hubs; no virtual-machine business writes. */
public final class ReminderRedisIntegrationHarness {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args) throws Exception {
        int port=Integer.parseInt(args[0]);if(port<=1024 || port>65535)throw new IllegalArgumentException("Disposable port required");
        var connection=new LettuceConnectionFactory("127.0.0.1",port);connection.afterPropertiesSet();connection.start();
        var redis=new StringRedisTemplate(connection);var f=new ReminderIntegrationTest();f.init();f.reset();f.plan(42);
        var core=new CoreSeckillProperties();core.setRedisPrefix("test-reminder-"+UUID.randomUUID());
        var gate=new SalePlanGate(redis,core);var reservations=new RedisReservations(redis,new ObjectMapper(),core);
        var props=new ReminderProperties();var registry=new SimpleMeterRegistry();
        var hub1=new NoticeHub(redis,props,registry);var hub2=new NoticeHub(redis,props,registry);
        var signal1=new RedisNoticeSignal(redis,hub1,core);var signal2=new RedisNoticeSignal(redis,hub2,core);
        var executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"test-reminder-pubsub");t.setDaemon(true);return t;});
        var relay=new RedisMessageListenerContainer();relay.setConnectionFactory(connection);relay.setTaskExecutor(executor);
        relay.addMessageListener((message,pattern)->signal2.receive(message.getBody()),new ChannelTopic(signal1.channel()));relay.afterPropertiesSet();relay.start();
        try {
            long deadline=System.currentTimeMillis()+3000;
            while(redis.convertAndSend(signal1.channel(),"{}")<1 && System.currentTimeMillis()<deadline)Thread.sleep(20);
            var tx=f.proxy(new ReminderTransactions(f.mapper,f.activities,f.cache,f.local,gate,f.physical,signal1,props));
            var inbox=f.proxy(new NoticeService(f.notices,signal1));tx.syncPlan(42);tx.subscription(42,1001,true);reservations.initialize(42,100);
            long old=f.task(42,1).getId();
            doThrow(new IllegalStateException("simulated rollback")).when(f.activities).addTask(anyLong(),anyLong(),anyString());
            try{tx.reschedule(42,new ReminderTransactions.Change(1,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4)));throw new AssertionError("Rollback expected");}
            catch(IllegalStateException expected){check(gate.snapshot(42).contains("CHANGING"),"Rollback must retain a closed gate");}
            var activity=new SeckillVoucherFullModel().setVoucherId(42L).setStatus(1).setBeginTime(LocalDateTime.now().minusHours(1)).setEndTime(LocalDateTime.now().plusHours(1));
            var r=new Reservation();r.setUserId("2002");r.setVoucherId("42");r.setOrderId("9007199254741001");r.setTraceId("9007199254741002");r.setReservedAtMs(System.currentTimeMillis());
            try{reservations.reserve(r,activity);throw new AssertionError("Closed plan must reject");}catch(org.javaup.exception.XyqgFrameException expected){}
            tx.syncPlan(42);check(gate.snapshot(42).contains("ACTIVE"),"Committed old plan must reopen after rollback");
            try{reservations.reserve(r,activity);throw new AssertionError("Stale cached opening time must reject");}catch(org.javaup.exception.XyqgFrameException expected){}
            doNothing().when(f.activities).addTask(anyLong(),anyLong(),anyString());
            tx.reschedule(42,new ReminderTransactions.Change(1,LocalDateTime.now().plusHours(3),LocalDateTime.now().plusHours(4)));tx.syncPlan(42);
            tx.wake(old,42,1);check(f.real.subscribed(42,1001),"Rescheduling must preserve subscription");
            check(f.count("tb_activity_notice")==0,"Obsolete wake must not notify");
            // Advance this isolated fixture's business time without waiting three real hours.
            f.due(42);tx.syncPlan(42);long task=f.task(42,2).getId();
            redis.opsForHash().putAll(RedisConstants.LOGIN_USER_KEY+"isolated-session",Map.of("id","1001","nickName","test"));
            var controller=new ReminderController(tx,f.mapper,props,new ActivityCacheProperties(),mock(RateLimitHandler.class),inbox,hub2);
            var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new WebExceptionAdvice())
                    .addInterceptors(new RefreshTokenInterceptor(redis),new LoginInterceptor()).build();
            var stream=mvc.perform(get("/notices/stream").header("Authorization","isolated-session")).andExpect(request().asyncStarted()).andReturn();
            tx.wake(task,42,2);tx.batch(task,f.claim(task));
            deadline=System.currentTimeMillis()+3000;
            while(System.currentTimeMillis()<deadline && !stream.getResponse().getContentAsString().contains("notice-changed"))Thread.sleep(10);
            check(stream.getResponse().getContentAsString().contains("notice-changed"),"A second instance must receive the committed notice hint through Redis");
            check(inbox.summary(1001).unread()==1 && "1".equals(inbox.summary(1001).latestSequence()),"Persisted inbox must be readable after hint");
            var notice=inbox.page(1001,null,0L,20).items().get(0);inbox.read(1001,notice.getId());
            check(inbox.summary(1001).unread()==0,"Read state must be durable");tx.wake(task,42,2);
            check(f.count("tb_activity_notice")==1 && "DONE".equals(f.real.selectById(task).getStatus()),"Duplicate wake must preserve the one notification");
            check("100".equals(reservations.stockValue(42)) && f.db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=42",Integer.class)==100,"Reminder workflow must not change inventory");
            check(UserHolder.getUser()==null,"SSE async request must release its thread identity");
            System.out.println("REMINDER_INTEGRATION_PASS rollbackGate=true obsoleteWakeIgnored=true secondInstanceSse=true durableInbox=true duplicateSafe=true inventoryUnchanged=true");
        }finally{relay.destroy();executor.shutdownNow();signal1.close();signal2.close();hub1.stop();hub2.stop();connection.destroy();UserHolder.removeUser();}
    }
}
