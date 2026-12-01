package com.jd.platform.hotkey.worker.netty.pusher;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.jd.platform.hotkey.common.model.HotKeyModel;
import com.jd.platform.hotkey.common.model.HotKeyMsg;
import com.jd.platform.hotkey.common.model.MsgBuilder;
import com.jd.platform.hotkey.common.model.typeenum.MessageType;
import com.jd.platform.hotkey.common.rule.KeyRule;
import com.jd.platform.hotkey.common.tool.FastJsonUtils;
import com.jd.platform.hotkey.worker.model.AppInfo;
import com.jd.platform.hotkey.worker.netty.holder.ClientInfoHolder;
import com.jd.platform.hotkey.worker.rule.KeyRuleHolder;
import io.netty.channel.ChannelHandlerContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Bounded snapshots of Worker decisions. Registration, snapshot replay and live
 * broadcasts share one monitor so a replay cannot follow a newer removal.
 * All delivery uses the existing RESPONSE_NEW_KEY frame and TCP listener.
 */
@Component
public class HotKeySnapshotStore {
    private static final class Snapshot {
        final String app,body;
        final long until;
        Snapshot(String app,String body,long until){this.app=app;this.body=body;this.until=until;}
    }
    private final Cache<String,Snapshot> entries;
    private final LongSupplier nanos,millis;
    @Autowired
    public HotKeySnapshotStore(@Value("${snapshot.capacity:10000}") int capacity) {
        this(capacity,System::nanoTime,System::currentTimeMillis);
    }
    HotKeySnapshotStore(int capacity,LongSupplier nanos,LongSupplier millis) {
        if(capacity<1)throw new IllegalArgumentException("snapshot.capacity must be positive");
        this.nanos=nanos;this.millis=millis;
        entries=Caffeine.newBuilder().maximumSize(capacity).ticker(nanos::getAsLong)
                .expireAfter(new Expiry<String,Snapshot>() {
                    public long expireAfterCreate(String key,Snapshot value,long now){return Math.max(0,value.until-now);}
                    public long expireAfterUpdate(String key,Snapshot value,long now,long duration){return Math.max(0,value.until-now);}
                    public long expireAfterRead(String key,Snapshot value,long now,long duration){return duration;}
                }).build();
    }
    private String key(HotKeyModel model){return model.getAppName()+"\u0000"+model.getKey();}
    public synchronized void publish(HotKeyModel model,boolean remove) {
        JSONObject body=JSON.parseObject(FastJsonUtils.convertObjectToJSON(model));
        body.put("remove",remove || model.isRemove());
        long ttl=0;
        if(body.getBooleanValue("remove")) {
            entries.invalidate(key(model));
        }else {
            KeyRule rule=KeyRuleHolder.getRuleByAppAndKey(model);
            long duration=TimeUnit.SECONDS.toMillis(rule==null?60:Math.max(1,rule.getDuration()));
            long age=Math.max(0,millis.getAsLong()-model.getCreateTime());
            ttl=Math.max(0,duration-age);
            if(ttl==0)return;
            entries.put(key(model),new Snapshot(model.getAppName(),body.toJSONString(),
                    nanos.getAsLong()+TimeUnit.MILLISECONDS.toNanos(ttl)));
        }
        body.put("ttlMillis",ttl);
        for(AppInfo app:ClientInfoHolder.apps) {
            if(model.getAppName().equals(app.getAppName())) {
                app.groupPush(MsgBuilder.buildByteBuf(new HotKeyMsg(MessageType.RESPONSE_NEW_KEY,body.toJSONString())));
                break;
            }
        }
    }
    public synchronized void register(String appName,ChannelHandlerContext ctx,Runnable registration) {
        registration.run();
        entries.cleanUp();
        long now=nanos.getAsLong();
        for(Snapshot entry:entries.asMap().values()) {
            if(!appName.equals(entry.app))continue;
            long ttl=TimeUnit.NANOSECONDS.toMillis(entry.until-now);
            if(ttl<=0)continue;
            JSONObject body=JSON.parseObject(entry.body);
            body.put("ttlMillis",ttl);
            ctx.write(MsgBuilder.buildByteBuf(new HotKeyMsg(MessageType.RESPONSE_NEW_KEY,body.toJSONString())));
        }
        ctx.flush();
    }
}
