package org.javaup.recovery;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.mapper.*;
import org.slf4j.*;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
public class ReplayWorker {
    private static final Logger log=LoggerFactory.getLogger(ReplayWorker.class);
    private final CoreReplayTaskMapper tasks;
    private final CoreMessageFailureMapper failures;
    private final ReplayInspector inspector;
    private final RecoveryPermit permit;
    private final ReplaySender sender;
    private final RecoveryProperties props;
    private final MeterRegistry metrics;
    public ReplayWorker(CoreReplayTaskMapper tasks,CoreMessageFailureMapper failures,ReplayInspector inspector,RecoveryPermit permit,ReplaySender sender,RecoveryProperties props,MeterRegistry metrics){
        this.tasks=tasks;this.failures=failures;this.inspector=inspector;this.permit=permit;this.sender=sender;this.props=props;this.metrics=metrics;
    }
    public void tick(){
        if(!props.isEnabled())return;
        for(long id:tasks.runnable(props.getBatchSize())){
            String token=UUID.randomUUID().toString();if(tasks.claim(id,token,props.getLeaseSeconds())!=1)continue;
            try {execute(tasks.selectById(id),token);}
            catch(Exception e){
                log.warn("CORE_REPLAY_RETRY taskId={}",id,e);
                tasks.finish(id,token,"RETRY","UNKNOWN","","本轮未确认，等待重新核对",props.getRetryMillis());
            }
        }
    }
    public void execute(ReplayTask task,String token) throws Exception {
        var verdict=inspector.inspect(failures.selectById(task.getFailureId()));
        if(!verdict.eligible()){
            String status=switch(verdict.code()){
                case "ALREADY_CREATED" -> "SUCCEEDED";
                case "CANCELED","EXPIRED" -> "SKIPPED";
                case "UNAVAILABLE" -> "RETRY";
                default -> "MANUAL";
            };
            finish(task,token,status,task.getDeliveryStatus(),task.getMessageId(),verdict.reason());return;
        }
        if(task.isPaused()){finish(task,token,task.getStatus(),task.getDeliveryStatus(),task.getMessageId(),"后续投递已暂停，继续核对在途消息的最终结果");return;}
        if(task.getAttempts()>=props.getMaxAttempts()){finish(task,token,"VERIFYING",task.getDeliveryStatus(),task.getMessageId(),"已达到投递次数上限，等待原消息处理或原预扣到期");return;}
        if(!permit.acquire(verdict.reservation().getOrderId())){finish(task,token,"RETRY",task.getDeliveryStatus(),task.getMessageId(),"等待共享发送额度或同订单冷却期");return;}
        if(tasks.owned(task.getId(),token)!=1 || tasks.attempt(task.getId(),token)!=1){
            finish(task,token,task.getStatus(),task.getDeliveryStatus(),task.getMessageId(),"任务已暂停或执行权已转移");return;
        }
        var r=verdict.reservation();
        try {
            String message=sender.send(task,r);
            log.info("CORE_REPLAY_SENT taskId={} orderId={} traceId={} messageId={}",task.getId(),r.getOrderId(),r.getTraceId(),message);
            finish(task,token,"VERIFYING","CONFIRMED",message,"Broker 已确认，等待核对 MySQL 终态");
        }catch(Exception e){
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            log.warn("CORE_REPLAY_SEND_UNKNOWN taskId={} orderId={} traceId={}",task.getId(),r.getOrderId(),r.getTraceId(),e);
            finish(task,token,"VERIFYING","UNKNOWN","","投递结果未知，保留原预扣并重新核对");
        }
    }
    private void finish(ReplayTask task,String token,String status,String delivery,String message,String result){
        if(tasks.finish(task.getId(),token,status,delivery,message,result,task.isPaused()?10000:props.getRetryMillis())==1)
            metrics.counter("seckill.core.replay","result",status).increment();
    }
}
