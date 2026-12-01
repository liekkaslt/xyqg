package org.javaup.reminder;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName(value="tb_activity_notice",autoResultMap=true)
public class ActivityNotice {
    @TableId(type=IdType.AUTO) private Long id;
    private long userId;
    private long voucherId;
    private long saleVersion;
    @TableField("delivery_sequence") private long sequence;
    private String title;
    private String content;
    @TableField("is_read") private boolean read;
    private LocalDateTime createdAt;
}
