package org.javaup.id;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Shared by the Snowflake writer and order routing. Never change this layout for existing IDs. */
public final class OrderIdTime {
    public static final long EPOCH_MILLIS = 1288834974657L;
    public static final int TIME_SHIFT = 22;
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    private OrderIdTime() { }

    public static long issuedAtMillis(long id) {
        if (id < 0) throw new IllegalArgumentException("订单号必须为非负 Snowflake ID");
        return EPOCH_MILLIS + (id >>> TIME_SHIFT);
    }

    public static Instant issuedAt(long id) { return Instant.ofEpochMilli(issuedAtMillis(id)); }
    public static YearMonth month(long id) { return YearMonth.from(issuedAt(id).atZone(ZONE)); }
    public static String suffix(YearMonth month) { return month.format(MONTH); }
    public static String table(long id) { return "tb_voucher_order_" + suffix(month(id)); }

    /** First possible ID at an instant; suitable for [from, to) query bounds. */
    public static long lowerBound(Instant instant) {
        long millis = instant.toEpochMilli();
        // Round sub-millisecond instants up because the generator's clock uses milliseconds.
        if (instant.getNano() % 1_000_000 != 0) millis = Math.addExact(millis, 1);
        if (millis <= EPOCH_MILLIS) return 0;
        long delta = millis - EPOCH_MILLIS;
        if (delta > (Long.MAX_VALUE >>> TIME_SHIFT)) {
            throw new IllegalArgumentException("查询时间超过订单号可表达的范围");
        }
        return delta << TIME_SHIFT;
    }
}
