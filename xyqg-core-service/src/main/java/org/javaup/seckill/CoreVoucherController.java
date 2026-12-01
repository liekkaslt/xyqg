package org.javaup.seckill;
import jakarta.validation.Valid;
import org.javaup.dto.*;
import org.javaup.entity.Voucher;
import org.javaup.execute.RateLimitHandler;
import org.javaup.ratelimit.extension.RateLimitScene;
import org.javaup.service.ISeckillAccessTokenService;
import org.javaup.mapper.VoucherMapper;
import org.javaup.activity.ActivityQueryService;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.utils.UserHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.List;

@RestController
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreVoucherController {
    private final VoucherMapper vouchers;
    private final ActivityQueryService activities;
    private final ISeckillAccessTokenService tokens;
    private final RateLimitHandler limits;
    public CoreVoucherController(VoucherMapper vouchers,ActivityQueryService activities,ISeckillAccessTokenService tokens,RateLimitHandler limits){
        this.vouchers=vouchers;this.activities=activities;this.tokens=tokens;this.limits=limits;
    }
    @GetMapping("/voucher/list/{shopId}")
    public Result<List<Voucher>> list(@PathVariable("shopId") Long shopId){return Result.ok(vouchers.queryVoucherOfShop(shopId));}
    @PostMapping("/voucher/get")
    public Result<SeckillVoucherFullModel> get(@Valid @RequestBody GetSeckillVoucherDto p){return Result.ok(activities.get(p.getVoucherId()).toSeckillModel());}
    @GetMapping("/voucher-order/seckill/token/{id}")
    public Result<String> token(@PathVariable("id") Long id){
        Long userId=UserHolder.getUser().getId();limits.execute(id,userId,RateLimitScene.ISSUE_TOKEN);
        return Result.ok(tokens.issueAccessToken(id,userId));
    }
}
