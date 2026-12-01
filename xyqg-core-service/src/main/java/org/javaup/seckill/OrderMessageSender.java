package org.javaup.seckill;

public interface OrderMessageSender {
    /** Returns only after Broker acknowledgement. An exception means the outcome is unknown. */
    String send(Reservation reservation) throws Exception;
}
