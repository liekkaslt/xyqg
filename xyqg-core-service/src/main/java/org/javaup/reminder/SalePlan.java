package org.javaup.reminder;

import lombok.Data;
import org.javaup.id.OrderIdTime;
import java.time.LocalDateTime;

@Data
public class SalePlan {
    private long voucherId;
    private long saleVersion;
    private long detailVersion;
    private int status;
    private String title;
    private LocalDateTime beginTime;
    private LocalDateTime endTime;
    private LocalDateTime serverTime;
    public long beginMs() { return beginTime.atZone(OrderIdTime.ZONE).toInstant().toEpochMilli(); }
    public long endMs() { return endTime.atZone(OrderIdTime.ZONE).toInstant().toEpochMilli(); }
    public boolean upcoming() { return status==1 && beginTime.isAfter(serverTime); }
}
