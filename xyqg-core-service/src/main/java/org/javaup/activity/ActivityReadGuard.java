package org.javaup.activity;

import com.google.common.util.concurrent.RateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Shared per-instance resources for public metadata and inventory reads. */
@Component
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityReadGuard implements AutoCloseable {
    private final ActivityCacheProperties props;
    private final MeterRegistry metrics;
    private final ThreadPoolExecutor executor;
    private final RateLimiter origin;
    private volatile long circuitUntil;

    public ActivityReadGuard(ActivityCacheProperties props, MeterRegistry metrics) {
        this.props=props; this.metrics=metrics;
        if(props.getWaitMillis()<1 || props.getOriginQps()<=0 || props.getLoaderThreads()<1
                || props.getLoaderQueueCapacity()<1 || props.getRedisCircuitMillis()<0)
            throw new IllegalArgumentException("活动查询等待、回源速率及线程池配置不正确");
        executor=new ThreadPoolExecutor(props.getLoaderThreads(),props.getLoaderThreads(),0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(props.getLoaderQueueCapacity()),
                r->{Thread t=new Thread(r,"activity-loader");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
        origin=RateLimiter.create(props.getOriginQps());
    }
    public boolean tryOrigin(){return origin.tryAcquire();}
    public boolean redisCircuitOpen(){return System.currentTimeMillis()<circuitUntil;}
    public void redisUnavailable(){circuitUntil=System.currentTimeMillis()+props.getRedisCircuitMillis();}

    public <T> T coalesce(ConcurrentMap<Long,CompletableFuture<T>> loading,long id,String scope,Supplier<T> loader) {
        CompletableFuture<T> mine=new CompletableFuture<>();
        CompletableFuture<T> existing=loading.putIfAbsent(id,mine);
        CompletableFuture<T> future=existing==null?mine:existing;
        if(existing==null) {
            try {
                executor.execute(()->{
                    T value=null;Throwable failure=null;
                    try{value=loader.get();}
                    catch(Throwable e){failure=e;}
                    finally{loading.remove(id,mine);}
                    // Publish only after removal: a completed old result must not shadow a new cache version.
                    if(failure==null)mine.complete(value);else mine.completeExceptionally(failure);
                });
            }catch(RejectedExecutionException e){
                loading.remove(id,mine); count(scope,"queue_full");
                mine.completeExceptionally(ActivityQueryException.busy());
            }
        } else count(scope,"coalesced");
        try{return future.get(props.getWaitMillis(),TimeUnit.MILLISECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw ActivityQueryException.busy();}
        catch(TimeoutException e){count(scope,"wait_timeout");throw ActivityQueryException.busy();}
        catch(ExecutionException e){
            if(e.getCause() instanceof RuntimeException r)throw r;
            throw ActivityQueryException.busy();
        }
    }
    private void count(String scope,String result){metrics.counter("activity."+scope+".requests","result",result).increment();}
    @Override @PreDestroy public void close(){executor.shutdownNow();}
}
