package org.javaup.seckill;

import org.javaup.exception.XyqgFrameException;
import org.javaup.execute.RateLimitHandler;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.ratelimit.extension.RateLimitScene;
import org.javaup.service.ISeckillAccessTokenService;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class CoreSeckillService {
    private static final Logger log = LoggerFactory.getLogger(CoreSeckillService.class);
    private final CoreOrderRepository orders;
    private final CoreOrderTransactionService transactions;
    private final CoreOrderSettlement settlement;
    private final RedisReservations reservations;
    private final OrderMessageSender sender;
    private final ISeckillAccessTokenService tokens;
    private final RateLimitHandler limiter;
    private final ISeckillVoucherService vouchers;
    private final SeckillEligibilityService audience;
    private final SnowflakeIdGenerator ids;

    public CoreSeckillService(CoreOrderRepository orders, CoreOrderTransactionService transactions,
                             CoreOrderSettlement settlement, RedisReservations reservations,
                             OrderMessageSender sender, ISeckillAccessTokenService tokens,
                             RateLimitHandler limiter, ISeckillVoucherService vouchers,
                             SeckillEligibilityService audience, SnowflakeIdGenerator ids) {
        this.orders = orders;
        this.transactions = transactions;
        this.settlement = settlement;
        this.reservations = reservations;
        this.sender = sender;
        this.tokens = tokens;
        this.limiter = limiter;
        this.vouchers = vouchers;
        this.audience = audience;
        this.ids = ids;
    }

    public SeckillResult submit(long voucherId, long userId, String token) {
        limiter.execute(voucherId, userId, RateLimitScene.SECKILL_ORDER);
        // A retry after losing the HTTP response recovers the original request,
        // even when that request already consumed its one-time credential.
        Reservation existing = reservations.claim(voucherId, userId);
        if (existing != null) return result(existing, userId);
        if (tokens.isEnabled() && (token == null || !tokens.validateAndConsume(voucherId, userId, token))) {
            throw new XyqgFrameException("令牌校验失败，请重新点击抢券");
        }
        SeckillVoucherFullModel voucher = vouchers.queryByVoucherId(voucherId);
        audience.verifyUserLevel(voucher, userId);
        if (!reservations.hasStock(voucherId)) {
            Integer initialStock = transactions.prepareStock(voucherId);
            if (initialStock != null) reservations.initialize(voucherId, initialStock);
        }
        Reservation r = new Reservation();
        r.setOrderId(Long.toString(ids.nextId()));
        r.setTraceId(Long.toString(ids.nextId()));
        r.setUserId(Long.toString(userId));
        r.setVoucherId(Long.toString(voucherId));
        r.setReservedAtMs(org.javaup.id.OrderIdTime.issuedAtMillis(Long.parseLong(r.getOrderId())));
        try { r = reservations.reserve(r, voucher); }
        catch(RedisReservations.WaitlistAvailableException e) {
            return new SeckillResult(null,Long.toString(voucherId),"WAITLIST_AVAILABLE",null,e.getMessage());
        }
        if (!"RESERVED".equals(r.getStatus())) return result(r, userId);
        String delivery = dispatch(r);
        return SeckillResult.pending(r, delivery);
    }

    public String dispatch(Reservation r) {
        try {
            sender.send(r);
            return "CONFIRMED";
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("CORE_SEND_UNKNOWN orderId={} traceId={}", r.getOrderId(), r.getTraceId(), e);
            // Do not refund: Broker may already have received the message.
            return "UNKNOWN";
        }
    }

    public SeckillResult query(long voucherId, long orderId, long userId) {
        OrderProcess p = orders.find(orderId);
        if (p != null) {
            authorize(p, voucherId, userId);
            return SeckillResult.from(p);
        }
        Reservation r = reservations.claim(voucherId, userId);
        if (r == null || !r.getOrderId().equals(Long.toString(orderId))) {
            throw new XyqgFrameException("没有找到该抢券请求");
        }
        return SeckillResult.pending(r, "UNKNOWN");
    }

    public SeckillResult current(long voucherId, long userId) {
        try {
            Reservation r = reservations.claim(voucherId, userId);
            if (r != null) return result(r, userId);
        } catch (RuntimeException e) {
            OrderProcess committed = orders.latest(userId, voucherId);
            if (committed != null && !"PENDING".equals(committed.getStatus())) return SeckillResult.from(committed);
            throw e;
        }
        OrderProcess latest = orders.latest(userId, voucherId);
        return latest == null ? null : SeckillResult.from(latest);
    }

    private SeckillResult result(Reservation r, long userId) {
        return query(Long.parseLong(r.getVoucherId()), Long.parseLong(r.getOrderId()), userId);
    }

    public SeckillResult cancel(long voucherId, long orderId, long userId) {
        OrderProcess p = orders.find(orderId);
        Reservation r;
        if (p != null) {
            authorize(p, voucherId, userId);
            r = p.reservation();
        } else {
            r = reservations.claim(voucherId, userId);
            if (r == null || !r.getOrderId().equals(Long.toString(orderId))) {
                throw new XyqgFrameException("没有找到该抢券请求");
            }
        }
        p = transactions.cancel(r, false);
        settlement.synchronize(p);
        return SeckillResult.from(p);
    }

    private void authorize(OrderProcess p, long voucherId, long userId) {
        if (p.getVoucherId() != voucherId || p.getUserId() != userId) {
            throw new XyqgFrameException("没有找到该抢券请求");
        }
    }
}
