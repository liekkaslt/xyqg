package org.javaup.observability;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.*;
import org.javaup.seckill.*;
import org.javaup.waitlist.WaitlistQualification;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsumeTransactionMetricsTest {
    @Configuration(proxyBeanMethods=false)
    @EnableAspectJAutoProxy(proxyTargetClass=true)
    @EnableTransactionManagement
    static class Config {
        @Bean MockClock clock(){return new MockClock();}
        @Bean SimpleMeterRegistry metrics(MockClock clock){return new SimpleMeterRegistry(SimpleConfig.DEFAULT,clock);}
        @Bean TestTransactions transactionManager(MockClock clock){return new TestTransactions(clock);}
        @Bean ConsumeTransactionMetrics aspect(){return new ConsumeTransactionMetrics();}
        @Bean CoreOrderRepository orders(){return mock(CoreOrderRepository.class);}
        @Bean RedisReservations redis(){return mock(RedisReservations.class);}
        @Bean CoreOrderTransactionService transactions(CoreOrderRepository orders,RedisReservations redis){return new CoreOrderTransactionService(orders,redis,mock(WaitlistQualification.class));}
    }
    static class TestTransactions extends AbstractPlatformTransactionManager {
        final MockClock clock;int commits,rollbacks;boolean failCommit;
        TestTransactions(MockClock clock){this.clock=clock;}
        @Override protected Object doGetTransaction(){return new Object();}
        @Override protected void doBegin(Object transaction,TransactionDefinition definition){clock.add(Duration.ofMillis(20));}
        @Override protected void doCommit(DefaultTransactionStatus status){clock.add(Duration.ofMillis(30));if(failCommit)throw new TransactionSystemException("commit outcome unknown");commits++;}
        @Override protected void doRollback(DefaultTransactionStatus status){clock.add(Duration.ofMillis(40));rollbacks++;}
    }
    Reservation reservation(){var r=new Reservation();r.setOrderId("1");return r;}
    void prepare(AnnotationConfigApplicationContext context,boolean valid) {
        var clock=context.getBean(MockClock.class);var orders=context.getBean(CoreOrderRepository.class);var redis=context.getBean(RedisReservations.class);
        var p=new OrderProcess();p.setOrderId(1);p.setStatus("PENDING");p.setValidUntilMs(Long.MAX_VALUE);
        when(orders.lock(any())).thenAnswer(call->{assertTrue(TransactionSynchronizationManager.isActualTransactionActive());clock.add(Duration.ofMillis(10));return p;});
        when(redis.valid(any())).thenAnswer(call->{clock.add(Duration.ofMillis(5));return valid;});
        when(orders.deduct(anyLong())).thenAnswer(call->{clock.add(Duration.ofMillis(5));return true;});
        doAnswer(call->{clock.add(Duration.ofMillis(10));p.setStatus("CREATED");return null;}).when(orders).createOrder(any());
    }
    @Test void transactionObservationWrapsTheRealSpringAdvisorAndIncludesBeginAndCommit() {
        try(var context=new AnnotationConfigApplicationContext(Config.class)) {
            prepare(context,true);var registry=context.getBean(SimpleMeterRegistry.class);
            try(var scope=ConsumeObservation.open(registry,"normal")){assertEquals("CREATED",context.getBean(CoreOrderTransactionService.class).consume(reservation()).getStatus());}
            assertEquals(80,registry.get("seckill.core.consume.stage.duration").tags("stage","transaction","result","returned").timer().totalTime(TimeUnit.MILLISECONDS));
            assertEquals(1,context.getBean(TestTransactions.class).commits);assertEquals(0,context.getBean(TestTransactions.class).rollbacks);
        }
    }
    @Test void failedReservationIncludesRollbackTimeAndDoesNotLeakTheCallbackScope() {
        try(var context=new AnnotationConfigApplicationContext(Config.class)) {
            prepare(context,false);var registry=context.getBean(SimpleMeterRegistry.class);
            try(var scope=ConsumeObservation.open(registry,"replay")){assertThrows(IllegalStateException.class,()->context.getBean(CoreOrderTransactionService.class).consume(reservation()));}
            assertEquals(75,registry.get("seckill.core.consume.stage.duration").tags("stage","transaction","result","threw").timer().totalTime(TimeUnit.MILLISECONDS));
            assertEquals(1,context.getBean(TestTransactions.class).rollbacks);verify(context.getBean(CoreOrderRepository.class),never()).deduct(anyLong());
            int meters=registry.getMeters().size();try(var ignored=ConsumeObservation.phase(ConsumeObservation.Phase.TRANSACTION)){}assertEquals(meters,registry.getMeters().size());
        }
    }
    @Test void commitFailureIsObservedAsAnExceptionRatherThanAPretendCommittedTransaction() {
        try(var context=new AnnotationConfigApplicationContext(Config.class)) {
            prepare(context,true);context.getBean(TestTransactions.class).failCommit=true;var registry=context.getBean(SimpleMeterRegistry.class);
            try(var scope=ConsumeObservation.open(registry,"normal")){assertThrows(TransactionSystemException.class,()->context.getBean(CoreOrderTransactionService.class).consume(reservation()));}
            assertEquals(80,registry.get("seckill.core.consume.stage.duration").tags("stage","transaction","result","threw").timer().totalTime(TimeUnit.MILLISECONDS));
            assertNull(registry.find("seckill.core.consume.stage.duration").tags("stage","transaction","result","returned").timer());
        }
    }
}
