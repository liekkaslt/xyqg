package org.javaup.reconciliation;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("tb_core_reconcile_issue")
public class ReconcileIssue {
    @TableId(type=IdType.AUTO) private Long id;
    private String issueKey;
    private Long voucherId;
    private Long orderId;
    private Long traceId;
    private Long userId;
    private String issueType;
    private String subject;
    private String status;
    private String detail;
    private Integer attempts;
    private String leaseToken;
    private LocalDateTime leaseUntil;
    private LocalDateTime nextAttemptAt;
    private LocalDateTime firstSeenAt;
    private LocalDateTime lastSeenAt;
    private LocalDateTime updatedAt;
}
