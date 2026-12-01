package org.javaup.sharding;

import com.google.common.collect.BoundType;
import org.apache.shardingsphere.sharding.api.sharding.standard.*;
import org.javaup.id.OrderIdTime;
import java.util.Collection;
import java.util.List;

/** Issuance month, not consumer time. A missing month fails closed. */
public final class OrderMonthShardingAlgorithm implements StandardShardingAlgorithm<Long> {
    @Override public String doSharding(Collection<String> targets, PreciseShardingValue<Long> value) {
        String target = value.getLogicTableName() + "_" + OrderIdTime.suffix(OrderIdTime.month(value.getValue()));
        if (!targets.contains(target)) throw new IllegalStateException("订单月表尚未就绪: " + target);
        return target;
    }

    @Override public Collection<String> doSharding(Collection<String> targets, RangeShardingValue<Long> value) {
        var range = value.getValueRange();
        long low = 0, high = Long.MAX_VALUE;
        if (range.hasLowerBound()) {
            low = range.lowerEndpoint();
            if (range.lowerBoundType() == BoundType.OPEN) {
                if (low == Long.MAX_VALUE) return List.of();
                low++;
            }
        }
        if (range.hasUpperBound()) {
            high = range.upperEndpoint();
            if (range.upperBoundType() == BoundType.OPEN) {
                if (high == Long.MIN_VALUE) return List.of();
                high--;
            }
        }
        low = Math.max(0, low);
        if (high < low) return List.of();
        String first = OrderIdTime.suffix(OrderIdTime.month(low));
        String last = OrderIdTime.suffix(OrderIdTime.month(high));
        String prefix = value.getLogicTableName() + "_";
        return targets.stream().filter(t -> t.startsWith(prefix))
                .filter(t -> t.substring(prefix.length()).compareTo(first) >= 0
                        && t.substring(prefix.length()).compareTo(last) <= 0).sorted().toList();
    }
    @Override public String getType() { return "ORDER_MONTH"; }
}
