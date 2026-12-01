package org.javaup.recovery;

import org.javaup.database.CorePhysicalDatabase;
import java.util.List;

public final class RecoverySchema {
    private final CorePhysicalDatabase db;
    public RecoverySchema(CorePhysicalDatabase db){this.db=db;}
    public void prepare(boolean validateOnly) {
        db.locked(()->{
            var names=List.of("tb_core_message_failure","tb_core_replay_task");
            boolean ready=db.exists("tb_core_schema_revision") && "READY".equals(db.mapper().recoveryRevision());
            if(validateOnly || ready) {
                if(!ready)throw new IllegalStateException("恢复任务增量迁移尚未完成");
                for(String name:names)if(!db.exists(name))throw new IllegalStateException("恢复历史表缺失，拒绝创建空表: "+name);
            }else{
                db.mapper().createRevision(db.isMysql());db.mapper().beginRecoveryRevision();
                db.mapper().createMessageFailure(db.isMysql());db.mapper().createReplayTask(db.isMysql());
                db.mapper().verifyRecovery();db.mapper().finishRecoveryRevision();
            }
            db.mapper().verifyRecovery();
            if(db.isMysql())for(String name:names)if(!"InnoDB".equalsIgnoreCase(db.engine(name)))throw new IllegalStateException("恢复表必须为 InnoDB: "+name);
            return null;
        });
    }
}
