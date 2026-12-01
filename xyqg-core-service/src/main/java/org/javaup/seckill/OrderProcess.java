package org.javaup.seckill;

import lombok.Data;
import com.baomidou.mybatisplus.annotation.*;

@Data
@TableName("tb_order_process")
public class OrderProcess {
    @TableId(value="order_id",type=IdType.INPUT)
    private long orderId;
    private long traceId;
    private long userId;
    private long voucherId;
    private String status;
    private String releaseStatus;
    private String reason;
    private long reservedAtMs;
    private long validUntilMs;
    private boolean redisSynced;

    public Reservation reservation() {
        Reservation r = new Reservation();
        r.setOrderId(Long.toString(orderId));
        r.setTraceId(Long.toString(traceId));
        r.setUserId(Long.toString(userId));
        r.setVoucherId(Long.toString(voucherId));
        r.setReservedAtMs(reservedAtMs);
        r.setValidUntilMs(validUntilMs);
        r.setStatus("RESERVED");
        return r;
    }
}
