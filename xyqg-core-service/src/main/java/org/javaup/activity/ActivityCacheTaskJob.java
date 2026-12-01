package org.javaup.activity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityCacheTaskJob {
    private static final Logger log=LoggerFactory.getLogger(ActivityCacheTaskJob.class);
    private final ActivityRepository repository;
    private final ActivityRedisCache redis;
    private final ActivityQueryService local;
    private boolean warmed;
    private long cursor;
    public ActivityCacheTaskJob(ActivityRepository repository,ActivityRedisCache redis,ActivityQueryService local){
        this.repository=repository;this.redis=redis;this.local=local;
    }
    @Scheduled(initialDelay=500,fixedDelay=1000)
    public void run() {
        try {
            warm();
            for(ActivityRepository.Task task:repository.tasks(30)) {
                try {
                    if("BLOOM".equals(task.type()))redis.bloomAdd(task.id());
                    redis.invalidate(task.id(),task.version());
                    local.invalidate(task.id(),task.version());
                    redis.broadcast(task.id(),task.version());
                    if("BLOOM".equals(task.type()))redis.finishPending(task.id());
                    repository.complete(task);
                }catch(RuntimeException e){repository.retry(task);log.warn("ACTIVITY_CACHE_TASK_RETRY id={} version={} type={}",task.id(),task.version(),task.type(),e);}
            }
            var abandoned=redis.abandonedPending();
            if(abandoned!=null)for(String raw:abandoned) {
                long id=Long.parseLong(raw);
                ActivityDetail detail=repository.find(id);
                if(detail!=null) {
                    redis.bloomAdd(id);redis.invalidate(id,detail.version());
                    local.invalidate(id,detail.version());redis.broadcast(id,detail.version());
                }
                // Never remove until MySQL has answered; failed reads leave the admission marker intact.
                redis.finishPending(id);
            }
        }catch(RuntimeException e){log.debug("Activity cache maintenance waiting for dependencies: {}",e.getMessage());}
    }
    private void warm() {
        if(warmed && redis.bloomReady()){redis.ready();return;}
        if(warmed){warmed=false;cursor=0;}
        if(cursor==0)redis.prepareBloom();
        var ids=repository.ids(cursor,200);
        for(long id:ids){redis.bloomAdd(id);cursor=id;}
        if(ids.size()<200){redis.ready();warmed=true;}
    }
}
