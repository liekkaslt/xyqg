package org.javaup.activity;

import org.javaup.mapper.CoreActivityMapper;
import org.javaup.id.OrderIdTime;
import org.springframework.stereotype.Repository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Repository
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class ActivityRepository {
    private final CoreActivityMapper mapper;
    public ActivityRepository(CoreActivityMapper mapper) { this.mapper=mapper; }
    public ActivityDetail find(long id) { return mapper.findDetail(id); }
    public Map<String,Object> inventory(long id) { return mapper.inventory(id); }
    public List<Long> ids(long after,int limit) { return mapper.ids(after,limit); }
    public void addTask(long id,long version,String type) { mapper.addTask(id,version,type); }
    public record Task(long id,long version,String type,int attempts) { }
    public List<Task> tasks(int limit) { return mapper.tasks(limit); }
    public void complete(Task task) { mapper.complete(task); }
    public void retry(Task task) {
        long delay=Math.min(60000L,1000L << Math.min(6,task.attempts()));
        mapper.retry(task,LocalDateTime.ofInstant(Instant.ofEpochMilli(System.currentTimeMillis()+delay),OrderIdTime.ZONE));
    }
    public void insert(long id,ActivityWriteService.Publish p) {
        mapper.insertVoucher(id,p);mapper.insertSeckill(id,p);
    }
    public long edit(long id,ActivityWriteService.Edit p) {
        Long current=mapper.lockVersion(id);
        if(current==null || current!=p.expectedVersion()) throw new ActivityQueryException("活动已被修改，请刷新后重试");
        mapper.editVoucher(id,p);mapper.incrementVersion(id);
        return current+1;
    }
}
