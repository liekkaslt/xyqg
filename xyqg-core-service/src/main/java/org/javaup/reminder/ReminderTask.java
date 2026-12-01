package org.javaup.reminder;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("tb_activity_reminder_task")
public class ReminderTask {
    @TableId(type=IdType.AUTO) private Long id;
    private long voucherId;
    private long saleVersion;
    private LocalDateTime triggerTime;
    private String status;
    private boolean planSynced;
    private String sendStatus;
    private String sendToken;
    private LocalDateTime sendUntil;
    private LocalDateTime nextSendAt;
    private int sendAttempts;
    private String leaseToken;
    private LocalDateTime leaseUntil;
    private LocalDateTime nextRunAt;
    private int attempts;
    private boolean frozen;
    private long maxSubscriptionId;
    private long lastSubscriptionId;
    private String lastError;
}
