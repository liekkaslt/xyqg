package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lombok.Data;
import org.apache.ibatis.annotations.Param;
import org.javaup.reconciliation.*;

public interface CoreReconciliationMapper extends BaseMapper<ReconcileIssue> {
    int observe(@Param("row") ReconcileIssue row);
    int claimIssue(@Param("id") long id,@Param("token") String token,@Param("seconds") int seconds);
    int finishIssue(@Param("id") long id,@Param("token") String token,@Param("status") String status,
                    @Param("detail") String detail,@Param("seconds") int seconds);
    int ensureCursor(@Param("key") String key);
    int claimCursor(@Param("key") String key,@Param("token") String token,@Param("seconds") int seconds);
    int saveCursor(@Param("row") ReconcileCursor row);
    int releaseCursor(@Param("key") String key,@Param("token") String token);
    StockRow stock(@Param("id") long id);
    @Data class StockRow {
        private long voucherId;
        private int stock;
        private int coreRedisInitialized;
    }
}
