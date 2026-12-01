package org.javaup.recovery;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.mapper.CoreMessageFailureMapper;
import org.slf4j.*;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
public class DlqArchiver {
    private static final Logger log=LoggerFactory.getLogger(DlqArchiver.class);
    private final DlqReader reader;
    private final FailureRecords records;
    private final CoreMessageFailureMapper mapper;
    private final RecoveryProperties props;
    private final MeterRegistry metrics;
    public DlqArchiver(DlqReader reader,FailureRecords records,CoreMessageFailureMapper mapper,RecoveryProperties props,MeterRegistry metrics){this.reader=reader;this.records=records;this.mapper=mapper;this.props=props;this.metrics=metrics;}
    public void tick(){
        if(!props.isDlqEnabled())return;
        try {
            for(var queue:reader.queues().stream().limit(8).toList()){
                String key="DLQ:"+ReservationCodec.hash(queue.topic()+":"+queue.broker()+":"+queue.id()).substring(0,28);
                String token=UUID.randomUUID().toString();mapper.ensureCursor(key);
                if(mapper.claimCursor(key,token,props.getLeaseSeconds())!=1)continue;
                try{
                    var cursor=mapper.cursor(key);if(!token.equals(cursor.getLeaseToken()))continue;
                    var page=reader.read(queue,cursor.getLastId(),props.getBatchSize());
                    if(page.retentionGap()){metrics.counter("seckill.core.dlq.retention.gap").increment();log.warn("CORE_DLQ_RETENTION_GAP broker={} queue={} offset={}",queue.broker(),queue.id(),cursor.getLastId());}
                    records.archive(key,token,page.nextOffset(),page.entries().stream().map(e->records.record(e.body(),e.messageId(),true,"消息已进入死信，等待核对")).toList());
                    metrics.counter("seckill.core.dlq.archived").increment(page.entries().size());
                }finally{mapper.releaseCursor(key,token);}
            }
            metrics.counter("seckill.core.dlq.scan","result","success").increment();
        }catch(Exception e){metrics.counter("seckill.core.dlq.scan","result","retry").increment();log.debug("DLQ archive waiting for middleware: {}",e.getMessage());}
    }
}
