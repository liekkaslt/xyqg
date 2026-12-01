package org.javaup.activity;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.Supplier;

@Service
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityQueryService {
    private final ActivityRepository repository;
    private final ActivityRedisCache redis;
    private final HotKeyDetector hotkeys;
    private final ActivityCacheProperties props;
    private final MeterRegistry metrics;
    private final Cache<Long,ActivityDetail> local;
    private final Cache<Long,Long> fences;
    private final ConcurrentHashMap<Long,CompletableFuture<ActivityDetail>> loading=new ConcurrentHashMap<>();
    private final Object[] stripes=new Object[64];
    private final ActivityReadGuard reads;
    public ActivityQueryService(ActivityRepository repository,ActivityRedisCache redis,HotKeyDetector hotkeys,
                                ActivityCacheProperties props,MeterRegistry metrics,ActivityReadGuard reads) {
        this.repository=repository;this.redis=redis;this.hotkeys=hotkeys;this.props=props;this.metrics=metrics;this.reads=reads;
        if(props.getWaitMillis()<1 || props.getLocalTtlMillis()<1 || props.getOriginQps()<=0)
            throw new IllegalArgumentException("活动缓存等待、TTL 和回源速率必须为正数");
        local=Caffeine.newBuilder().maximumSize(props.getLocalCapacity())
                .expireAfterWrite(Duration.ofMillis(props.getLocalTtlMillis())).build();
        fences=Caffeine.newBuilder().maximumSize(props.getLocalCapacity()*2L)
                .expireAfterWrite(Duration.ofMillis(Math.max(30000,props.getLocalTtlMillis()*3))).build();
        java.util.Arrays.setAll(stripes,i->new Object());

    }
    public ActivityDetail get(long id) {
        if(id<=0)throw ActivityQueryException.missing();
        hotkeys.recordAndIsHot(id);
        synchronized(stripe(id)) {
            ActivityDetail value=local.getIfPresent(id);
            if(value!=null){count("local");return value;}
        }
        return reads.coalesce(loading,id,"cache",()->load(id));
    }

    private Object stripe(long id){return stripes[Math.floorMod(Long.hashCode(id),stripes.length)];}
    public void invalidate(long id,long version) {
        synchronized(stripe(id)) {
            Long floor=fences.getIfPresent(id);
            if(floor!=null && version<floor)return;
            fences.put(id,version);
            ActivityDetail value=local.getIfPresent(id);
            if(value!=null && value.version()<version)local.invalidate(id);
        }
    }
    private void localPut(ActivityDetail detail) {
        if(!hotkeys.isHot(detail.id()))return;
        synchronized(stripe(detail.id())) {
            Long floor=fences.getIfPresent(detail.id());
            if(floor!=null && detail.version()<floor)return;
            fences.put(detail.id(),detail.version());local.put(detail.id(),detail);
        }
    }
    private static class RedisUnavailable extends RuntimeException { RedisUnavailable(RuntimeException e){super(e);} }
    private <T>T cache(Supplier<T> operation) {
        try{return operation.get();}
        catch(RuntimeException e){throw new RedisUnavailable(e);}
    }
    private ActivityDetail load(long id) {
        if(reads.redisCircuitOpen())return origin(id,false,0,false);
        try{return loadRedis(id);}
        catch(RedisUnavailable e){
            reads.redisUnavailable();count("redis_unavailable");
            return origin(id,false,0,false);
        }
    }
    private boolean gate(long id) {
        boolean pending=cache(()->redis.pending(id));
        if(pending)return true;
        if(cache(redis::bloomReady) && !cache(()->redis.mightExist(id)))throw ActivityQueryException.missing();
        if(cache(()->redis.negativeHit(id)))throw ActivityQueryException.missing();
        return false;
    }
    private ActivityDetail loadRedis(long id) {
        ActivityDetail value=cache(()->redis.get(id));
        if(value!=null){count("redis");localPut(value);return value;}
        gate(id);
        RLock lock=cache(()->redis.lock(id));
        boolean acquired;
        try{acquired=cache(()->{
            try{return lock.tryLock(0,TimeUnit.MILLISECONDS);}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw ActivityQueryException.busy();}
        });}catch(RedisUnavailable e){if(Thread.currentThread().isInterrupted())throw ActivityQueryException.busy();throw e;}
        if(!acquired) {
            long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(props.getWaitMillis());
            do {
                try{Thread.sleep(ThreadLocalRandom.current().nextInt(5,13));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw ActivityQueryException.busy();}
                value=cache(()->redis.get(id));
                if(value!=null){localPut(value);return value;}
            }while(System.nanoTime()<until);
            count("lock_busy");throw ActivityQueryException.busy();
        }
        try {
            value=cache(()->redis.get(id));
            if(value!=null){localPut(value);return value;}
            boolean pending=gate(id);
            long version=cache(()->redis.version(id));
            return origin(id,true,version,pending);
        }finally{
            try{lock.unlock();}catch(RuntimeException ignored){count("unlock_error");}
        }
    }
    private ActivityDetail origin(long id,boolean connected,long version,boolean pending) {
        if(!reads.tryOrigin()){count("origin_limited");throw ActivityQueryException.busy();}
        long start=System.nanoTime();
        ActivityDetail value;
        try{value=repository.find(id);}
        finally{metrics.timer("activity.cache.origin.duration").record(System.nanoTime()-start,TimeUnit.NANOSECONDS);}
        count("database");
        if(value==null){
            if(connected && !pending)cache(()->{redis.negative(id,version);return true;});
            throw ActivityQueryException.missing();
        }
        if(connected && !cache(()->redis.put(value))){count("stale_fill_rejected");throw ActivityQueryException.busy();}
        localPut(value);return value;
    }
    private void count(String result){metrics.counter("activity.cache.requests","result",result).increment();}
}
