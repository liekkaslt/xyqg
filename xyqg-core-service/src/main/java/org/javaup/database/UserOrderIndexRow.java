package org.javaup.database;

import lombok.Data;
import java.time.LocalDateTime;
@Data
public class UserOrderIndexRow {
    private long userId;
    private long orderId;
    private long voucherId;
    private LocalDateTime createTime;
}
