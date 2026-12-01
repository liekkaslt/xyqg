package com.jd.platform.hotkey.worker.netty.pusher;

import com.jd.platform.hotkey.common.model.HotKeyModel;
import org.springframework.stereotype.Component;
import javax.annotation.Resource;

/** JD HotKey TCP delivery with bounded bootstrap snapshots; detection is unchanged. */
@Component
public class AppServerPusher implements IPusher {
    @Resource private HotKeySnapshotStore snapshots;
    @Override public void push(HotKeyModel model){snapshots.publish(model,false);}
    @Override public void remove(HotKeyModel model){snapshots.publish(model,true);}
}
