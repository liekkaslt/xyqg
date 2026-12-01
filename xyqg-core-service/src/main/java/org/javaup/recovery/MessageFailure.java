package org.javaup.recovery;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("tb_core_message_failure")
public class MessageFailure {
    @TableId(type=IdType.AUTO) private Long id;
    private String failureKey;
    private Long orderId;
    private Long traceId;
    private Long userId;
    private Long voucherId;
    private String sourceTopic;
    private String sourceGroup;
    private String messageId;
    private String payload;
    private String payloadHash;
    private boolean malformed;
    private boolean payloadConflict;
    private boolean inDlq;
    private String lastError;
    private int observations;
    private LocalDateTime firstSeenAt;
    private LocalDateTime lastSeenAt;
}
