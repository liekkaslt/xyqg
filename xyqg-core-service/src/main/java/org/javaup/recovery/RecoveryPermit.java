package org.javaup.recovery;

import io.micrometer.core.instrument.MeterRegistry;
import org.javaup.seckill.CoreSeckillProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
public class RecoveryPermit {
    private final StringRedisTemplate redis;
    private final RecoveryProperties props;
    private final String prefix;
    private final MeterRegistry metrics;
    private final DefaultRedisScript<String> script=new DefaultRedisScript<>();
    public RecoveryPermit(StringRedisTemplate redis,RecoveryProperties props,CoreSeckillProperties core,MeterRegistry metrics){
        this.redis=redis;this.props=props;this.metrics=metrics;prefix=core.getRedisPrefix()+":recovery:{dispatch}:";
        script.setLocation(new ClassPathResource("lua/core/recovery-permit.lua"));script.setResultType(String.class);
    }
    public boolean acquire(String orderId){
        ReservationCodec.positive(orderId);String result;
        try {result=redis.execute(script,List.of(prefix+"budget",prefix+"order:"+orderId),Integer.toString(props.getSharedQps()),Integer.toString(props.getCooldownMillis()));}
        catch(RuntimeException e){result="UNAVAILABLE";}
        if(!java.util.Set.of("ALLOWED","COOLDOWN","LIMITED","UNAVAILABLE").contains(result==null?"":result))result="UNAVAILABLE";
        metrics.counter("seckill.core.recovery.permit","result",result).increment();return "ALLOWED".equals(result);
    }
}
