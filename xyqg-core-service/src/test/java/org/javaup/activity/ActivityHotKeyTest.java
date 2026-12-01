package org.javaup.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

class ActivityHotKeyTest {
    private static String read(InputStream input)throws Exception {
        StringBuilder frame=new StringBuilder();
        while(true){int c=input.read();if(c<0)throw new EOFException();frame.append((char)c);
            if(frame.toString().endsWith(JdHotKeyDetector.DELIMITER))return frame.substring(0,frame.length()-JdHotKeyDetector.DELIMITER.length());}
    }
    private static void await(BooleanSupplier condition)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(!condition.getAsBoolean() && System.nanoTime()<until)Thread.sleep(10);
        assertTrue(condition.getAsBoolean());
    }
    @Test @Timeout(12)
    void batchesVisitsAndAcceptsOnlyWorkerHotnessNotifications()throws Exception {
        ObjectMapper json=new ObjectMapper();
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            ActivityCacheProperties props=new ActivityCacheProperties();props.getHotkey().setWorkers(List.of("127.0.0.1:"+server.getLocalPort()));
            JdHotKeyDetector detector=new JdHotKeyDetector(props,new SimpleMeterRegistry());
            ExecutorService peer=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r);t.setDaemon(true);return t;});
            CountDownLatch connected=new CountDownLatch(1),remove=new CountDownLatch(1);
            Future<Integer> exchange=peer.submit(()->{
                try(Socket socket=server.accept()){
                    socket.setSoTimeout(5000);var input=socket.getInputStream();var output=socket.getOutputStream();
                    var hello=json.readTree(read(input));assertEquals("APP_NAME",hello.path("messageType").asText());
                    assertEquals("xyqg-core",hello.path("body").asText());connected.countDown();
                    int count=0;
                    while(count<25){var packet=json.readTree(read(input));if(!"REQUEST_NEW_KEY".equals(packet.path("messageType").asText()))continue;
                        for(var item:json.readTree(packet.path("body").asText()))if("activity:42".equals(item.path("key").asText()))count+=item.path("count").asInt();}
                    output.write((json.writeValueAsString(Map.of("messageType","RESPONSE_NEW_KEY","body",json.writeValueAsString(Map.of("key","activity:42","remove",false))))+JdHotKeyDetector.DELIMITER).getBytes(StandardCharsets.UTF_8));output.flush();
                    assertTrue(remove.await(4,TimeUnit.SECONDS));
                    output.write((json.writeValueAsString(Map.of("messageType","RESPONSE_NEW_KEY","body",json.writeValueAsString(Map.of("key","activity:42","remove",true))))+JdHotKeyDetector.DELIMITER).getBytes(StandardCharsets.UTF_8));output.flush();
                    return count;
                }
            });
            try {
                detector.start();assertTrue(connected.await(4,TimeUnit.SECONDS));assertFalse(detector.isHot(42));
                for(int i=0;i<25;i++)detector.recordAndIsHot(42);
                await(()->detector.isHot(42));remove.countDown();await(()->!detector.isHot(42));
                assertEquals(25,exchange.get(4,TimeUnit.SECONDS));
            }finally{detector.close();peer.shutdownNow();}
        }
    }
    private static void push(OutputStream output,ObjectMapper json,long id,long ttl)throws Exception {
        output.write((json.writeValueAsString(Map.of("messageType","RESPONSE_NEW_KEY","body",
                json.writeValueAsString(Map.of("key","activity:"+id,"remove",false,"ttlMillis",ttl))))
                +JdHotKeyDetector.DELIMITER).getBytes(StandardCharsets.UTF_8));output.flush();
    }
    @Test @Timeout(12)
    void startupAndReconnectConsumeSnapshotsWithoutResettingTheirTtl()throws Exception {
        ObjectMapper json=new ObjectMapper();
        try(ServerSocket server=new ServerSocket(0,2,InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(6000);ActivityCacheProperties props=new ActivityCacheProperties();
            props.getHotkey().setWorkers(List.of("127.0.0.1:"+server.getLocalPort()));
            JdHotKeyDetector detector=new JdHotKeyDetector(props,new SimpleMeterRegistry());
            ExecutorService peer=Executors.newSingleThreadExecutor();
            CountDownLatch firstReceived=new CountDownLatch(1),secondSent=new CountDownLatch(1);
            Future<?> exchange=peer.submit(()->{
                try {
                    try(Socket first=server.accept()) {
                        first.setSoTimeout(4000);assertEquals("APP_NAME",json.readTree(read(first.getInputStream())).path("messageType").asText());
                        push(first.getOutputStream(),json,42,10000);assertTrue(firstReceived.await(3,TimeUnit.SECONDS));
                    }
                    try(Socket second=server.accept()) {
                        second.setSoTimeout(4000);assertEquals("APP_NAME",json.readTree(read(second.getInputStream())).path("messageType").asText());
                        push(second.getOutputStream(),json,43,750);push(second.getOutputStream(),json,44,0);secondSent.countDown();
                        firstReceived.await(500,TimeUnit.MILLISECONDS);
                    }
                }catch(Exception e){throw new RuntimeException(e);}
            });
            try {
                detector.start();await(()->detector.isHot(42));firstReceived.countDown();
                assertTrue(secondSent.await(5,TimeUnit.SECONDS));await(()->detector.isHot(43));
                assertFalse(detector.isHot(44));await(()->!detector.isHot(43));
                assertTrue(detector.isHot(42));exchange.get(3,TimeUnit.SECONDS);
            }finally{firstReceived.countDown();detector.close();peer.shutdownNow();}
        }
    }

}
