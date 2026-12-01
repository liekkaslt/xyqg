package org.javaup.recovery;

import org.javaup.mapper.CoreOrderMapper;
import org.javaup.orders.OrderRouteGuard;
import org.javaup.seckill.*;
import org.springframework.stereotype.Service;
import java.util.Objects;

@Service
public class ReplayInspector {
    public record Verdict(String code,String reason,Reservation reservation) {public boolean eligible(){return "ELIGIBLE".equals(code);}}
    private final CoreOrderRepository orders;
    private final CoreOrderMapper monthly;
    private final RedisReservations redis;
    private final OrderRouteGuard routes;
    public ReplayInspector(CoreOrderRepository orders,CoreOrderMapper monthly,RedisReservations redis,OrderRouteGuard routes){this.orders=orders;this.monthly=monthly;this.redis=redis;this.routes=routes;}
    public Verdict inspect(MessageFailure f) {
        if(f==null)return no("MANUAL","失败记录不存在");
        if(f.isMalformed() || f.isPayloadConflict())return no("MANUAL","消息损坏或同一流水存在内容冲突，需人工核对");
        try {
            var r=ReservationCodec.decode(f.getPayload());long id=Long.parseLong(r.getOrderId());
            if(!Objects.equals(f.getPayloadHash(),ReservationCodec.hash(f.getPayload())) || !Objects.equals(f.getOrderId(),id)
                    || !Objects.equals(f.getTraceId(),Long.parseLong(r.getTraceId())) || !Objects.equals(f.getUserId(),Long.parseLong(r.getUserId()))
                    || !Objects.equals(f.getVoucherId(),Long.parseLong(r.getVoucherId())))return no("MANUAL","失败记录与原消息归属不一致");
            if(!routes.registered(id))return no("MANUAL","原订单月份未注册，需核对路由");
            OrderProcess p=orders.find(id);
            if(p!=null){
                if(p.getTraceId()!=f.getTraceId() || p.getUserId()!=f.getUserId() || p.getVoucherId()!=f.getVoucherId()
                        || p.getReservedAtMs()!=r.getReservedAtMs() || p.getValidUntilMs()!=r.getValidUntilMs())return no("MANUAL","MySQL 处理流水与原消息不一致");
                if("CREATED".equals(p.getStatus()) || "CANCELED".equals(p.getStatus())){
                    orders.verifyTerminal(p);return no("CREATED".equals(p.getStatus())?"ALREADY_CREATED":"CANCELED","CREATED".equals(p.getStatus())?"原订单已成单":"原订单已取消，继续走原库存补偿");
                }
                if(!"PENDING".equals(p.getStatus()))return no("MANUAL","处理流水状态不合法");
            }
            if(monthly.selectById(id)!=null)return no("MANUAL","正式订单与处理状态不一致");
            if(System.currentTimeMillis()>=r.getValidUntilMs())return no("EXPIRED","原预扣已超时，等待原取消及释放流程");
            var snapshot=redis.snapshot(f.getVoucherId(),f.getTraceId(),f.getUserId());
            if(!Objects.equals(snapshot.claim(),r.getTraceId()) || !redis.valid(r))return no("INVALID_RESERVATION","原预扣或用户占用标记无效，需核对");
            return new Verdict("ELIGIBLE","原订单待处理且预扣有效",r);
        }catch(IllegalArgumentException e){return no("MANUAL","原消息不合法");}
        catch(RuntimeException e){return no("UNAVAILABLE","核对暂未完成，等待中间件恢复");}
    }
    private static Verdict no(String code,String reason){return new Verdict(code,reason,null);}
}
