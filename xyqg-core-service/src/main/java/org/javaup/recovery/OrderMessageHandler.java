package org.javaup.recovery;

import io.micrometer.core.instrument.*;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.javaup.mapper.*;
import org.javaup.seckill.*;
import org.javaup.observability.ConsumeObservation;
import org.slf4j.*;
import org.springframework.stereotype.Service;
import java.nio.ByteBuffer;
import java.util.Objects;

/** Both topics execute the original transactional service. No stock logic is duplicated in replay. */
@Service
public class OrderMessageHandler {
    private static final Logger log=LoggerFactory.getLogger(OrderMessageHandler.class);
    private final CoreOrderTransactionService transactions;
    private final CoreOrderSettlement settlement;
    private final FailureRecords failures;
    private final CoreReplayTaskMapper tasks;
    private final CoreMessageFailureMapper records;
    private final MeterRegistry metrics;
    public OrderMessageHandler(CoreOrderTransactionService transactions,CoreOrderSettlement settlement,FailureRecords failures,CoreReplayTaskMapper tasks,CoreMessageFailureMapper records,MeterRegistry metrics){
        this.transactions=transactions;this.settlement=settlement;this.failures=failures;this.tasks=tasks;this.records=records;this.metrics=metrics;
    }
    public ConsumeResult consume(MessageView view,boolean replay){
        Timer.Sample timer=Timer.start(metrics);String outcome="retry",lane=replay?"replay":"normal";byte[] bytes=new byte[0];
        try(var observation=ConsumeObservation.open(metrics,lane)) {
          observation.clientWait(view);
          try {
            ByteBuffer body=view.getBody().duplicate();boolean oversized=body.remaining()>ReservationCodec.MAX_BYTES;
            bytes=new byte[Math.min(body.remaining(),ReservationCodec.MAX_BYTES+1)];body.get(bytes);
            if(oversized)throw new IllegalArgumentException("消息超过原预扣大小限制");
            var r=ReservationCodec.decode(bytes);
            if(replay){
                String key=view.getProperties().get("replayTask");ReplayTask task=key==null?null:tasks.byKey(key);
                MessageFailure f=task==null?null:records.selectById(task.getFailureId());
                if(f==null || f.isMalformed() || f.isPayloadConflict() || !Objects.equals(f.getPayloadHash(),ReservationCodec.hash(f.getPayload())) || !Objects.equals(f.getPayload(),ReservationCodec.encode(r))
                        || !Objects.equals(task.getOrderId(),Long.parseLong(r.getOrderId())))throw new IllegalArgumentException("重放任务与原消息不一致");
            }
            log.info("CORE_CONSUME_STARTED lane={} orderId={} traceId={} messageId={}",lane,r.getOrderId(),r.getTraceId(),view.getMessageId());
            OrderProcess p=transactions.consume(r);
            try(var timing=ConsumeObservation.phase(ConsumeObservation.Phase.SETTLEMENT)) {
                settlement.synchronize(p);timing.returned();
            }
            outcome=p.getStatus();return ConsumeResult.SUCCESS;
        }catch(Exception e){
            log.warn("CORE_CONSUME_RETRY lane={} messageId={}",lane,view.getMessageId(),e);
            failures.captureSafely(bytes,view.getMessageId().toString(),e);return ConsumeResult.FAILURE;
        }finally{
            metrics.counter("seckill.core.consume","result",outcome,"lane",lane).increment();
            timer.stop(Timer.builder("seckill.core.consume.duration").tag("result",outcome).tag("lane",lane).register(metrics));
          }
        }
    }
}
