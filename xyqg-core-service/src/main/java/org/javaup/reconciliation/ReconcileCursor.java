package org.javaup.reconciliation;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("tb_core_reconcile_cursor")
public class ReconcileCursor {
    @TableId(type=IdType.INPUT) private String scanKey;
    private String resourceKey;
    private Long lastId;
    private Long lastUserId;
    private String redisCursor;
    private String pendingTraces;
    private String pendingNextCursor;
    private Long completedCycles;
    private String leaseToken;
    private LocalDateTime leaseUntil;
    private LocalDateTime updatedAt;
    private String lastError;
}
