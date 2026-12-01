package org.javaup.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.time.Duration;
import org.springframework.core.io.ClassPathResource;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@Component
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityRedisCache {
    private final StringRedisTemplate redis;
    private final RedissonClient redisson;
    private final ActivityCacheProperties props;
    private final ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
    private static final DefaultRedisScript<Long> PUT=script("put");
    private static final DefaultRedisScript<Long> INVALIDATE=script("invalidate");
    private static final DefaultRedisScript<Long> NEGATIVE=script("negative");
    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script=new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/activity/"+name+".lua"));script.setResultType(Long.class);return script;
    }
    private static final DefaultRedisScript<Long> REGISTER_PENDING=new DefaultRedisScript<>(
        "local t=redis.call('TIME'); redis.call('ZADD',KEYS[2],t[1]*1000+math.floor(t[2]/1000),ARGV[1]); return redis.call('SADD',KEYS[1],ARGV[1])",Long.class);
    private static final DefaultRedisScript<Long> FINISH_PENDING=new DefaultRedisScript<>(
        "redis.call('ZREM',KEYS[2],ARGV[1]); return redis.call('SREM',KEYS[1],ARGV[1])",Long.class);
    public ActivityRedisCache(StringRedisTemplate redis,RedissonClient redisson,ActivityCacheProperties props) {
        this.redis=redis;this.redisson=redisson;this.props=props;
    }
    List<String> keys(long id) {
        String base=props.getPrefix()+":{"+id+"}:";
        return List.of(base+"detail",base+"version",base+"null");
    }
    public String pendingKey(){return props.getPrefix()+":{bloom}:pending";}
    private String pendingSinceKey(){return props.getPrefix()+":{bloom}:pending-since";}
    public String channel(){return props.getPrefix()+":invalidate";}
    private String readyKey(){return props.getPrefix()+":bloom-ready";}
    private RBloomFilter<String> bloom(){return redisson.getBloomFilter(props.getPrefix()+":bloom:v1");}
    public ActivityDetail get(long id) {
        String data=redis.opsForValue().get(keys(id).get(0));
        try{return data==null?null:json.readValue(data,ActivityDetail.class);}
        catch(Exception e){redis.delete(keys(id).get(0));return null;}
    }
    public long version(long id) {
        String value=redis.opsForValue().get(keys(id).get(1));return value==null?0:Long.parseLong(value);
    }
    public boolean put(ActivityDetail d) {
        try {
            long ttl=Math.max(1,props.getRedisTtlSeconds())+ThreadLocalRandom.current().nextLong(Math.max(0,props.getRedisJitterSeconds())+1);
            return Long.valueOf(1).equals(redis.execute(PUT,keys(d.id()),Long.toString(d.version()),json.writeValueAsString(d),Long.toString(ttl)));
        } catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}
    }
    public void negative(long id,long expectedVersion){redis.execute(NEGATIVE,keys(id),Long.toString(expectedVersion),Long.toString(Math.max(1,props.getNullTtlSeconds())));}
    public boolean pending(long id){return Boolean.TRUE.equals(redis.opsForSet().isMember(pendingKey(),Long.toString(id)));}
    public void markPending(long id){redis.execute(REGISTER_PENDING,List.of(pendingKey(),pendingSinceKey()),Long.toString(id));}
    public void finishPending(long id){redis.execute(FINISH_PENDING,List.of(pendingKey(),pendingSinceKey()),Long.toString(id));}
    public Set<String> abandonedPending(){return redis.opsForZSet().rangeByScore(pendingSinceKey(),0,System.currentTimeMillis()-600000,0,10);}
    public boolean bloomReady(){return Boolean.TRUE.equals(redis.hasKey(readyKey())) && bloom().isExists();}
    public boolean mightExist(long id){return bloom().contains(Long.toString(id));}
    public boolean negativeHit(long id){return Boolean.TRUE.equals(redis.hasKey(keys(id).get(2)));}
    public void prepareBloom(){bloom().tryInit(100000,0.01);redis.delete(readyKey());}
    public void bloomAdd(long id){bloom().add(Long.toString(id));}
    public void ready(){redis.opsForValue().set(readyKey(),"1",Duration.ofMinutes(5));}
    public void invalidate(long id,long version){redis.execute(INVALIDATE,keys(id),Long.toString(version));}
    public void broadcast(long id,long version){redis.convertAndSend(channel(),id+":"+version);}
    public org.redisson.api.RLock lock(long id){return redisson.getLock(props.getPrefix()+":{"+id+"}:rebuild");}
}
