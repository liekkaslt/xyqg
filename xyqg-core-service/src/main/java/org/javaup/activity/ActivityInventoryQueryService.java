package org.javaup.activity;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.seckill.CoreSeckillProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import java.util.Map;
import java.util.concurrent.*;

@Service
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityInventoryQueryService {
    private final StringRedisTemplate redis;
    private final ActivityRedisCache cache;
    private final ActivityRepository repository;
    private final ActivityReadGuard reads;
    private final CoreSeckillProperties core;
    private final MeterRegistry metrics;
    private final ConcurrentMap<Long,CompletableFuture<ActivityInventory>> loading=new ConcurrentHashMap<>();

    public ActivityInventoryQueryService(StringRedisTemplate redis,ActivityRedisCache cache,ActivityRepository repository,
            ActivityReadGuard reads,CoreSeckillProperties core,MeterRegistry metrics) {
        this.redis=redis;this.cache=cache;this.repository=repository;this.reads=reads;this.core=core;this.metrics=metrics;
    }
    public ActivityInventory get(long id) {
        if(id<=0)throw ActivityQueryException.missing();
        if(reads.redisCircuitOpen()){count("redis_circuit");return ActivityInventory.unavailable(id);}
        return reads.coalesce(loading,id,"inventory",()->load(id));
    }
    private String stockKey(long id){return core.getRedisPrefix()+":seckill:{"+id+"}:stock";}
    private ActivityInventory observed(long id,String raw) {
        try {
            int stock=Integer.parseInt(raw);
            if(stock>=0){count("redis");return new ActivityInventory(id,stock,true);}
        }catch(NumberFormatException ignored){}
        count("invalid_stock");return ActivityInventory.unavailable(id);
    }
    private ActivityInventory unavailable(long id){reads.redisUnavailable();count("redis_unavailable");return ActivityInventory.unavailable(id);}
    private ActivityInventory load(long id) {
        if(reads.redisCircuitOpen())return ActivityInventory.unavailable(id);
        String raw;
        try{raw=redis.opsForValue().get(stockKey(id));}
        catch(RuntimeException e){return unavailable(id);}
        if(raw!=null)return observed(id,raw);
        boolean pending;
        long expectedVersion;
        try {
            pending=cache.pending(id);
            if(!pending) {
                if(cache.bloomReady() && !cache.mightExist(id))throw ActivityQueryException.missing();
                if(cache.negativeHit(id))throw ActivityQueryException.missing();
            }
            expectedVersion=cache.version(id);
        }catch(ActivityQueryException e){throw e;}
        catch(RuntimeException e){return unavailable(id);}
        if(!reads.tryOrigin()){count("origin_limited");throw ActivityQueryException.busy();}
        Map<String,Object> row=repository.inventory(id);
        count("database");
        if(row==null) {
            if(!pending)try{cache.negative(id,expectedVersion);}catch(RuntimeException ignored){reads.redisUnavailable();}
            throw ActivityQueryException.missing();
        }
        // Initialization or a reservation may have completed during the database read.
        try{raw=redis.opsForValue().get(stockKey(id));}
        catch(RuntimeException e){return unavailable(id);}
        if(raw!=null)return observed(id,raw);
        if(((Number)row.get("core_redis_initialized")).intValue()!=0) {
            count("initialized_missing");return ActivityInventory.unavailable(id);
        }
        int stock=((Number)row.get("stock")).intValue();
        return stock<0?ActivityInventory.unavailable(id):new ActivityInventory(id,stock,true);
    }
    private void count(String result){metrics.counter("activity.inventory.requests","result",result).increment();}
}
