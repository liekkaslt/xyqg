package org.javaup.waitlist;

import org.javaup.exception.XyqgFrameException;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.springframework.stereotype.Component;

/** Recheck waitlist qualification before any formal stock deduction. Transient/config failures still retry. */
@Component
public class WaitlistQualification {
    private final ISeckillVoucherService vouchers;
    private final SeckillEligibilityService audience;
    private final RedisReservations redis;
    public WaitlistQualification(ISeckillVoucherService vouchers,SeckillEligibilityService audience,RedisReservations redis) {
        this.vouchers=vouchers;this.audience=audience;this.redis=redis;
    }
    public void verify(Reservation r) {
        var voucher=vouchers.queryByVoucherId(Long.parseLong(r.getVoucherId()));
        var window=redis.currentWindow(Long.parseLong(r.getVoucherId()));
        if(window.status()!=1 || r.getReservedAtMs()<window.beginMs() || r.getReservedAtMs()>=window.endMs())
            throw new Rejected("分配时活动不可参与，本次候补已取消");
        try { audience.verifyUserLevel(voucher,Long.parseLong(r.getUserId())); }
        catch(SeckillEligibilityService.UserIneligibleException e) { throw new Rejected(e.getMessage()); }
    }
    public static class Rejected extends XyqgFrameException { public Rejected(String message) { super(message); } }
}
