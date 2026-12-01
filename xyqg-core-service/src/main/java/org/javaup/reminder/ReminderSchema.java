package org.javaup.reminder;

import org.javaup.database.CorePhysicalDatabase;
import java.util.List;

/** Restartable bootstrap; a completed migration never replaces lost notice history with empty tables. */
public final class ReminderSchema {
    private final CorePhysicalDatabase db;
    public ReminderSchema(CorePhysicalDatabase db) { this.db=db; }
    public void prepare(boolean validateOnly) {
        var names=List.of("tb_activity_subscription","tb_activity_reminder_task","tb_activity_notice","tb_notice_user_cursor");
        db.locked(()->{
            boolean ready=db.exists("tb_core_schema_revision") && "READY".equals(db.mapper().reminderRevision());
            if(validateOnly || ready) {
                for(String name:names)if(!db.exists(name))throw new IllegalStateException("提醒历史表缺失，拒绝创建空表: "+name);
                if(!db.columnExists("tb_seckill_voucher","sale_version") || !ready)
                    throw new IllegalStateException("提醒增量迁移尚未完成");
            } else {
                db.mapper().createRevision(db.isMysql());db.mapper().beginReminderRevision();
                if(!db.columnExists("tb_seckill_voucher","sale_version"))db.mapper().addSaleVersion();
                db.mapper().createSubscription(db.isMysql());db.mapper().createReminderTask(db.isMysql());db.mapper().createNoticeCursor(db.isMysql());db.mapper().createNotice(db.isMysql());
                db.mapper().verifyReminders();db.mapper().finishReminderRevision();
            }
            db.mapper().verifyReminders();
            if(db.isMysql())for(String name:names)if(!"InnoDB".equalsIgnoreCase(db.engine(name)))
                throw new IllegalStateException("提醒表必须使用 InnoDB: "+name);
            return null;
        });
    }
}
