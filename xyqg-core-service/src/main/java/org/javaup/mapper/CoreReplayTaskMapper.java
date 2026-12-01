package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.recovery.ReplayTask;
import java.util.List;

public interface CoreReplayTaskMapper extends BaseMapper<ReplayTask> {
    int ensure(@Param("failure") long failure,@Param("order") long order,@Param("key") String key,@Param("actor") long actor);
    ReplayTask byFailure(@Param("failure") long failure);
    ReplayTask byKey(@Param("key") String key);
    List<Long> runnable(@Param("limit") int limit);
    int claim(@Param("id") long id,@Param("token") String token,@Param("seconds") int seconds);
    int attempt(@Param("id") long id,@Param("token") String token);
    int finish(@Param("id") long id,@Param("token") String token,@Param("status") String status,
               @Param("delivery") String delivery,@Param("message") String message,@Param("result") String result,@Param("delay") long delay);
    int pause(@Param("id") long id,@Param("paused") boolean paused,@Param("actor") long actor);
    int owned(@Param("id") long id,@Param("token") String token);
    int managed(@Param("order") long order);
}
