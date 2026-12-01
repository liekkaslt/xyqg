package org.javaup.waitlist;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.javaup.dto.Result;
import org.javaup.utils.UserHolder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/voucher-order/core/waitlist")
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreWaitlistController {
    private final CoreWaitlistService service;
    public CoreWaitlistController(CoreWaitlistService service) { this.service=service; }
    public record Join(@NotNull @Positive Long voucherId) { }
    public record Cancel(@NotNull @Positive Long voucherId,@NotNull @Positive Long registrationId) { }
    @PostMapping("/join") public Result<CoreWaitlistService.Result> join(@Valid @RequestBody Join body) {
        return Result.ok(service.join(body.voucherId(),UserHolder.getUser().getId()));
    }
    @GetMapping("/current/{voucherId}") public Result<CoreWaitlistService.Result> current(@PathVariable("voucherId") long voucher) {
        return Result.ok(service.current(voucher,UserHolder.getUser().getId()));
    }
    @PostMapping("/cancel") public Result<CoreWaitlistService.Result> cancel(@Valid @RequestBody Cancel body) {
        return Result.ok(service.cancel(body.voucherId(),UserHolder.getUser().getId(),body.registrationId()));
    }
}
