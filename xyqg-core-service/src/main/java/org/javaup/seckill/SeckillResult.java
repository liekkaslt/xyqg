package org.javaup.seckill;

public record SeckillResult(String orderId, String voucherId, String status,
                            String deliveryStatus, String reason) {
    public static SeckillResult pending(Reservation r, String delivery) {
        return new SeckillResult(r.getOrderId(), r.getVoucherId(), "PROCESSING", delivery, null);
    }

    public static SeckillResult from(OrderProcess p) {
        return new SeckillResult(Long.toString(p.getOrderId()), Long.toString(p.getVoucherId()),
                "PENDING".equals(p.getStatus()) ? "PROCESSING" : p.getStatus(), null, p.getReason());
    }
}
