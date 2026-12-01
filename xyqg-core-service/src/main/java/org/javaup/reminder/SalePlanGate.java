package org.javaup.reminder;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.javaup.exception.XyqgFrameException;
import org.javaup.seckill.CoreSeckillProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class SalePlanGate {
    private final StringRedisTemplate redis;
    private final CoreSeckillProperties props;
    private final ObjectMapper json=new ObjectMapper();
    private final DefaultRedisScript<String> script=new DefaultRedisScript<>();
    public SalePlanGate(StringRedisTemplate redis,CoreSeckillProperties props) {
        this.redis=redis;this.props=props;script.setLocation(new ClassPathResource("lua/core/sale-plan.lua"));script.setResultType(String.class);
    }
    public List<String> keys(long id) {
        String base=props.getRedisPrefix()+":seckill:{"+id+"}:";
        return List.of(base+"sale:plan",base+"claims",base+"reservations",base+"wait:queue");
    }
    public String snapshot(long id) { return redis.opsForValue().get(keys(id).get(0)); }
    public boolean matches(SalePlan p,String raw) {
        try {
            var node=json.readTree(raw);
            return "ACTIVE".equals(node.path("state").asText()) && node.path("version").asLong()==p.getSaleVersion()
                    && node.path("beginMs").asLong()==p.beginMs() && node.path("endMs").asLong()==p.endMs() && node.path("status").asInt()==p.getStatus();
        } catch(Exception e) { return false; }
    }
    private String encoded(SalePlan p,String state,String token) {
        if(p.getSaleVersion()<1 || p.getSaleVersion()>Integer.MAX_VALUE || p.endMs()<=p.beginMs())throw new IllegalStateException("开售计划数据不合法");
        try { return json.writeValueAsString(Map.of("state",state,"version",p.getSaleVersion(),"beginMs",p.beginMs(),"endMs",p.endMs(),"status",p.getStatus(),"owner",token)); }
        catch(Exception e) { throw new IllegalStateException("开售计划无法编码",e); }
    }
    public void beginChange(SalePlan p,String token) {
        String code=redis.execute(script,keys(p.getVoucherId()),"begin","",encoded(p,"CHANGING",token));
        if(!"OK".equals(code))throw new XyqgFrameException(switch(code==null?"":code) {
            case "STARTED" -> "活动已经开售，不能改期";
            case "ACCEPTED" -> "活动已有领取记录，不能直接改期";
            default -> "开售时间正在核对，请稍后重试";
        });
    }
    public void activate(SalePlan p,String expected) {
        if(!"OK".equals(redis.execute(script,keys(p.getVoucherId()),"activate",expected==null?"":expected,encoded(p,"ACTIVE",""))))
            throw new IllegalStateException("开售计划门控发生变化，保留原门控并重试同步");
    }
}
