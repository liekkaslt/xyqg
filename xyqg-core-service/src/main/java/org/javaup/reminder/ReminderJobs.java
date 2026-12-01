package org.javaup.reminder;

import org.javaup.mapper.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;

@Component
public class ReminderJobs {
    private static final Logger log=LoggerFactory.getLogger(ReminderJobs.class);
    private final ReminderMapper mapper;
    private final CoreActivityMapper activities;
    private final ReminderTransactions transactions;
    private final ReminderTransport transport;
    private final ReminderProperties props;
    private long cursor;
    private final Set<Long> running=ConcurrentHashMap.newKeySet();
    private final Set<Long> sending=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor senders=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(5),
            r->{var t=new Thread(r,"reminder-send");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(1,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16),
            r->{var t=new Thread(r,"reminder-batch");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    public ReminderJobs(ReminderMapper mapper,CoreActivityMapper activities,ReminderTransactions transactions,ReminderTransport transport,ReminderProperties props) {
        this.mapper=mapper;this.activities=activities;this.transactions=transactions;this.transport=transport;this.props=props;
    }
    @Scheduled(initialDelay=500,fixedDelay=1000)
    public void plans() {
        try {
            Set<Long> ids=new LinkedHashSet<>(mapper.unsyncedPlans(10));
            var old=activities.ids(cursor,5);if(old.isEmpty())cursor=0;else cursor=old.get(old.size()-1);ids.addAll(old);
            for(long id:ids)try{transactions.syncPlan(id);}catch(RuntimeException e){
                mapper.retryPlan(id,shorten(e));log.debug("SALE_PLAN_SYNC_RETRY voucherId={}: {}",id,e.getMessage());
            }
        }catch(RuntimeException e){log.debug("Reminder plan sync waiting for dependencies: {}",e.getMessage());}
    }
    @Scheduled(initialDelay=2000,fixedDelay=1000)
    public void send() {
        try {
            for(long id:mapper.sendable(props.getSendWindowSeconds(),5)) {
                if(!sending.add(id))continue;
                try{senders.execute(()->sendOne(id));}catch(RejectedExecutionException full){sending.remove(id);break;}
            }
        }catch(RuntimeException e){log.debug("REMINDER_SEND_RETRY: {}",e.getMessage());}
    }
    private void sendOne(long id) {
        String token=UUID.randomUUID().toString();
        try {
            if(mapper.claimSend(id,token,props.getLeaseSeconds())!=1)return;
            var task=mapper.selectById(id);
            try {if(transport.send(task))mapper.sent(id,token);else mapper.retrySend(id,token,5,"等待可投递时间窗口");}
            catch(Exception e){if(e instanceof InterruptedException)Thread.currentThread().interrupt();mapper.retrySend(id,token,Math.min(60,1<<Math.min(6,task.getSendAttempts())),shorten(e));}
        }catch(RuntimeException e){log.debug("REMINDER_SEND_RETRY taskId={}: {}",id,e.getMessage());}
        finally{sending.remove(id);}
    }
    @Scheduled(initialDelay=2500,fixedDelay=1000)
    public void recover() {
        try {
            for(long id:mapper.runnable(5)) {
                if(!running.add(id))continue;
                try { workers.execute(()->run(id)); }
                catch(RejectedExecutionException full){running.remove(id);break;} // Durable task remains available.
            }
        }catch(RuntimeException e){log.debug("REMINDER_SCAN_RETRY: {}",e.getMessage());}
    }
    private void run(long id) {
        String token=UUID.randomUUID().toString();
        try { if(mapper.claimRun(id,token,props.getLeaseSeconds())==1)transactions.batch(id,token); }
        catch(RuntimeException e){
            try{mapper.retryRun(id,token,shorten(e));}catch(RuntimeException ignored){}
            log.warn("REMINDER_BATCH_RETRY taskId={}: {}",id,e.getMessage());
        }finally{running.remove(id);}
    }
    private static String shorten(Exception e){String s=e.getMessage();return s==null?e.getClass().getSimpleName():s.substring(0,Math.min(500,s.length()));}
    @PreDestroy public void close(){workers.shutdownNow();senders.shutdownNow();}
}
