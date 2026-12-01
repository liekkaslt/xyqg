package org.javaup.orders;

import org.javaup.dto.Result;
import org.javaup.utils.UserHolder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDateTime;

@RestController
@RequestMapping("/orders")
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class MyOrderController {
    private final MyOrderQueryService queries;
    public MyOrderController(MyOrderQueryService queries) { this.queries=queries; }
    @GetMapping
    public Result<MyOrderQueryService.OrderPage> list(
            @RequestParam(name="before",required=false) Long before,
            @RequestParam(name="limit",defaultValue="10") int limit,
            @RequestParam(name="from",required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name="to",required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to) {
        return Result.ok(queries.page(UserHolder.getUser().getId(),before,limit,from,to));
    }
    @GetMapping("/{orderId}")
    public Result<MyOrderQueryService.OrderView> detail(@PathVariable("orderId") long orderId) {
        return Result.ok(queries.detail(UserHolder.getUser().getId(),orderId));
    }
}
