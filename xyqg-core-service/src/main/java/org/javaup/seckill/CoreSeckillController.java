package org.javaup.seckill;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.javaup.dto.Result;
import org.javaup.utils.UserHolder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/voucher-order/core")
@ConditionalOnProperty(name = "seckill.core.enabled", havingValue = "true")
public class CoreSeckillController {
    private final CoreSeckillService service;
    public CoreSeckillController(CoreSeckillService service) { this.service = service; }

    public record Submit(@NotNull @Positive Long voucherId, String accessToken) {}
    public record Lookup(@NotNull @Positive Long voucherId, @NotNull @Positive Long orderId) {}

    @PostMapping("/submit")
    public Result<SeckillResult> submit(@Valid @RequestBody Submit body) {
        return Result.ok(service.submit(body.voucherId(), UserHolder.getUser().getId(), body.accessToken()));
    }

    @PostMapping("/result")
    public Result<SeckillResult> result(@Valid @RequestBody Lookup body) {
        return Result.ok(service.query(body.voucherId(), body.orderId(), UserHolder.getUser().getId()));
    }

    @GetMapping("/current/{voucherId}")
    public Result<SeckillResult> current(@PathVariable("voucherId") long voucherId) {
        return Result.ok(service.current(voucherId, UserHolder.getUser().getId()));
    }

    @PostMapping("/cancel")
    public Result<SeckillResult> cancel(@Valid @RequestBody Lookup body) {
        return Result.ok(service.cancel(body.voucherId(), body.orderId(), UserHolder.getUser().getId()));
    }
}
