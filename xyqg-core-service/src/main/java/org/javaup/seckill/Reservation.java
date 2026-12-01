package org.javaup.seckill;

import lombok.Data;
import lombok.NoArgsConstructor;

/** IDs are strings in Redis JSON: Lua numbers cannot represent Snowflake IDs exactly. */
@Data
@NoArgsConstructor
public class Reservation {
    private String orderId;
    private String traceId;
    private String userId;
    private String voucherId;
    private String status;
    private long reservedAtMs;
    private long validUntilMs;
    private int quantity = 1;
    private String source;
    private String waitRegistrationId;
    private String handoffFromTraceId;
    private String handoffTraceId;
}
