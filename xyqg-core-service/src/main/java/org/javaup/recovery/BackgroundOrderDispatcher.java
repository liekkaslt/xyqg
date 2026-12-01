package org.javaup.recovery;

import org.javaup.mapper.CoreReplayTaskMapper;
import org.javaup.seckill.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** Foreground admission is unchanged. Background sends share replay limits and respect an operator-owned task. */
@Component("backgroundOrderSender")
public class BackgroundOrderDispatcher implements OrderMessageSender {
    private static final Logger log=LoggerFactory.getLogger(BackgroundOrderDispatcher.class);
    private final OrderMessageSender sender;
    private final CoreReplayTaskMapper tasks;
    private final RecoveryPermit permit;
    public BackgroundOrderDispatcher(@Qualifier("rocketOrderMessageSender") OrderMessageSender sender,CoreReplayTaskMapper tasks,RecoveryPermit permit){this.sender=sender;this.tasks=tasks;this.permit=permit;}
    @Override public String send(Reservation r){
        try {
            if(tasks.managed(Long.parseLong(r.getOrderId()))>0 || !permit.acquire(r.getOrderId()))return "DEFERRED";
            return sender.send(r);
        }catch(Exception e){
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            log.warn("CORE_BACKGROUND_SEND_DEFERRED orderId={} traceId={}",r.getOrderId(),r.getTraceId(),e);return "UNKNOWN";
        }
    }
}
