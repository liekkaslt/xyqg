package org.javaup.orders;

import org.javaup.id.OrderIdTime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Validate against the currently registered routes before querying a sharded order. No database I/O. */
@Component
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public final class OrderRouteGuard {
    private final MonthlyOrderRuntime runtime;
    public OrderRouteGuard(MonthlyOrderRuntime runtime) { this.runtime = runtime; }

    public boolean registered(long id) {
        return id > 0 && runtime.registeredMonths().contains(OrderIdTime.suffix(OrderIdTime.month(id)));
    }
}
