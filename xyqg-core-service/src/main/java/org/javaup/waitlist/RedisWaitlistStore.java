package org.javaup.waitlist;

import com.fasterxml.jackson.databind.JsonNode;
import org.javaup.seckill.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class RedisWaitlistStore {
    private final RedisReservations redis;
    private final CoreSeckillProperties core;
    public RedisWaitlistStore(RedisReservations redis,CoreSeckillProperties core) { this.redis=redis;this.core=core; }
    public record View(WaitlistEntry entry,long position,long waiting) { }
    public record Change(String code,View view,Reservation claimed) { }
    public record Allocation(String code,Reservation reservation) { }
    private View view(JsonNode result) {
        var entry=redis.value(result.get("entry"),WaitlistEntry.class);
        return entry==null?null:new View(entry,result.path("position").asLong(),result.path("waiting").asLong());
    }
    public long waiting(long voucher) {
        var result=redis.execute(voucher,"wait-count");requireOk(result);return result.path("waiting").asLong();
    }
    public View current(long voucher,long user) {
        var result=redis.execute(voucher,"wait-current",user);requireOk(result);return view(result);
    }
    private void requireOk(JsonNode result) {
        if(!"OK".equals(RedisReservations.code(result)))throw RedisReservations.rejected(RedisReservations.code(result));
    }
    public Change join(long voucher,WaitlistEntry entry,RedisReservations.Window window,int capacity) {
        var result=redis.execute(voucher,"join",redis.encode(entry),redis.encode(window),capacity);
        String code=RedisReservations.code(result);
        if(!java.util.Set.of("JOINED","EXISTING","CLAIMED").contains(code))throw RedisReservations.rejected(code);
        return new Change(code,view(result),redis.reservation(result,"reservation"));
    }
    public View cancel(long voucher,long user,long registration) {
        var result=redis.execute(voucher,"wait-cancel",user,registration);
        if(!java.util.Set.of("OK","STALE").contains(RedisReservations.code(result)))throw RedisReservations.rejected(RedisReservations.code(result));
        return view(result);
    }
    public Allocation allocate(long voucher,RedisReservations.Window window) {
        var result=redis.execute(voucher,"allocate",redis.encode(window),core.getReservationSeconds(),core.getResendMillis());
        return new Allocation(RedisReservations.code(result),redis.reservation(result,"reservation"));
    }
}
