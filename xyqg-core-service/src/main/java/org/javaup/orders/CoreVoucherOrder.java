package org.javaup.orders;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

/** Core orders always retain the ID and trace assigned before MQ delivery. */
@Data
@TableName("tb_voucher_order")
public class CoreVoucherOrder {
    @TableId(value="id",type=IdType.INPUT)
    private Long id;
    private Long userId;
    private Long voucherId;
    private Integer payType;
    private Integer status;
    private Integer reconciliationStatus;
    private LocalDateTime createTime;
    private LocalDateTime payTime;
    private LocalDateTime useTime;
    private LocalDateTime refundTime;
    private LocalDateTime updateTime;
    private Long traceId;
}
