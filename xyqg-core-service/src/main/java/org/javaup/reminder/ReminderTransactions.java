package org.javaup.reminder;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.*;
import org.javaup.activity.*;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.exception.XyqgFrameException;
import org.javaup.mapper.ReminderMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class ReminderTransactions {
    private final ReminderMapper mapper;
    private final ActivityRepository activities;
    private final ActivityRedisCache cache;
    private final ActivityQueryService local;
    private final SalePlanGate gate;
    private final boolean mysql;
    private final NoticeSignal signal;
    private final ReminderProperties props;
    public ReminderTransactions(ReminderMapper mapper,ActivityRepository activities,ActivityRedisCache cache,ActivityQueryService local,
            SalePlanGate gate,CorePhysicalDatabase database,NoticeSignal signal,ReminderProperties props) {
        this.mapper=mapper;this.activities=activities;this.cache=cache;this.local=local;this.gate=gate;this.mysql=database.isMysql();this.signal=signal;this.props=props;
    }
    public record Change(@Positive long expectedVersion,
            @NotNull @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") LocalDateTime beginTime,
            @NotNull @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) { }
    private SalePlan required(long id,boolean shared) {
        var p=mapper.lockPlan(id,shared,mysql);
        if(p==null)throw new XyqgFrameException("活动不存在");
        p.setServerTime(mapper.serverTime()); // Re-read AFTER lock acquisition; a blocked signup cannot cross the frozen cutoff.
        return p;
    }
    @Transactional(rollbackFor=Exception.class)
    public SalePlan subscription(long id,long user,boolean active) {
        var p=required(id,true);
        boolean existing=mapper.subscribed(id,user);
        if(existing==active)return p;
        if(active && !props.isEnabled())throw new XyqgFrameException("当前暂停新增开售提醒");
        if(!p.upcoming())throw new XyqgFrameException("本轮开售提醒已截止，无法修改订阅");
        mapper.subscribe(id,user,active);return p;
    }
    @Transactional(rollbackFor=Exception.class)
    public SalePlan reschedule(long id,Change change) {
        var p=required(id,false);
        if(!p.upcoming() || p.getSaleVersion()!=change.expectedVersion() || p.getSaleVersion()>=Integer.MAX_VALUE)
            throw new XyqgFrameException("开售计划已变化或活动已经开始，请刷新后重试");
        if(change.beginTime()==null || !change.beginTime().isAfter(p.getServerTime()) || change.endTime()==null || !change.endTime().isAfter(change.beginTime()))
            throw new XyqgFrameException("请设置有效的未来开售时间和结束时间");
        gate.beginChange(p,UUID.randomUUID().toString());
        // A rollback leaves a closed gate. syncPlan reads the committed row under a shared lock to reopen it safely.
        if(mapper.reschedule(id,p.getSaleVersion(),change.beginTime(),change.endTime())!=1)throw new IllegalStateException("开售版本冲突");
        mapper.ensureTask(id);mapper.obsolete(id,p.getSaleVersion()+1);activities.addTask(id,p.getDetailVersion()+1,"INVALIDATE");
        return mapper.plan(id);
    }
    @Transactional(rollbackFor=Exception.class)
    public void syncPlan(long id) {
        var p=required(id,true);String expected=gate.snapshot(id);
        if(!gate.matches(p,expected)) {
            cache.invalidate(id,p.getDetailVersion());local.invalidate(id,p.getDetailVersion());cache.broadcast(id,p.getDetailVersion());
            gate.activate(p,expected);
        }
        if(p.upcoming())mapper.ensureTask(id);
        mapper.obsolete(id,p.getSaleVersion());mapper.markPlanSynced(id,p.getSaleVersion());
    }
    @Transactional(rollbackFor=Exception.class)
    public void wake(long taskId,long voucher,long version) {
        var p=required(voucher,true);var t=mapper.lockTask(taskId);
        if(t==null || t.getVoucherId()!=voucher || t.getSaleVersion()!=version)throw new XyqgFrameException("提醒消息归属不匹配");
        if(p.getSaleVersion()!=version || p.getStatus()!=1){mapper.finishObsolete(taskId);return;}
        mapper.wake(taskId); // Early delivery stays WAITING; the persisted due time still governs execution.
    }
    // The initial task lookup must not pin a snapshot older than subscribers whose shared plan locks we wait for.
    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public void batch(long taskId,String token) {
        var initial=mapper.selectById(taskId);if(initial==null)return;
        // Freeze exclusively once so earlier subscription transactions finish before MAX(id) is captured.
        var p=required(initial.getVoucherId(),initial.isFrozen());var t=mapper.lockTask(taskId);
        if(t==null || !token.equals(t.getLeaseToken()) || !"RUNNING".equals(t.getStatus()) || !t.getLeaseUntil().isAfter(p.getServerTime()))
            throw new IllegalStateException("提醒任务归属已过期");
        if(p.getSaleVersion()!=t.getSaleVersion() || p.getStatus()!=1 || !p.getEndTime().isAfter(p.getServerTime())) {mapper.finishObsolete(taskId);return;}
        if(p.getBeginTime().isAfter(p.getServerTime()))throw new IllegalStateException("尚未到开售时间");
        if(!t.isFrozen()) {
            t.setMaxSubscriptionId(mapper.maximumSubscription(p.getVoucherId()));
            if(mapper.freeze(taskId,token,t.getMaxSubscriptionId())!=1)throw new IllegalStateException("提醒冻结归属已失效");
        }
        var rows=mapper.subscribers(p.getVoucherId(),t.getLastSubscriptionId(),t.getMaxSubscriptionId(),props.getBatchSize());
        var users=rows.stream().map(ReminderMapper.Subscriber::userId).toList();
        if(!users.isEmpty()) {
            // Ordered per-user locks make delivery sequences commit in order, even across different activity tasks.
            var ordered=users.stream().sorted().toList();mapper.ensureNoticeUsers(ordered);
            mapper.advanceNoticeSequences(p,ordered);mapper.insertNotices(p,ordered);
        }
        boolean done=rows.size()<props.getBatchSize() || rows.get(rows.size()-1).id()>=t.getMaxSubscriptionId();
        long after=done?t.getMaxSubscriptionId():rows.get(rows.size()-1).id();
        if(mapper.advance(taskId,token,after,done)!=1)throw new IllegalStateException("提醒批次归属已失效，回滚本批");
        if(!users.isEmpty())TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){signal.changed(users,taskId+":"+after);}
        });
    }
}
