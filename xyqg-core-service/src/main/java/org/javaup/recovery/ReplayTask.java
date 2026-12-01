package org.javaup.recovery;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("tb_core_replay_task")
public class ReplayTask {
    @TableId(type=IdType.AUTO) private Long id;
    private Long failureId;
    private Long orderId;
    private String taskKey;
    private String status;
    private boolean paused;
    private int attempts;
    private String leaseToken;
    private LocalDateTime leaseUntil;
    private LocalDateTime nextRunAt;
    private String deliveryStatus;
    private String messageId;
    private String result;
    private Long createdBy;
    private Long lastOperator;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
