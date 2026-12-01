package org.javaup.orders;

import com.google.common.collect.Range;
import org.apache.shardingsphere.sharding.api.sharding.standard.*;
import org.javaup.id.OrderIdTime;
import org.javaup.sharding.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderMonthRoutingTest {
    private final OrderMonthShardingAlgorithm algorithm=new OrderMonthShardingAlgorithm();
    private final List<String> targets=List.of("tb_voucher_order_202610","tb_voucher_order_202611","tb_voucher_order_202612","tb_voucher_order_202701");
    private Collection<String> route(Range<Long> range) {
        return algorithm.doSharding(targets,new RangeShardingValue<>("tb_voucher_order","id",null,range));
    }
    private long id(String time) { return MonthlyOrderTestSupport.id(time); }
    @Test void exactIdUsesShanghaiIssuanceMonth() {
        assertEquals("tb_voucher_order_202612",algorithm.doSharding(targets,
                new PreciseShardingValue<>("tb_voucher_order","id",null,id("2026-11-30T16:00:00Z"))));
        assertEquals(YearMonth.of(2026,11),OrderIdTime.month(id("2026-11-30T15:59:59.999Z")));
    }
    @Test void halfOpenMonthBoundaryDoesNotReadNextMonth() {
        long from=OrderIdTime.lowerBound(Instant.parse("2026-10-31T16:00:00Z"));
        long to=OrderIdTime.lowerBound(Instant.parse("2026-11-30T16:00:00Z"));
        assertEquals(List.of("tb_voucher_order_202611"),route(Range.closedOpen(from,to)));
        assertEquals(List.of("tb_voucher_order_202611","tb_voucher_order_202612"),route(Range.closed(from,to)));
    }
    @Test void crossesYearAndSelectsOnlyExistingMonths() {
        assertEquals(List.of("tb_voucher_order_202612","tb_voucher_order_202701"),
                route(Range.closed(id("2026-12-10T00:00:00Z"),id("2027-01-10T00:00:00Z"))));
    }
    @Test void unboundedRangeAndLongEdgesDoNotOverflow() {
        assertEquals(targets,route(Range.all()));
        assertTrue(route(Range.greaterThan(Long.MAX_VALUE)).isEmpty());
        assertTrue(route(Range.lessThan(Long.MIN_VALUE)).isEmpty());
        assertTrue(route(Range.lessThan(0L)).isEmpty());
    }
    @Test void missingOrInvalidMonthFailsClosed() {
        assertThrows(IllegalStateException.class,()->algorithm.doSharding(targets,
                new PreciseShardingValue<>("tb_voucher_order","id",null,id("2027-02-01T00:00:00Z"))));
        assertThrows(IllegalArgumentException.class,()->OrderIdTime.month(-1));
    }
    @Test void codecClampsBeforeEpochAndRoundsSubMillisUp() {
        assertEquals(0,OrderIdTime.lowerBound(Instant.EPOCH));
        Instant instant=Instant.parse("2026-11-24T00:00:00.123456Z");
        assertEquals(instant.toEpochMilli()+1,OrderIdTime.issuedAtMillis(OrderIdTime.lowerBound(instant)));
        assertThrows(IllegalArgumentException.class,()->OrderIdTime.lowerBound(Instant.parse("2100-01-01T00:00:00Z")));
    }
    @Test void userIndexRoutesByUserAndHasNoOrderMonthDependency() {
        var index=new UserOrderIndexShardingAlgorithm();
        assertEquals("tb_user_order_index_1",index.doSharding(List.of("tb_user_order_index_0","tb_user_order_index_1"),
                new PreciseShardingValue<>("tb_user_order_index","user_id",null,1001L)));
    }
}
