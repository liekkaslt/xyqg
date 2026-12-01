package org.javaup.reminder;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.javaup.seckill.CoreSeckillProperties;
import org.slf4j.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;

@Component
public class RedisNoticeSignal implements NoticeSignal {
    private static final Logger log=LoggerFactory.getLogger(RedisNoticeSignal.class);
    private final StringRedisTemplate redis;
    private final NoticeHub hub;
    private final CoreSeckillProperties props;
    private final ObjectMapper json=new ObjectMapper();
    private final ThreadPoolExecutor publisher=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),r->{var t=new Thread(r,"notice-publish");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    public RedisNoticeSignal(StringRedisTemplate redis,NoticeHub hub,CoreSeckillProperties props){this.redis=redis;this.hub=hub;this.props=props;}
    public String channel(){return props.getRedisPrefix()+":notice-hints";}
    @Override public void changed(List<Long> users,String eventId) {
        try {hub.changed(users,eventId);publisher.execute(()->{
            try{redis.convertAndSend(channel(),json.writeValueAsString(Map.of("users",users.stream().map(String::valueOf).toList(),"eventId",eventId)));}
            catch(Exception e){log.debug("NOTICE_HINT_MISSED; inbox retained: {}",e.getMessage());}
        });}
        catch(Exception e){log.debug("NOTICE_HINT_MISSED; inbox retained: {}",e.getMessage());}
    }
    public void receive(byte[] bytes) {
        if(bytes.length>65536)return;
        try {
            var node=json.readTree(new String(bytes,StandardCharsets.UTF_8));var list=node.path("users");String event=node.path("eventId").asText();
            if(!list.isArray() || list.size()>500 || event.length()>100)return;
            List<Long> ids=new ArrayList<>();for(var item:list){long id=Long.parseLong(item.asText());if(id<=0)return;ids.add(id);}
            hub.changed(ids,event);
        }catch(Exception ignored){/* Untrusted hints never change database state. */}
    }
    @PreDestroy public void close(){publisher.shutdownNow();}
}
