package org.javaup.waitlist;

import lombok.Data;

/** Request IDs are pre-issued at signup; inventory is reserved only on allocation. */
@Data
public class WaitlistEntry {
    private String userId;
    private String voucherId;
    private String registrationId;
    private String orderId;
    private String traceId;
    private long sequence;
    private long joinedAtMs;
    private long allocatedAtMs;
    private long beginMs;
    private long endMs;
    private String status;
    private String reason;
}
