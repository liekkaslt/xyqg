package org.javaup.activity;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.seckill.CoreSeckillProperties;
import org.junit.jupiter.api.*;
import org.redisson.api.RLock;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ActivityInventoryTest {
    StringRedisTemplate redis;ValueOperations<String,String> values;ActivityRedisCache cache;ActivityRepository db;
    ActivityCacheProperties props;ActivityReadGuard reads;ActivityInventoryQueryService inventory;SimpleMeterRegistry metrics;
    @SuppressWarnings("unchecked") @BeforeEach void setup(){
        redis=mock(StringRedisTemplate.class);values=mock(ValueOperations.class);when(redis.opsForValue()).thenReturn(values);
        cache=mock(ActivityRedisCache.class);db=mock(ActivityRepository.class);props=new ActivityCacheProperties();
        props.setOriginQps(1000);props.setWaitMillis(2000);metrics=new SimpleMeterRegistry();
        when(db.inventory(anyLong())).thenReturn(Map.of("stock",17,"core_redis_initialized",0));
    }
    void start(){reads=new ActivityReadGuard(props,metrics);inventory=new ActivityInventoryQueryService(redis,cache,db,reads,new CoreSeckillProperties(),metrics);}
    @AfterEach void close(){if(reads!=null)reads.close();}
    static void await(BooleanSupplier condition)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(5);
        assertTrue(condition.getAsBoolean());
    }
    @Test void healthyStockIsReadWithoutMetadataFilteringOrDatabaseFallback(){
        when(values.get(anyString())).thenReturn("98");start();
        var result=inventory.get(42);assertTrue(result.available());assertEquals(98,result.stock());
        verifyNoInteractions(cache,db);
    }
    @Test void redisOutageNeverFallsThroughToMysqlEvenForOneHundredReads(){
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("offline"));start();
        for(int i=0;i<100;i++)assertFalse(inventory.get(42).available());
        verify(values,times(1)).get(anyString());verifyNoInteractions(cache,db);
    }
    @Test void initializedMissingStockNeverUsesMysqlStockOrWritesRedis(){
        when(db.inventory(42)).thenReturn(Map.of("stock",17,"core_redis_initialized",1));start();
        var result=inventory.get(42);assertFalse(result.available());assertNull(result.stock());
        verify(values,never()).set(anyString(),anyString());verify(values,never()).setIfAbsent(anyString(),anyString());
    }
    @Test void concurrentMissesShareOneInventoryDatabaseRead()throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(db.inventory(42)).thenAnswer(i->{entered.countDown();assertTrue(release.await(4,TimeUnit.SECONDS));return Map.of("stock",17,"core_redis_initialized",0);});
        start();ExecutorService pool=Executors.newFixedThreadPool(32);CyclicBarrier barrier=new CyclicBarrier(32);
        List<Future<ActivityInventory>> jobs=new ArrayList<>();
        try{
            for(int i=0;i<32;i++)jobs.add(pool.submit(()->{barrier.await();return inventory.get(42);}));
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            await(()->{var count=metrics.find("activity.inventory.requests").tag("result","coalesced").counter();return count!=null && count.count()>=31;});
            release.countDown();for(var job:jobs)assertEquals(17,job.get(3,TimeUnit.SECONDS).stock());
            verify(db,times(1)).inventory(42);
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void bloomNegativeAndInvalidIdsDoNotReadInventoryFromMysql(){
        when(cache.bloomReady()).thenReturn(true);when(cache.mightExist(42)).thenReturn(false);start();
        assertThrows(ActivityQueryException.class,()->inventory.get(42));
        assertThrows(ActivityQueryException.class,()->inventory.get(-1));verifyNoInteractions(db);
    }
    @Test void pendingPublicationBypassesNegativeAndBloom(){
        when(cache.pending(42)).thenReturn(true);when(cache.bloomReady()).thenReturn(true);when(cache.negativeHit(42)).thenReturn(true);start();
        assertEquals(17,inventory.get(42).stock());verify(cache,never()).mightExist(42);verify(cache,never()).negativeHit(42);
    }
    @Test void negativeEntriesFenceTheVersionObservedBeforeTheDatabaseRead(){
        when(cache.version(42)).thenReturn(7L);when(db.inventory(42)).thenReturn(null);start();
        assertThrows(ActivityQueryException.class,()->inventory.get(42));verify(cache).negative(42,7);
    }
    @Test void missingPendingPublicationIsNotNegativeCached(){
        when(cache.pending(42)).thenReturn(true);when(db.inventory(42)).thenReturn(null);start();
        assertThrows(ActivityQueryException.class,()->inventory.get(42));verify(cache,never()).negative(anyLong(),anyLong());
    }
    @Test void metadataAndInventoryShareTheSameOriginBudget()throws Exception {
        props.setOriginQps(0.001);when(cache.put(any())).thenReturn(true);RLock lock=mock(RLock.class);when(cache.lock(anyLong())).thenReturn(lock);when(lock.tryLock(0,TimeUnit.MILLISECONDS)).thenReturn(true);
        when(db.find(42)).thenReturn(new ActivityDetail(42,1,"title","sub","rules",500,1000,1,LocalDateTime.now(),LocalDateTime.now().plusDays(1),null,null,1));
        start();var detail=new ActivityQueryService(db,cache,mock(HotKeyDetector.class),props,metrics,reads);
        assertEquals(42,detail.get(42).id());assertThrows(ActivityQueryException.class,()->inventory.get(43));
        verify(db).find(42);verify(db,never()).inventory(anyLong());
    }
    @Test void repeatedHealthyMissesAreBoundedByTheSharedOriginBudget(){
        props.setOriginQps(0.001);start();assertEquals(17,inventory.get(42).stock());
        for(int i=0;i<100;i++)assertThrows(ActivityQueryException.class,()->inventory.get(43));
        verify(db,times(1)).inventory(anyLong());
    }
    @Test void aRedisInitializationRaceReturnsTheNewRedisValue(){
        when(values.get(anyString())).thenReturn(null,"16");start();
        assertEquals(16,inventory.get(42).stock());verify(db).inventory(42);
    }
    @Test void invalidRedisStockNeverFallsBackToMysql(){
        when(values.get(anyString())).thenReturn("broken");start();
        assertFalse(inventory.get(42).available());verifyNoInteractions(cache,db);
    }
    @Test void inventoryRedisFailureAlsoShortCircuitsMetadataRedisReads(){
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("offline"));
        when(db.find(42)).thenReturn(new ActivityDetail(42,1,"title","sub","rules",500,1000,1,LocalDateTime.now(),LocalDateTime.now().plusDays(1),null,null,1));start();
        assertFalse(inventory.get(42).available());
        var detail=new ActivityQueryService(db,cache,mock(HotKeyDetector.class),props,metrics,reads);
        assertEquals(42,detail.get(42).id());verifyNoInteractions(cache);verify(db,never()).inventory(anyLong());
    }
}
