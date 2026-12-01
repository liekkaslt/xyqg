package org.javaup.reminder;

import com.github.benmanes.caffeine.cache.*;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.javaup.utils.RedisConstants;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Online hints are bounded and disposable. The inbox is authoritative and is queried after reconnect. */
@Component
public class NoticeHub {
    private final StringRedisTemplate redis;
    private final ReminderProperties props;
    private final MeterRegistry metrics;
    private final Map<String,Connection> all=new ConcurrentHashMap<>();
    private final Map<Long,Set<Connection>> users=new ConcurrentHashMap<>();
    private final Object registration=new Object();
    private final ThreadPoolExecutor writers;
    private final ThreadPoolExecutor closers;
    private final Cache<String,String> authenticated=Caffeine.newBuilder().maximumSize(10000).expireAfterWrite(10,TimeUnit.SECONDS).build();
    private volatile long redisUnavailableUntil;
    private volatile boolean stopping;
    private static final class Connection {
        final String id=UUID.randomUUID().toString(),token;
        final long user;
        final SseEmitter emitter=new SseEmitter(300000L);
        final AtomicBoolean closed=new AtomicBoolean(),queued=new AtomicBoolean(),dirty=new AtomicBoolean(),ready=new AtomicBoolean(true);
        boolean writing,finished,closeQueued,detached; // Guarded by this connection; no emitter call holds this monitor.
        FutureTask<Void> task;
        Thread writer;
        volatile String eventId="";
        volatile long writingAt;
        Connection(long user,String token){this.user=user;this.token=token;}
    }
    public NoticeHub(StringRedisTemplate redis,ReminderProperties props,MeterRegistry metrics) {
        this.redis=redis;this.props=props;this.metrics=metrics;
        writers=new ThreadPoolExecutor(2,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(props.getMaxConnections()),r->{var t=new Thread(r,"notice-sse");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
        closers=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(props.getMaxConnections()),r->{var t=new Thread(r,"notice-sse-close");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    }
    public SseEmitter open(long user,String token) {
        if(token==null || token.isBlank() || token.length()>512)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var c=new Connection(user,token);
        synchronized(registration) {
            if(stopping)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"在线提示正在停止");
            if(all.size()>=props.getMaxConnections() || users.getOrDefault(user,Set.of()).size()>=props.getConnectionsPerUser())
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"在线提示连接已满，请使用消息列表");
            all.put(c.id,c);users.computeIfAbsent(user,key->ConcurrentHashMap.newKeySet()).add(c);
        }
        c.emitter.onCompletion(()->close(c,false));c.emitter.onTimeout(()->close(c,true));c.emitter.onError(error->close(c,false));
        metrics.counter("reminder.sse","result","opened").increment();enqueue(c);return c.emitter;
    }
    public void changed(List<Long> ids,String eventId) {
        for(long user:ids)for(var c:users.getOrDefault(user,Set.of())) {
            c.eventId=eventId;c.dirty.set(true);enqueue(c);
        }
    }
    private void enqueue(Connection c) {
        if(c.closed.get() || !c.queued.compareAndSet(false,true))return;
        var task=new FutureTask<Void>(()->{write(c);return null;});
        synchronized(c) {
            if(c.closed.get()){c.queued.set(false);return;}
            c.task=task;
        }
        try {writers.execute(task);}
        catch(RejectedExecutionException e){task.cancel(false);c.queued.set(false);close(c,true);}
    }
    private boolean authorized(Connection c) {
        if(System.currentTimeMillis()<redisUnavailableUntil)return false;
        try {
            String id=authenticated.get(c.token,key->{Object value=redis.opsForHash().get(RedisConstants.LOGIN_USER_KEY+key,"id");return value==null?"":value.toString();});
            return Long.toString(c.user).equals(id);
        }catch(RuntimeException e){redisUnavailableUntil=System.currentTimeMillis()+2000;return false;}
    }
    private void write(Connection c) {
        boolean started;
        synchronized(c) {
            started=!c.closed.get();
            if(started){c.writing=true;c.writer=Thread.currentThread();c.writingAt=System.nanoTime();}
        }
        try {
            if(!started)return;
            if(c.closed.get() || !authorized(c)){close(c,true);return;}
            if(c.ready.getAndSet(false))c.emitter.send(SseEmitter.event().name("ready").data(Map.of("connected",true)));
            if(c.dirty.getAndSet(false))c.emitter.send(SseEmitter.event().name("notice-changed").data(Map.of("eventId",c.eventId)));
            else c.emitter.send(SseEmitter.event().comment("heartbeat"));
        }catch(Exception disconnected){close(c,true);}
        finally {
            synchronized(c){c.writing=false;c.writer=null;c.writingAt=0;c.task=null;}
            c.queued.set(false);detachFinished(c);
            if(c.dirty.get() && !c.closed.get())enqueue(c);
        }
    }
    @Scheduled(initialDelay=15000,fixedDelay=15000)
    public void heartbeat(){all.values().forEach(this::enqueue);}
    @Scheduled(initialDelay=5000,fixedDelay=5000)
    public void slowConnections(){
        long now=System.nanoTime();
        for(var c:all.values()) {
            if(c.closed.get())requestCompletion(c); // Retry a rejected close without allocating an unbounded queue.
            else if(c.writingAt!=0 && now-c.writingAt>TimeUnit.SECONDS.toNanos(10))close(c,true);
        }
    }
    private void close(Connection c,boolean complete) {
        FutureTask<Void> task;boolean interrupt;
        synchronized(c) {
            c.closed.set(true);c.dirty.set(false);
            if(!complete)c.finished=true;
            task=c.task;interrupt=c.writer!=Thread.currentThread();
        }
        // FutureTask cancellation cannot interrupt a different task after this worker thread has been reused.
        if(task!=null)task.cancel(interrupt);
        if(complete)requestCompletion(c);
        detachFinished(c);
    }
    private void requestCompletion(Connection c) {
        synchronized(c){if(c.finished || c.closeQueued)return;c.closeQueued=true;}
        try {closers.execute(()->{
            // Spring complete() may wait for a blocked send(). Keep it off scheduler, request and shutdown threads.
            try {c.emitter.complete();}catch(RuntimeException ignored){}
            finally {synchronized(c){c.finished=true;}detachFinished(c);}
        });}
        catch(RejectedExecutionException full){
            synchronized(c){c.closeQueued=false;}
            metrics.counter("reminder.sse","result","close-deferred").increment();
        }
    }
    private void detachFinished(Connection c) {
        synchronized(c) {
            // A cancelled Future may still be inside network I/O. Retain its admission slot until the writer exits.
            if(!c.closed.get() || !c.finished || c.writing || c.detached)return;
            c.detached=true;
        }
        synchronized(registration){all.remove(c.id);var set=users.get(c.user);if(set!=null){set.remove(c);if(set.isEmpty())users.remove(c.user,set);}}
    }
    public int connections(){return all.size();}
    @PreDestroy public void stop(){
        synchronized(registration){stopping=true;}
        all.values().forEach(c->close(c,true));writers.shutdownNow();closers.shutdown();authenticated.invalidateAll();
    }
}
