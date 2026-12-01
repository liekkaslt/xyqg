package org.javaup.activity;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.redisson.api.RLock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ActivityQueryTest {
    ActivityRepository db;ActivityRedisCache redis;HotKeyDetector hot;ActivityCacheProperties props;
    ActivityQueryService service;ActivityReadGuard reads;RLock lock;
    Map<Long,ActivityDetail> shared;
    static ActivityDetail detail(long id,long version){return new ActivityDetail(id,1,"Test","sub","rule",500,1000,1,
            LocalDateTime.now().minusHours(1),LocalDateTime.now().plusHours(1),null,null,version);}
    @BeforeEach void setup()throws Exception {
        db=mock(ActivityRepository.class);redis=mock(ActivityRedisCache.class);hot=mock(HotKeyDetector.class);lock=mock(RLock.class);
        props=new ActivityCacheProperties();props.setWaitMillis(2000);props.setOriginQps(1000);
        shared=new ConcurrentHashMap<>();
        when(redis.get(anyLong())).thenAnswer(i->shared.get(i.getArgument(0)));
        when(redis.put(any())).thenAnswer(i->{ActivityDetail d=i.getArgument(0);shared.put(d.id(),d);return true;});
        when(redis.lock(anyLong())).thenReturn(lock);when(lock.tryLock(0,TimeUnit.MILLISECONDS)).thenReturn(true);
        when(db.find(anyLong())).thenAnswer(i->detail(i.getArgument(0),1));
    }
    void start(){var metrics=new SimpleMeterRegistry();reads=new ActivityReadGuard(props,metrics);
        service=new ActivityQueryService(db,redis,hot,props,metrics,reads);}
    @AfterEach void close(){if(reads!=null)reads.close();}
    @Test void warmLocalHitDoesNotTouchRedisOrDistributedLocks() {
        when(hot.isHot(42)).thenReturn(true);start();assertEquals(42,service.get(42).id());
        clearInvocations(redis,db,lock);
        for(int i=0;i<20;i++)assertEquals(42,service.get(42).id());
        verifyNoInteractions(redis,db,lock);
    }
    @Test void concurrentMissesShareOneDatabaseLoad()throws Exception {
        when(db.find(42)).thenAnswer(i->{Thread.sleep(100);return detail(42,1);});start();
        ExecutorService pool=Executors.newFixedThreadPool(32);CyclicBarrier barrier=new CyclicBarrier(32);
        try {
            List<Future<ActivityDetail>> results=new ArrayList<>();
            for(int i=0;i<32;i++)results.add(pool.submit(()->{barrier.await();return service.get(42);}));
            for(var result:results)assertEquals(42,result.get(3,TimeUnit.SECONDS).id());
            verify(db,times(1)).find(42);
        }finally{pool.shutdownNow();}
    }
    @Test void timeoutDoesNotCancelTheSharedLoader()throws Exception {
        props.setWaitMillis(25);CountDownLatch release=new CountDownLatch(1);CountDownLatch filled=new CountDownLatch(1);
        when(db.find(42)).thenAnswer(i->{release.await();return detail(42,1);});
        doAnswer(i->{ActivityDetail d=i.getArgument(0);shared.put(d.id(),d);filled.countDown();return true;}).when(redis).put(any());
        start();assertThrows(ActivityQueryException.class,()->service.get(42));
        release.countDown();assertTrue(filled.await(2,TimeUnit.SECONDS));
        // Only the first caller has the short deadline; completion may resume on a later OS time slice.
        props.setWaitMillis(2000);assertEquals(42,service.get(42).id());
        verify(db,times(1)).find(42);
    }
    @Test void pendingPublicationBypassesStaleNegativeAndBloom() {
        when(redis.pending(42)).thenReturn(true);when(redis.bloomReady()).thenReturn(true);
        when(redis.negativeHit(42)).thenReturn(true);start();assertEquals(42,service.get(42).id());
        verify(redis,never()).mightExist(42);verify(redis,never()).negativeHit(42);
    }
    @Test void bloomNegativeNeverQueriesTheDatabase() {
        when(redis.bloomReady()).thenReturn(true);when(redis.mightExist(42)).thenReturn(false);start();
        assertThrows(ActivityQueryException.class,()->service.get(42));verifyNoInteractions(db);
    }
    @Test void unreadyBloomAllowsBoundedDatabaseLookup() {
        when(redis.bloomReady()).thenReturn(false);start();assertEquals(42,service.get(42).id());verify(db).find(42);
    }
    @Test void missingPendingActivityDoesNotWriteANegativeEntry() {
        when(redis.pending(42)).thenReturn(true);when(db.find(42)).thenReturn(null);start();
        assertThrows(ActivityQueryException.class,()->service.get(42));verify(redis,never()).negative(anyLong(),anyLong());
    }
    @Test void versionFenceRejectsALateOldFill() {
        doReturn(false).when(redis).put(any());when(hot.isHot(42)).thenReturn(true);start();
        assertThrows(ActivityQueryException.class,()->service.get(42));
        shared.put(42L,detail(42,2));assertEquals(2,service.get(42).version());
    }
    @Test void olderNotificationsDoNotEvictNewerLocalData() {
        when(hot.isHot(42)).thenReturn(true);start();service.get(42);
        shared.put(42L,detail(42,3));service.invalidate(42,3);assertEquals(3,service.get(42).version());
        service.invalidate(42,2);clearInvocations(redis);assertEquals(3,service.get(42).version());verifyNoInteractions(redis);
    }
    @Test void redisOutageOpensCircuitAndLimitsDatabaseFallback() {
        props.setOriginQps(0.001);when(redis.get(anyLong())).thenThrow(new IllegalStateException("Redis unavailable"));
        start();assertEquals(42,service.get(42).id());assertThrows(ActivityQueryException.class,()->service.get(43));
        verify(redis,times(1)).get(anyLong());verify(db,times(1)).find(anyLong());
    }
    @Test void fixedLocalTtlIsNotExtendedByAccess()throws Exception {
        props.setLocalTtlMillis(60);when(hot.isHot(42)).thenReturn(true);start();service.get(42);
        for(int i=0;i<10;i++){Thread.sleep(10);service.get(42);}
        verify(redis,atLeast(2)).get(42);
    }
}
