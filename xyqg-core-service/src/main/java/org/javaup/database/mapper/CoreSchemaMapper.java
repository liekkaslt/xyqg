package org.javaup.database.mapper;

import org.apache.ibatis.annotations.Param;
import org.javaup.database.*;
import org.javaup.orders.CoreVoucherOrder;
import java.util.List;

/** Private bootstrap factory only; deliberately outside the application's logical @MapperScan. */
public interface CoreSchemaMapper {
    String recoveryRevision();
    int beginRecoveryRevision();
    int finishRecoveryRevision();
    void createMessageFailure(@Param("mysql") boolean mysql);
    void createReplayTask(@Param("mysql") boolean mysql);
    List<Long> verifyRecovery();
    long columnExists(@Param("schema") String schema,@Param("table") String table,@Param("column") String column);
    void createRevision(@Param("mysql") boolean mysql);
    String reminderRevision();
    int beginReminderRevision();
    int finishReminderRevision();
    void addSaleVersion();
    void createSubscription(@Param("mysql") boolean mysql);
    void createReminderTask(@Param("mysql") boolean mysql);
    void createNotice(@Param("mysql") boolean mysql);
    void createNoticeCursor(@Param("mysql") boolean mysql);
    List<Long> verifyReminders();
    List<Long> verifyProcess();
    List<Integer> verifyStock();
    List<Long> verifyVersion();
    List<Long> verifyCacheTask();
    List<CoreVoucherOrder> verifyOrder(@Param("table") SqlTableName table);
    List<EngineInfo> coreEngines(@Param("schema") String schema);
    long exists(@Param("schema") String schema,@Param("table") String table);
    String engine(@Param("schema") String schema,@Param("table") String table);
    Integer acquireLock(@Param("name") String name);
    Integer releaseLock(@Param("name") String name);
    void createCatalog(@Param("mysql") boolean mysql);
    void createCheckpoint(@Param("mysql") boolean mysql);
    void createOrderTable(@Param("table") SqlTableName table,@Param("mysql") boolean mysql);
    void createIndexTable(@Param("table") SqlTableName table,@Param("mysql") boolean mysql);
    int insertCheckpoint();
    void archiveOriginal();
    SchemaCheckpoint checkpoint();
    long invalidLegacyIds();
    List<CoreVoucherOrder> legacyPage(@Param("after") long after);
    int advanceCheckpoint(@Param("last") long last,@Param("count") int count);
    long legacyCount();
    int finishCheckpoint();
    int insertOrder(@Param("table") SqlTableName table,@Param("row") CoreVoucherOrder row);
    CoreVoucherOrder findOrder(@Param("table") SqlTableName table,@Param("id") long id);
    int insertIndex(@Param("table") SqlTableName table,@Param("row") CoreVoucherOrder row);
    UserOrderIndexRow findIndex(@Param("table") SqlTableName table,@Param("userId") long userId,@Param("orderId") long orderId);
    List<String> months();
    long registered(@Param("month") String month);
    int registerMonth(@Param("month") String month);
    void createReconcileIssue(@Param("mysql") boolean mysql);
    void createReconcileCursor(@Param("mysql") boolean mysql);
    List<Long> verifyReconcileIssue();
    List<String> verifyReconcileCursor();
    List<CoreVoucherOrder> orderPage(@Param("table") SqlTableName table,@Param("after") long after,@Param("limit") int limit);
    List<UserOrderIndexRow> indexPage(@Param("table") SqlTableName table,@Param("user") long user,
                                    @Param("order") long order,@Param("limit") int limit);
}
