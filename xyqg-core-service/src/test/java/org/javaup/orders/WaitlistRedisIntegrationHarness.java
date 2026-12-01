package org.javaup.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.id.OrderIdTime;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.reconciliation.*;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.waitlist.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;

/** Opt-in harness launched by scripts/test-waitlist-integration.py against its OWN disposable Redis. */
public final class WaitlistRedisIntegrationHarness {
    private static void check(boolean value,String reason) { if(!value)throw new AssertionError(reason); }
    public static void main(String[] args) throws Exception {
        int port=Integer.parseInt(args[0]);if(port<=1024 || port>65535)throw new IllegalArgumentException("Disposable port required");
        var connection=new LettuceConnectionFactory("127.0.0.1",port);connection.afterPropertiesSet();connection.start();
        var template=new StringRedisTemplate(connection);
        var f=new CoreReconciliationIntegrationTest();f.init();
        try {
            for(String scenario:List.of("handoff","lost-response","qualification-rejected","terminal-state-corruption"))run(f,template,scenario);
        } finally { f.close();connection.destroy(); }
    }
    private static void run(CoreReconciliationIntegrationTest f,StringRedisTemplate template,String scenario) throws Exception {
        f.setup();f.db.update("UPDATE tb_seckill_voucher SET stock=1 WHERE voucher_id=42");
        var props=new CoreSeckillProperties();var json=new ObjectMapper();var redis=new RedisReservations(template,json,props);
        template.delete(redis.keys("42"));redis.initialize(42,1);
        var store=new RedisWaitlistStore(redis,props);
        var qualification=mock(WaitlistQualification.class);
        if(scenario.equals("qualification-rejected"))doAnswer(call->{
            Reservation r=call.getArgument(0);if("2002".equals(r.getUserId()))throw new WaitlistQualification.Rejected("会员资格变化");return null;
        }).when(qualification).verify(any());
        var target=new CoreOrderTransactionService(f.repository,redis,qualification);
        var proxy=new ProxyFactory(target);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(f.tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));
        var transactions=(CoreOrderTransactionService)proxy.getProxy();
        var activity=new SeckillVoucherFullModel().setVoucherId(42L).setStatus(1)
                .setBeginTime(LocalDateTime.now().minusHours(1)).setEndTime(LocalDateTime.now().plusHours(1));
        var vouchers=mock(ISeckillVoucherService.class);when(vouchers.queryByVoucherId(42L)).thenReturn(activity);
        List<Reservation> delivered=new ArrayList<>();
        OrderMessageSender sender=r->{ delivered.add(json.readValue(json.writeValueAsString(r),Reservation.class));return "isolated-test-message"; };
        var coordinator=new CoreWaitlistCoordinator(redis,store,vouchers,sender,new ReconcileRecords(f.mapper));
        var settlement=new CoreOrderSettlement(f.repository,coordinator,props,new SimpleMeterRegistry());
        long base=OrderIdTime.lowerBound(Instant.parse("2026-11-25T00:00:00Z"));
        var request=new Reservation();request.setOrderId(Long.toString(base+100));request.setTraceId(Long.toString(base+101));
        request.setUserId("1001");request.setVoucherId("42");request.setReservedAtMs(System.currentTimeMillis());
        template.opsForValue().set(redis.keys("42").get(8),json.writeValueAsString(Map.of("state","ACTIVE","version",1,"beginMs",RedisReservations.window(activity).beginMs(),"endMs",RedisReservations.window(activity).endMs(),"status",1)));
        request=redis.reserve(request,activity);
        var b=signup(store,activity,2002,base+200);
        if(List.of("handoff","qualification-rejected").contains(scenario))signup(store,activity,3003,base+300);
        OrderProcess canceled=transactions.cancel(request,false);
        if(scenario.equals("lost-response")) {
            redis.settleWithWaitlist(canceled,RedisReservations.window(activity)); // Commit Redis; discard the response and send no MQ message.
            check(delivered.isEmpty(),"A lost response must not synthesize a dispatch");
            var dispatch=mock(org.javaup.recovery.BackgroundOrderDispatcher.class);
            when(dispatch.send(any())).thenAnswer(call->{sender.send(call.getArgument(0));return "CONFIRMED";});
            new CoreRecoveryJob(f.repository,redis,transactions,settlement,dispatch,props).recover();
        } else settlement.synchronize(canceled);
        check(!delivered.isEmpty(),"Allocated request must be dispatched or recovered");
        check(delivered.get(0).getOrderId().equals(b.getOrderId()),"Recovery must preserve the signup's exact string ID");
        check("0".equals(redis.stockValue(42)),"Transfer must not expose another available unit");
        for(int i=0;i<delivered.size();i++) {
            check(i<30,"Unexpected repeated handoff cycle");
            var p=transactions.consume(delivered.get(i));
            if(scenario.equals("terminal-state-corruption")) {
                String stateKey=redis.keys("42").get(6);
                String validEntry=(String)template.opsForHash().get(stateKey,"2002");
                template.opsForHash().put(stateKey,"2002","{\"broken\":true}");
                check("DONE".equals(settlement.synchronizeResult(p)),"Durable diagnostic allows the already-settled order to finish");
                check(store.waiting(42)==0,"The damaged waiter is no longer in the queue");
                var reconciliation=new CoreReconciliationService(f.processes,f.orders,f.indexes,f.mapper,redis,f.repair,settlement,
                        f.records,f.properties,new OrderRouteGuard(f.runtime),f.physical);
                reconciliation.inspectOrder(p.getOrderId());
                check(f.count("tb_core_reconcile_issue")==1,"Repeated terminal observations must identify the same order");
                check(f.db.queryForObject("SELECT user_id FROM tb_core_reconcile_issue",Long.class)==2002,"Diagnostic must belong to the actual waiter");
                reconciliation.work();
                check("MANUAL".equals(f.issueStatus("WAITLIST_STATE_INVALID")),"Empty queue must not hide a damaged terminal entry");
                check("{\"broken\":true}".equals(template.opsForHash().get(stateKey,"2002")),"Read-only reconciliation must preserve evidence");
                template.opsForHash().put(stateKey,"2002",validEntry);
                settlement.synchronize(p); // Replay the proven database terminal to update the repaired entry.
                f.db.update("UPDATE tb_core_reconcile_issue SET next_attempt_at=CURRENT_TIMESTAMP");
                reconciliation.work();
                check("RESOLVED".equals(f.issueStatus("WAITLIST_STATE_INVALID")),"Only a valid matching terminal entry can resolve its issue");
            } else settlement.synchronize(p);
            transactions.consume(delivered.get(i)); // Duplicate MQ delivery cannot deduct again.
        }
        check("CANCELED".equals(transactions.consume(request).getStatus()),"Late original message must remain canceled");
        check(f.count("tb_voucher_order_202611")==1,"Exactly one physical monthly order expected");
        check(f.stock()==0 && "0".equals(redis.stockValue(42)),"MySQL/Redis stock must agree and conserve the one original unit");
        long winner=scenario.equals("qualification-rejected")?3003:2002;
        check(f.db.queryForObject("SELECT user_id FROM tb_voucher_order_202611",Long.class)==winner,"FIFO/qualification winner mismatch");
        check(store.current(42,winner).entry().getStatus().equals("CREATED"),"Waitlist UI state must reach CREATED");
        if(scenario.equals("qualification-rejected"))check(store.current(42,2002).entry().getStatus().equals("CANCELED"),"Rejected waiter must be canceled durably");
        if(scenario.equals("handoff")) {
            for(int i=0;i<3;i++)settlement.synchronize(canceled);
            check(store.current(42,3003).entry().getStatus().equals("WAITING"),"Repeated release must not allocate another waiter");
        }
        System.out.println("WAITLIST_INTEGRATION_PASS scenario="+scenario+" orders=1 mysqlStock=0 redisStock=0 originalIdsPreserved=true");
    }
    private static WaitlistEntry signup(RedisWaitlistStore store,SeckillVoucherFullModel activity,long user,long id) {
        var e=new WaitlistEntry();e.setVoucherId("42");e.setUserId(Long.toString(user));e.setOrderId(Long.toString(id));
        e.setTraceId(Long.toString(id+1));e.setRegistrationId(e.getTraceId());
        return store.join(42,e,RedisReservations.window(activity),1000).view().entry();
    }
}
