package org.javaup.reminder;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NoticeHubBackpressureTest {
    NoticeHub hub;
    @BeforeEach @SuppressWarnings("unchecked") void init() {
        var redis=mock(StringRedisTemplate.class);var hashes=(HashOperations<String,Object,Object>)mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);when(hashes.get("login:token:session","id")).thenReturn("1001");
        var props=new ReminderProperties();props.setConnectionsPerUser(1);props.setMaxConnections(2);
        hub=new NoticeHub(redis,props,new SimpleMeterRegistry());
    }
    @AfterEach void stop(){hub.stop();}
    @Test void stalledSendCannotBlockSharedSchedulerOrReleaseItsAdmissionSlotEarly() throws Exception {
        var scheduler=Executors.newSingleThreadExecutor();
        try(var stream=new StalledStream()) {
            stream.stallAndExpire();
            scheduler.submit(hub::slowConnections).get(1,TimeUnit.SECONDS);
            assertEquals(42,scheduler.submit(()->42).get(1,TimeUnit.SECONDS));
            assertEquals(1,hub.connections(),"A cancelled writer still inside I/O must retain its quota");
            var denied=assertThrows(ResponseStatusException.class,()->hub.open(1001,"session"));
            assertEquals(429,denied.getStatusCode().value());
            for(int i=0;i<20;i++)scheduler.submit(hub::slowConnections).get(1,TimeUnit.SECONDS);
            assertEquals(1,hub.connections());
            stream.release();awaitConnections(0);
            hub.open(1001,"session");assertEquals(1,hub.connections());
        }finally{scheduler.shutdownNow();}
    }
    @Test void shutdownReturnsWhileAStalledTransportIgnoresInterrupts() throws Exception {
        var lifecycle=Executors.newSingleThreadExecutor();
        try(var stream=new StalledStream()) {
            stream.stallAndExpire();lifecycle.submit(hub::stop).get(1,TimeUnit.SECONDS);
            assertEquals(1,hub.connections());
            var denied=assertThrows(ResponseStatusException.class,()->hub.open(1001,"session"));
            assertEquals(503,denied.getStatusCode().value());
            stream.release();awaitConnections(0);
        }finally{lifecycle.shutdownNow();}
    }
    private void awaitConnections(int count) throws InterruptedException {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(hub.connections()!=count && System.nanoTime()<deadline)Thread.sleep(5);
        assertEquals(count,hub.connections());
    }
    /** The actual Spring emitter monitor is held by send(), as with a transport whose write has stalled. */
    private final class StalledStream implements AutoCloseable {
        final AtomicBoolean block=new AtomicBoolean();
        final CountDownLatch entered=new CountDownLatch(1),released=new CountDownLatch(1);
        final Object connection;
        StalledStream() throws Exception {
            var emitter=hub.open(1001,"session");
            Class<?> type=Class.forName("org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter$Handler");
            Object handler=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
                if(method.getName().equals("send") && block.get()) {
                    entered.countDown();boolean interrupted=false;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
                    try {
                        while(released.getCount()>0 && System.nanoTime()<deadline)
                            try{released.await(50,TimeUnit.MILLISECONDS);}catch(InterruptedException ignored){interrupted=true;}
                        if(released.getCount()>0)throw new AssertionError("Stalled test transport was not released");
                    }finally{if(interrupted)Thread.currentThread().interrupt();}
                }
                return null;
            });
            Method initialize=ResponseBodyEmitter.class.getDeclaredMethod("initialize",type);initialize.setAccessible(true);initialize.invoke(emitter,handler);
            Field all=NoticeHub.class.getDeclaredField("all");all.setAccessible(true);
            connection=((Map<?,?>)all.get(hub)).values().iterator().next();
            Field queued=connection.getClass().getDeclaredField("queued");queued.setAccessible(true);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            while(((AtomicBoolean)queued.get(connection)).get() && System.nanoTime()<deadline)Thread.sleep(5);
            assertFalse(((AtomicBoolean)queued.get(connection)).get());
        }
        void stallAndExpire() throws Exception {
            block.set(true);hub.changed(List.of(1001L),"owned-stalled-write");assertTrue(entered.await(2,TimeUnit.SECONDS));
            Field at=connection.getClass().getDeclaredField("writingAt");at.setAccessible(true);
            at.setLong(connection,System.nanoTime()-TimeUnit.SECONDS.toNanos(11));
        }
        void release(){released.countDown();}
        @Override public void close(){release();}
    }
}
