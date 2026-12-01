package org.javaup.recovery;

import org.javaup.mapper.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

@Service
public class ReplayRequests {
    public record Requested(String failureId,String taskId,String code,String reason) { }
    private final CoreMessageFailureMapper failures;
    private final CoreReplayTaskMapper tasks;
    private final ReplayInspector inspector;
    private final RecoveryProperties props;
    private final TransactionTemplate tx;
    public ReplayRequests(CoreMessageFailureMapper failures,CoreReplayTaskMapper tasks,ReplayInspector inspector,RecoveryProperties props,PlatformTransactionManager manager){
        this.failures=failures;this.tasks=tasks;this.inspector=inspector;this.props=props;this.tx=new TransactionTemplate(manager);
    }
    public List<Requested> create(List<Long> ids,long actor){
        if(!props.isEnabled())throw new IllegalStateException("人工重放当前已关闭");
        if(ids==null || ids.isEmpty() || ids.size()>20 || ids.stream().anyMatch(id->id==null || id<=0))throw new IllegalArgumentException("每次请选择 1 至 20 条记录");
        var result=new ArrayList<Requested>();
        for(long id:new TreeSet<>(ids)){
            var failure=failures.selectById(id);var previous=tasks.byFailure(id);
            if(previous!=null){result.add(new Requested(Long.toString(id),previous.getId().toString(),"EXISTING","已有恢复任务，保留原状态"));continue;}
            var verdict=inspector.inspect(failure);
            if(!verdict.eligible()){result.add(new Requested(Long.toString(id),null,verdict.code(),verdict.reason()));continue;}
            // Redis preflight has finished before this short MySQL transaction obtains any row lock.
            result.add(tx.execute(status->{
                var current=failures.lock(id);var existing=tasks.byFailure(id);
                if(existing!=null)return new Requested(Long.toString(id),existing.getId().toString(),"EXISTING","已有恢复任务，保留原状态");
                if(current==null || current.isMalformed() || current.isPayloadConflict()
                        || !Objects.equals(current.getOrderId(),failure.getOrderId()) || !Objects.equals(current.getPayloadHash(),failure.getPayloadHash()))
                    return new Requested(Long.toString(id),null,"MANUAL","失败记录已变化，请重新预检");
                tasks.ensure(id,current.getOrderId(),UUID.randomUUID().toString(),actor);
                var task=tasks.byFailure(id);return new Requested(Long.toString(id),task.getId().toString(),"CREATED","任务已持久化，等待执行");
            }));
        }
        return result;
    }
    public void pause(long id,boolean paused,long actor){
        if(id<=0 || tasks.pause(id,paused,actor)!=1)throw new IllegalArgumentException("任务不存在或已经结束");
    }
}
