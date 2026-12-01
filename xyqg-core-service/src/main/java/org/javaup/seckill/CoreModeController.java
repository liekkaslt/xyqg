package org.javaup.seckill;

import org.javaup.dto.Result;
import org.javaup.waitlist.WaitlistProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class CoreModeController {
    private final CoreSeckillProperties props;
    private final WaitlistProperties waitlist;
    public CoreModeController(CoreSeckillProperties props,WaitlistProperties waitlist) { this.props = props;this.waitlist=waitlist; }

    @GetMapping("/voucher/core-mode")
    public Result<Map<String, Boolean>> mode() {
        return Result.ok(Map.of("enabled", props.isEnabled(),"waitlistSupported",true,"waitlistEnabled",waitlist.isEnabled()));
    }
}
