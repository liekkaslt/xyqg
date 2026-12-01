package org.javaup.sharding;

import org.apache.shardingsphere.sharding.api.sharding.standard.*;
import java.util.Collection;
import java.util.List;

/** Fixed two-way user index partition; the partition count is a persisted schema contract. */
public final class UserOrderIndexShardingAlgorithm implements StandardShardingAlgorithm<Long> {
    @Override public String doSharding(Collection<String> targets, PreciseShardingValue<Long> value) {
        String target = value.getLogicTableName() + "_" + Math.floorMod(value.getValue(), 2);
        if (!targets.contains(target)) throw new IllegalStateException("用户订单索引尚未就绪: " + target);
        return target;
    }
    @Override public Collection<String> doSharding(Collection<String> targets, RangeShardingValue<Long> value) {
        return List.copyOf(targets);
    }
    @Override public String getType() { return "USER_ORDER_INDEX"; }
}
