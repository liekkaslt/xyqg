package com.jd.platform.hotkey.worker.netty.pusher;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.jd.platform.hotkey.common.model.HotKeyModel;
import com.jd.platform.hotkey.common.rule.KeyRule;
import com.jd.platform.hotkey.worker.model.AppInfo;
import com.jd.platform.hotkey.worker.netty.holder.ClientInfoHolder;
import com.jd.platform.hotkey.worker.rule.KeyRuleHolder;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.CharsetUtil;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class HotKeySnapshotStoreTest {
    static final String APP="snapshot-test";
    AtomicLong nanos=new AtomicLong(1000000),millis=new AtomicLong(1700000000000L);
    HotKeySnapshotStore snapshots;
    List<EmbeddedChannel> channels=new ArrayList<>();
    @BeforeEach void setup(){
        ClientInfoHolder.apps.clear();
        KeyRuleHolder.put(APP,Collections.singletonList(new KeyRule("activity:",true,2,20,2)));
        snapshots=new HotKeySnapshotStore(100,nanos::get,millis::get);
    }
    @AfterEach void close(){for(EmbeddedChannel channel:channels)channel.finishAndReleaseAll();ClientInfoHolder.apps.clear();}
    HotKeyModel model(String key){
        HotKeyModel model=new HotKeyModel();model.setAppName(APP);model.setKey(key);model.setCreateTime(millis.get());model.setCount(30);return model;
    }
    EmbeddedChannel channel(){
        EmbeddedChannel channel=new EmbeddedChannel(DefaultChannelId.newInstance(),new ChannelInboundHandlerAdapter());
        channels.add(channel);return channel;
    }
    Runnable registration(String app,EmbeddedChannel channel){return ()->{
        AppInfo found=null;for(AppInfo item:ClientInfoHolder.apps)if(app.equals(item.getAppName()))found=item;
        if(found==null){found=new AppInfo(app);ClientInfoHolder.apps.add(found);}
        found.add(channel.pipeline().firstContext());
    };}
    void register(String app,EmbeddedChannel channel){snapshots.register(app,channel.pipeline().firstContext(),registration(app,channel));}
    JSONObject read(EmbeddedChannel channel){
        channel.runPendingTasks();ByteBuf buffer=channel.readOutbound();if(buffer==null)return null;
        String frame=buffer.toString(CharsetUtil.UTF_8);buffer.release();
        assertTrue(frame.endsWith("$(* *)$"));
        return JSON.parseObject(JSON.parseObject(frame.substring(0,frame.length()-7)).getString("body"));
    }
    void advance(long ms){millis.addAndGet(ms);nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));}
    @Test void newClientReceivesPreviouslyDetectedHotKeysWithoutNewReports(){
        snapshots.publish(model("activity:42"),false);
        EmbeddedChannel client=channel();register(APP,client);
        JSONObject body=read(client);assertNotNull(body);assertEquals("activity:42",body.getString("key"));
        assertEquals(2000,body.getLongValue("ttlMillis"));assertFalse(body.getBooleanValue("remove"));
    }
    @Test void replayUsesRemainingLifetimeAndNeverReplaysExpiredDecisions(){
        snapshots.publish(model("activity:42"),false);advance(1500);
        EmbeddedChannel reconnect=channel();register(APP,reconnect);assertEquals(500,read(reconnect).getLongValue("ttlMillis"));
        advance(600);EmbeddedChannel late=channel();register(APP,late);assertNull(read(late));
    }
    @Test void removedKeysAreNotResurrectedOnReconnect(){
        HotKeyModel key=model("activity:42");snapshots.publish(key,false);snapshots.publish(key,true);
        EmbeddedChannel reconnect=channel();register(APP,reconnect);assertNull(read(reconnect));
    }
    @Test void snapshotsAreScopedToTheRegisteredApplication(){
        snapshots.publish(model("activity:42"),false);EmbeddedChannel other=channel();register("different-app",other);assertNull(read(other));
    }
    @Test @Timeout(8) void concurrentRemovalIsDeliveredAfterTheSnapshot()throws Exception {
        HotKeyModel key=model("activity:42");snapshots.publish(key,false);EmbeddedChannel client=channel();
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Future<?> bootstrap=pool.submit(()->snapshots.register(APP,client.pipeline().firstContext(),()->{
                registration(APP,client).run();entered.countDown();
                try{assertTrue(release.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}
            }));
            assertTrue(entered.await(2,TimeUnit.SECONDS));Future<?> removal=pool.submit(()->snapshots.publish(key,true));
            release.countDown();bootstrap.get(3,TimeUnit.SECONDS);removal.get(3,TimeUnit.SECONDS);
            assertFalse(read(client).getBooleanValue("remove"));assertTrue(read(client).getBooleanValue("remove"));
            assertNull(read(client));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void snapshotStorageIsBounded(){
        snapshots=new HotKeySnapshotStore(2,nanos::get,millis::get);
        for(int i=0;i<20;i++)snapshots.publish(model("activity:"+i),false);
        EmbeddedChannel client=channel();register(APP,client);int count=0;while(read(client)!=null)count++;
        assertTrue(count<=2);
    }
}
