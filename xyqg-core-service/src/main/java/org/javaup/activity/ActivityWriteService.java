package org.javaup.activity;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.*;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.LocalDateTime;

@Service
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityWriteService {
    private final ActivityRepository repository;
    private final ActivityRedisCache redis;
    private final SnowflakeIdGenerator ids;
    private final org.javaup.mapper.ReminderMapper reminders;
    public ActivityWriteService(ActivityRepository repository,ActivityRedisCache redis,SnowflakeIdGenerator ids,org.javaup.mapper.ReminderMapper reminders){
        this.repository=repository;this.redis=redis;this.ids=ids;this.reminders=reminders;
    }
    public record Publish(@NotNull @Positive Long shopId,@NotBlank @Size(max=255) String title,
                          @NotBlank @Size(max=255) String subTitle,@Size(max=1024) String rules,
                          @Positive long payValue,@Positive long actualValue,@Min(0) int stock,
                          @NotNull @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") LocalDateTime beginTime,
                          @NotNull @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
                          String allowedLevels,@Min(0) Integer minLevel) {}
    /** Display metadata only. Stock and eligibility changes need their own transaction protocol. */
    public record Edit(@Positive long expectedVersion,@NotBlank @Size(max=255) String title,
                       @NotBlank @Size(max=255) String subTitle,@Size(max=1024) String rules,
                       @Positive long payValue,@Positive long actualValue) {}
    @Transactional(rollbackFor=Exception.class)
    public long publish(Publish p) {
        if(p.beginTime()==null || p.endTime()==null || !p.endTime().isAfter(p.beginTime()))
            throw new ActivityQueryException("活动结束时间必须晚于开始时间");
        if(p.allowedLevels()!=null && !p.allowedLevels().isBlank() && !p.allowedLevels().matches("[0-9]+(\\s*,\\s*[0-9]+)*"))
            throw new ActivityQueryException("会员等级格式不正确");
        long id=ids.nextId();
        // Admission marker precedes visibility. A failed Redis registration prevents publication.
        redis.markPending(id);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status) {
                if(status!=STATUS_COMMITTED)try{redis.finishPending(id);}catch(RuntimeException ignored){}
            }
        });
        repository.insert(id,p);repository.addTask(id,1,"BLOOM");reminders.ensureTask(id);return id;
    }
    @Transactional(rollbackFor=Exception.class)
    public long edit(long id,Edit p){long version=repository.edit(id,p);repository.addTask(id,version,"INVALIDATE");return version;}
}
