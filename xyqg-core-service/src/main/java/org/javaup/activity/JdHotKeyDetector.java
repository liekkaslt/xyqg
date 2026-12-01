package org.javaup.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Managed client for JD HotKey's APP_NAME / REQUEST_NEW_KEY / RESPONSE_NEW_KEY protocol.
 * Batches counters; only the Worker can mark a key hot. No synchronous network on a cache hit.
 * Wire format reference: ck-jesse/l2cache commit 6beaa402 (JD HotKey distribution).
 * Unlike ClientStarter's unowned static executors, every socket and thread here has a close path.
 */
@Component
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class JdHotKeyDetector implements HotKeyDetector {
    static final String DELIMITER="$(* *)$";
    private static final String KEY_PREFIX="activity:";
    private final ActivityCacheProperties.Hotkey props;
    private final MeterRegistry metrics;
    private final ObjectMapper json=new ObjectMapper();
    private final Cache<Long,Long> hot;
    private final Cache<Long,AtomicInteger> counts;
    private final List<Worker> workers=new ArrayList<>();
    private final ScheduledExecutorService reporter=Executors.newSingleThreadScheduledExecutor(r->daemon(r,"hotkey-reporter"));
    private final ExecutorService readers=Executors.newCachedThreadPool(r->daemon(r,"hotkey-reader"));
    private volatile boolean stopped;
    public JdHotKeyDetector(ActivityCacheProperties properties,MeterRegistry metrics) {
        props=properties.getHotkey();this.metrics=metrics;
        hot=Caffeine.newBuilder().maximumSize(props.getMaxTrackedKeys()).expireAfterWrite(Duration.ofMillis(props.getHotTtlMillis())).build();
        counts=Caffeine.newBuilder().maximumSize(props.getMaxTrackedKeys()).expireAfterAccess(Duration.ofSeconds(5)).build();
        props.getWorkers().stream().distinct().sorted().forEach(address->workers.add(new Worker(address)));
    }
    private static Thread daemon(Runnable r,String name){Thread t=new Thread(r,name);t.setDaemon(true);return t;}
    @PostConstruct public void start() {
        if(!props.isEnabled())return;
        for(Worker worker:workers)readers.execute(worker::readLoop);
        reporter.scheduleWithFixedDelay(this::report,200,200,TimeUnit.MILLISECONDS);
    }
    @Override public boolean recordAndIsHot(long id) {
        if(props.isEnabled()) {
            AtomicInteger counter=counts.get(id,key->new AtomicInteger());
            counter.updateAndGet(value->Math.min(1000000,value+1));
        }
        return isHot(id);
    }
    @Override public boolean isHot(long id){
        Long until=hot.getIfPresent(id);
        if(until!=null && until-System.nanoTime()>0)return true;
        if(until!=null)hot.asMap().remove(id,until);return false;
    }
    private void report() {
        if(stopped || workers.isEmpty())return;
        try {
            List<List<Map<String,Object>>> batches=new ArrayList<>();
            workers.forEach(w->batches.add(new ArrayList<>()));
            counts.asMap().forEach((id,counter)->{
                int n=counter.getAndSet(0);if(n==0)return;
                String key=KEY_PREFIX+id;
                batches.get(Math.floorMod(key.hashCode(),workers.size())).add(Map.of(
                        "id",UUID.randomUUID().toString(),"key",key,"count",n,"createTime",System.currentTimeMillis(),
                        "appName",props.getAppName(),"keyType","REDIS_KEY","remove",false));
            });
            for(int i=0;i<workers.size();i++) {
                List<Map<String,Object>> batch=batches.get(i);Worker worker=workers.get(i);
                for(int from=0;from<batch.size();from+=500)
                    worker.send("REQUEST_NEW_KEY",json.writeValueAsString(batch.subList(from,Math.min(from+500,batch.size()))));
                if(batch.isEmpty())worker.send("PING","ping");
            }
        }catch(Exception e){metrics.counter("activity.hotkey.report","result","error").increment();}
    }
    private void receive(String frame) throws IOException {
        JsonNode message=json.readTree(frame);
        if(!"RESPONSE_NEW_KEY".equals(message.path("messageType").asText()))return;
        JsonNode model=json.readTree(message.path("body").asText());
        String key=model.path("key").asText();
        if(!key.startsWith(KEY_PREFIX))return;
        try {
            long id=Long.parseLong(key.substring(KEY_PREFIX.length()));
            if(model.path("remove").asBoolean())hot.invalidate(id);
            else {
                long ttl=Math.min(props.getHotTtlMillis(),model.path("ttlMillis").asLong(props.getHotTtlMillis()));
                if(ttl<=0){hot.invalidate(id);return;}
                hot.put(id,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ttl));
                metrics.counter("activity.hotkey.notifications").increment();
            }
        }catch(NumberFormatException ignored){}
    }
    private class Worker {
        final String host;final int port;volatile Socket socket;
        Worker(String address){int split=address.lastIndexOf(':');host=address.substring(0,split);port=Integer.parseInt(address.substring(split+1));}
        void readLoop() {
            byte[] delimiter=DELIMITER.getBytes(StandardCharsets.UTF_8);
            while(!stopped) {
                try(Socket connection=new Socket()) {
                    connection.connect(new InetSocketAddress(host,port),1000);
                    connection.setSoTimeout(1000);connection.setTcpNoDelay(true);socket=connection;
                    send("APP_NAME",props.getAppName());
                    ByteArrayOutputStream frame=new ByteArrayOutputStream();int matched=0;
                    BufferedInputStream input=new BufferedInputStream(connection.getInputStream());
                    while(!stopped) {
                        int b;
                        try{b=input.read();}catch(SocketTimeoutException e){continue;}
                        if(b<0)break;
                        frame.write(b);
                        matched=b==(delimiter[matched]&255)?matched+1:(b==(delimiter[0]&255)?1:0);
                        if(matched==delimiter.length) {
                            byte[] bytes=frame.toByteArray();
                            try{receive(new String(bytes,0,bytes.length-delimiter.length,StandardCharsets.UTF_8));}
                            catch(IOException ignored){metrics.counter("activity.hotkey.invalid_frames").increment();}
                            frame.reset();matched=0;
                        }
                        if(frame.size()>2*1024*1024)throw new IOException("HotKey frame exceeds 2 MiB");
                    }
                }catch(IOException e){metrics.counter("activity.hotkey.connections","result","retry").increment();}
                finally{socket=null;}
                if(!stopped)try{Thread.sleep(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
            }
        }
        synchronized void send(String type,String body)throws IOException {
            Socket current=socket;if(current==null || current.isClosed())return;
            String frame=json.writeValueAsString(Map.of("magicNumber",0,"appName",props.getAppName(),"messageType",type,"body",body))+DELIMITER;
            current.getOutputStream().write(frame.getBytes(StandardCharsets.UTF_8));current.getOutputStream().flush();
        }
        void close(){Socket current=socket;if(current!=null)try{current.close();}catch(IOException ignored){}}
    }
    @PreDestroy public void close(){stopped=true;workers.forEach(Worker::close);reporter.shutdownNow();readers.shutdownNow();}
}
