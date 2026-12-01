package org.javaup.waitlist;

import org.javaup.exception.XyqgFrameException;
import org.javaup.execute.RateLimitHandler;
import org.javaup.ratelimit.extension.RateLimitScene;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

@Service
@EnableConfigurationProperties(WaitlistProperties.class)
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreWaitlistService {
    private final RedisWaitlistStore store;
    private final ISeckillVoucherService vouchers;
    private final SeckillEligibilityService audience;
    private final RateLimitHandler limits;
    private final SnowflakeIdGenerator ids;
    private final CoreSeckillService seckill;
    private final WaitlistProperties props;
    public CoreWaitlistService(RedisWaitlistStore store,ISeckillVoucherService vouchers,SeckillEligibilityService audience,
                               RateLimitHandler limits,SnowflakeIdGenerator ids,CoreSeckillService seckill,WaitlistProperties props) {
        props.validate();this.store=store;this.vouchers=vouchers;this.audience=audience;this.limits=limits;
        this.ids=ids;this.seckill=seckill;this.props=props;
    }
    public record Result(String status,String registrationId,long position,long waiting,String orderId,String traceId,String reason) { }
    private Result result(long voucher,long user,RedisWaitlistStore.View view) {
        if(view==null)return null;
        var e=view.entry();
        if(!Long.toString(voucher).equals(e.getVoucherId()) || !Long.toString(user).equals(e.getUserId()))
            throw new RedisReservations.CorruptRedisStateException("wait-state");
        if(e.getAllocatedAtMs()>0 || "RESERVED".equals(e.getStatus()) || "CREATED".equals(e.getStatus())) {
            var order=seckill.query(voucher,Long.parseLong(e.getOrderId()),user);
            return new Result(order.status(),e.getRegistrationId(),0,view.waiting(),e.getOrderId(),e.getTraceId(),order.reason());
        }
        return new Result(e.getStatus(),e.getRegistrationId(),view.position(),view.waiting(),null,null,e.getReason());
    }
    public Result current(long voucher,long user) {
        if(voucher<=0)throw new XyqgFrameException("活动 ID 不合法");
        return result(voucher,user,store.current(voucher,user));
    }
    public Result join(long voucher,long user) {
        if(voucher<=0)throw new XyqgFrameException("活动 ID 不合法");
        if(!props.isEnabled())throw new XyqgFrameException("当前暂停新增候补报名");
        limits.execute(voucher,user,RateLimitScene.WAITLIST_JOIN);
        var existing=store.current(voucher,user);
        if(existing!=null && java.util.Set.of("WAITING","RESERVED","CREATED").contains(existing.entry().getStatus()))return result(voucher,user,existing);
        var activity=vouchers.queryByVoucherId(voucher);audience.verifyUserLevel(activity,user);
        var e=new WaitlistEntry();e.setUserId(Long.toString(user));e.setVoucherId(Long.toString(voucher));
        e.setOrderId(Long.toString(ids.nextId()));e.setTraceId(Long.toString(ids.nextId()));e.setRegistrationId(e.getTraceId());
        var change=store.join(voucher,e,RedisReservations.window(activity),props.getCapacity());
        if(change.claimed()!=null) {
            var order=seckill.query(voucher,Long.parseLong(change.claimed().getOrderId()),user);
            return new Result(order.status(),null,0,0,change.claimed().getOrderId(),change.claimed().getTraceId(),order.reason());
        }
        return result(voucher,user,change.view());
    }
    public Result cancel(long voucher,long user,long registration) {
        if(voucher<=0)throw new XyqgFrameException("活动 ID 不合法");
        limits.execute(voucher,user,RateLimitScene.WAITLIST_CANCEL);
        return result(voucher,user,store.cancel(voucher,user,registration));
    }
}
