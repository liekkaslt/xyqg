package org.javaup.recovery;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.mapper.CoreMessageFailureMapper;
import org.javaup.seckill.CoreSeckillProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class FailureRecords {
    private final CoreMessageFailureMapper mapper;
    private final CoreSeckillProperties core;
    private final MeterRegistry metrics;
    public FailureRecords(CoreMessageFailureMapper mapper,CoreSeckillProperties core,MeterRegistry metrics){this.mapper=mapper;this.core=core;this.metrics=metrics;}
    public MessageFailure record(byte[] bytes,String message,boolean dlq,String error) {
        if(bytes==null)bytes=new byte[0];
        var f=new MessageFailure();f.setSourceGroup(core.getConsumerGroup());f.setSourceTopic(core.getTopic());
        f.setMessageId(shorten(message,128));f.setInDlq(dlq);f.setLastError(shorten(error,512));
        try {
            var r=ReservationCodec.decode(bytes);f.setPayload(ReservationCodec.encode(r));
            f.setOrderId(Long.parseLong(r.getOrderId()));f.setTraceId(Long.parseLong(r.getTraceId()));
            f.setUserId(Long.parseLong(r.getUserId()));f.setVoucherId(Long.parseLong(r.getVoucherId()));
            f.setFailureKey(ReservationCodec.hash(core.getConsumerGroup()+":"+r.getOrderId()+":"+r.getTraceId()));
        }catch(RuntimeException e){
            f.setMalformed(true);f.setPayload(Base64.getEncoder().encodeToString(Arrays.copyOf(bytes,Math.min(bytes.length,ReservationCodec.MAX_BYTES))));
            f.setFailureKey(ReservationCodec.hash(core.getConsumerGroup()+":invalid:"+message+":"+f.getPayload()));
        }
        f.setPayloadHash(ReservationCodec.hash(f.getPayload()));return f;
    }
    @Transactional(rollbackFor=Exception.class)
    public void capture(byte[] bytes,String message,String error) {mapper.observe(record(bytes,message,false,error));}
    /** The page and its offset advance commit together. A stale scanner rolls the entire page back. */
    @Transactional(rollbackFor=Exception.class)
    public void archive(String key,String token,long next,List<MessageFailure> page) {
        for(var f:page)mapper.observe(f);
        if(mapper.advanceCursor(key,token,next)!=1)throw new IllegalStateException("死信归档租约失效");
    }
    public void captureSafely(byte[] bytes,String message,Exception error) {
        try { mapper.observe(record(bytes,message,false,"消费失败: "+error.getClass().getSimpleName())); }
        catch(RuntimeException unavailable){metrics.counter("seckill.core.failure.archive","result","unavailable").increment();}
    }
    public static String shorten(String value,int length){return value==null?"":value.substring(0,Math.min(value.length(),length));}
}
