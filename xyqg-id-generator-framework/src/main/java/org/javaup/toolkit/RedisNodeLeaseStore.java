package org.javaup.toolkit;

import org.javaup.config.IdGeneratorProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.util.List;

public final class RedisNodeLeaseStore implements NodeLeaseStore {
    private final StringRedisTemplate redis;
    private final List<String> keys;
    private final DefaultRedisScript<List> acquire=script("acquire",List.class);
    private final DefaultRedisScript<Long> renew=script("renew",Long.class);
    private final DefaultRedisScript<Long> release=script("release",Long.class);
    public RedisNodeLeaseStore(StringRedisTemplate redis,IdGeneratorProperties props) {
        this.redis=redis;
        String base=props.getPrefix()+":{"+props.getDataCenterId()+":"+props.getWorkerId()+"}:";
        keys=List.of(base+"owner",base+"timestamp-fence");
    }
    private static <T>DefaultRedisScript<T> script(String name,Class<T> type) {
        var script=new DefaultRedisScript<T>();script.setLocation(new ClassPathResource("lua/id-node/"+name+".lua"));script.setResultType(type);return script;
    }
    @Override public Grant acquire(String owner,long ttl) {
        var values=redis.execute(acquire,keys,owner,Long.toString(ttl));
        if(values==null || values.size()!=3) throw new IllegalStateException("节点占用结果不可用");
        if(Long.parseLong(values.get(0).toString())!=1)return null;
        return new Grant(Long.parseLong(values.get(1).toString()),Long.parseLong(values.get(2).toString()));
    }
    @Override public long renew(String owner,long ttl) {
        Long until=redis.execute(renew,keys,owner,Long.toString(ttl));return until==null?0:until;
    }
    @Override public void release(String owner,long floor) { redis.execute(release,keys,owner,Long.toString(floor)); }
}
