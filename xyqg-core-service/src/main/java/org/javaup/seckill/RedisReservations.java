package org.javaup.seckill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.javaup.exception.XyqgFrameException;
import org.javaup.model.SeckillVoucherFullModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.*;

/** Redis admission, settlement and waitlist share one atomic state machine and one voucher hash slot. */
@Component
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class RedisReservations {
    private final StringRedisTemplate redis;
    private final ObjectMapper json=new ObjectMapper();
    private final CoreSeckillProperties props;
    private final DefaultRedisScript<String> state=new DefaultRedisScript<>();

    public RedisReservations(StringRedisTemplate redis,ObjectMapper ignored,CoreSeckillProperties props) {
        this.redis=redis;this.props=props;
        state.setLocation(new ClassPathResource("lua/core/state.lua"));state.setResultType(String.class);
    }
    public List<String> keys(String voucherId) {
        String base=props.getRedisPrefix()+":seckill:{"+voucherId+"}:";
        return List.of(base+"stock",base+"claims",base+"reservations",base+"pending",
                base+"wait:queue",base+"wait:members",base+"wait:state",base+"wait:sequence",base+"sale:plan");
    }
    public JsonNode execute(long voucher,String operation,Object... arguments) {
        return execute(Long.toString(voucher),operation,arguments);
    }
    private JsonNode execute(String voucher,String operation,Object... arguments) {
        Object[] argv=new Object[arguments.length+1];argv[0]=operation;
        for(int i=0;i<arguments.length;i++)argv[i+1]=String.valueOf(arguments[i]);
        String raw=redis.execute(state,keys(voucher),argv);
        try {
            JsonNode result=json.readTree(raw);
            if(result==null || !result.path("code").isTextual())throw new IllegalStateException("Redis 状态机结果不可用");
            if("CORRUPT".equals(code(result)))throw new CorruptRedisStateException(result.path("role").asText("unknown"));
            return result;
        } catch(CorruptReservationException e) { throw e; }
        catch(Exception e) { throw new IllegalStateException("Redis 状态机结果不可用",e); }
    }
    public static String code(JsonNode result) { return result.path("code").asText(); }
    public String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(Exception e) { throw new IllegalArgumentException("流水无法序列化",e); }
    }
    public <T>T value(JsonNode node,Class<T> type) {
        if(node==null || node.isNull() || node.isMissingNode())return null;
        try { return json.treeToValue(node,type); }
        catch(Exception e) { throw new CorruptReservationException(e); }
    }
    public Reservation reservation(JsonNode result,String field) { return value(result.get(field),Reservation.class); }
    private static List<String> strings(JsonNode node) {
        if(node==null || !node.isArray())return List.of();
        var values=new ArrayList<String>();node.forEach(n->values.add(n.asText()));return List.copyOf(values);
    }
    public boolean hasStock(long voucherId) { return Boolean.TRUE.equals(redis.hasKey(keys(Long.toString(voucherId)).get(0))); }
    public void initialize(long voucherId,int stock) {
        redis.opsForValue().setIfAbsent(keys(Long.toString(voucherId)).get(0),Integer.toString(stock));
    }
    public Reservation claim(long voucherId,long userId) {
        Reservation r=reservation(execute(voucherId,"claim",userId),"reservation");
        if(r!=null && (!Long.toString(voucherId).equals(r.getVoucherId()) || !Long.toString(userId).equals(r.getUserId())))
            throw new CorruptReservationException(new IllegalStateException("预扣归属不匹配"));
        return r;
    }
    public Reservation get(String voucherId,String traceId) {
        return reservation(execute(voucherId,"get",traceId),"reservation");
    }
    public Reservation reserve(Reservation r,SeckillVoucherFullModel voucher) {
        var window=window(voucher);
        JsonNode result=execute(r.getVoucherId(),"reserve",encode(r),window.beginMs(),window.endMs(),window.status(),
                props.getReservationSeconds(),props.getResendMillis());
        if(Set.of("RESERVED","EXISTING").contains(code(result)))return reservation(result,"reservation");
        throw rejected(code(result));
    }
    public static XyqgFrameException rejected(String code) {
        if("SOLD_OUT".equals(code) || "WAITLIST_REQUIRED".equals(code))return new WaitlistAvailableException(
                "SOLD_OUT".equals(code)?"库存不足，可加入候补":"回流库存优先分配候补用户，请加入候补");
        return new XyqgFrameException(switch(code) {
            case "NOT_STARTED" -> "抢券尚未开始";
            case "ENDED" -> "活动已经结束";
            case "UNAVAILABLE" -> "活动当前不可参与";
            case "SOLD_OUT" -> "库存不足，可加入候补";
            case "WAITLIST_REQUIRED" -> "回流库存优先分配候补用户，请加入候补";
            case "STOCK_MISSING","STOCK_INVALID" -> "库存正在核对，请稍后重试";
            case "STOCK_AVAILABLE" -> "当前已有可用库存，请直接领取";
            case "QUEUE_FULL" -> "候补人数已满，请稍后重试";
            case "PLAN_UNAVAILABLE" -> "开售时间更新中，请稍后重试";
            default -> "领取记录正在核对，请稍后查询";
        });
    }
    public static class WaitlistAvailableException extends XyqgFrameException {
        public WaitlistAvailableException(String message) { super(message); }
    }
    public boolean valid(Reservation expected) {
        Reservation actual=get(expected.getVoucherId(),expected.getTraceId());
        return actual!=null && "RESERVED".equals(actual.getStatus()) && expected.getQuantity()==1 && actual.getQuantity()==1
                && Objects.equals(actual.getOrderId(),expected.getOrderId()) && Objects.equals(actual.getTraceId(),expected.getTraceId())
                && Objects.equals(actual.getUserId(),expected.getUserId()) && Objects.equals(actual.getVoucherId(),expected.getVoucherId())
                && Objects.equals(actual.getSource(),expected.getSource()) && Objects.equals(actual.getWaitRegistrationId(),expected.getWaitRegistrationId())
                && Objects.equals(actual.getHandoffFromTraceId(),expected.getHandoffFromTraceId())
                && actual.getReservedAtMs()==expected.getReservedAtMs() && actual.getValidUntilMs()==expected.getValidUntilMs();
    }
    public record Window(long beginMs,long endMs,int status) { }
    public Window currentWindow(long voucherId) {
        var result=execute(voucherId,"plan-window");
        if(!"OK".equals(code(result)))throw rejected(code(result));
        return value(result.get("window"),Window.class);
    }
    public static Window window(SeckillVoucherFullModel v) {
        var zone=ZoneId.of("Asia/Shanghai");
        return new Window(v.getBeginTime().atZone(zone).toInstant().toEpochMilli(),v.getEndTime().atZone(zone).toInstant().toEpochMilli(),v.getStatus());
    }
    public record SettlementOutcome(String code,Reservation allocation,String queueError,String terminalError) {
        public SettlementOutcome(String code,Reservation allocation,String queueError) { this(code,allocation,queueError,null); }
    }
    public SettlementOutcome settleWithWaitlist(OrderProcess p,Window window) {
        var result=execute(p.getVoucherId(),"settle",encode(p.reservation()),"CREATED".equals(p.getStatus())?"CONFIRMED":"RELEASED",
                window==null?"":encode(window),props.getReservationSeconds());
        return new SettlementOutcome(code(result),reservation(result,"allocation"),
                result.path("queueError").isTextual()?result.path("queueError").asText():null,
                result.path("terminalError").isTextual()?result.path("terminalError").asText():null);
    }
    public String settle(OrderProcess p) { return settleWithWaitlist(p,null).code(); }
    public Set<String> due(long voucherId,int limit) {
        return new LinkedHashSet<>(strings(execute(voucherId,"due",System.currentTimeMillis(),limit).get("traces")));
    }
    public void postpone(Reservation r) { postponeTrace(r.getVoucherId(),r.getTraceId()); }
    public void postponeTrace(String voucherId,String traceId) {
        execute(voucherId,"postpone",traceId,System.currentTimeMillis()+props.getResendMillis());
    }
    public record ScanPage(String cursor,List<String> traces) { }
    public record Snapshot(Reservation reservation,String claim,boolean pending,String stock) { }
    public ScanPage scan(long voucherId,String cursor,int count) {
        var result=execute(voucherId,"scan",cursor,count);
        if(!"OK".equals(code(result)))throw new IllegalStateException("预扣扫描结果不可用");
        return new ScanPage(result.path("cursor").asText(),strings(result.get("traces")));
    }
    public Snapshot snapshot(long voucherId,long traceId,long userId) {
        var result=execute(voucherId,"snapshot",traceId,userId);
        return new Snapshot(reservation(result,"reservation"),result.path("claim").asText(),result.path("pending").asBoolean(),result.path("stock").asText());
    }
    public String stockValue(long voucherId) {
        var result=execute(voucherId,"stock");return result.path("value").isTextual()?result.path("value").asText():null;
    }
    public void validateSchema(long voucherId,boolean queue) { execute(voucherId,queue?"queue-check":"schema","core"); }
    public void validateWaitlistTerminal(OrderProcess p) {
        var result=execute(p.getVoucherId(),"wait-terminal-check",encode(p.reservation()),"CREATED".equals(p.getStatus())?"CONFIRMED":"RELEASED");
        if(!"OK".equals(code(result)))throw new CorruptRedisStateException("wait-state");
    }
    public String restorePending(Reservation r) { return code(execute(r.getVoucherId(),"restore",encode(r),props.getResendMillis())); }
    public static class CorruptReservationException extends IllegalStateException {
        public CorruptReservationException(Throwable cause) { super("预扣流水损坏",cause); }
    }
    public static class CorruptRedisStateException extends CorruptReservationException {
        private final String role;
        public CorruptRedisStateException(String role) { super(new IllegalStateException("Redis 键类型或记录不合法: "+role));this.role=role; }
        public String role() { return role; }
    }
}
