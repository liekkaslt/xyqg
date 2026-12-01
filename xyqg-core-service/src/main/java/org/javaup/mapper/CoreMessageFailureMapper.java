package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.recovery.MessageFailure;
import org.javaup.reconciliation.ReconcileCursor;

public interface CoreMessageFailureMapper extends BaseMapper<MessageFailure> {
    int observe(@Param("row") MessageFailure row);
    MessageFailure lock(@Param("id") long id);
    int ensureCursor(@Param("key") String key);
    int claimCursor(@Param("key") String key,@Param("token") String token,@Param("seconds") int seconds);
    ReconcileCursor cursor(@Param("key") String key);
    int advanceCursor(@Param("key") String key,@Param("token") String token,@Param("next") long next);
    int releaseCursor(@Param("key") String key,@Param("token") String token);
}
