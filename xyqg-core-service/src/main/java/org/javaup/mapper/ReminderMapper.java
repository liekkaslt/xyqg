package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.reminder.*;
import java.time.LocalDateTime;
import java.util.List;

public interface ReminderMapper extends BaseMapper<ReminderTask> {
    LocalDateTime serverTime();
    SalePlan plan(@Param("id") long id);
    SalePlan lockPlan(@Param("id") long id,@Param("shared") boolean shared,@Param("mysql") boolean mysql);
    int ensureTask(@Param("id") long id);
    int markPlanSynced(@Param("id") long id,@Param("version") long version);
    int retryPlan(@Param("id") long id,@Param("error") String error);
    int obsolete(@Param("id") long id,@Param("version") long version);
    int reschedule(@Param("id") long id,@Param("version") long version,@Param("begin") LocalDateTime begin,@Param("end") LocalDateTime end);
    int subscribe(@Param("id") long id,@Param("user") long user,@Param("active") boolean active);
    boolean subscribed(@Param("id") long id,@Param("user") long user);
    long maximumSubscription(@Param("id") long id);
    List<Subscriber> subscribers(@Param("id") long id,@Param("after") long after,@Param("maximum") long maximum,@Param("limit") int limit);
    ReminderTask lockTask(@Param("id") long id);
    List<Long> unsyncedPlans(@Param("limit") int limit);
    List<Long> sendable(@Param("window") int window,@Param("limit") int limit);
    int claimSend(@Param("id") long id,@Param("token") String token,@Param("seconds") int seconds);
    int sent(@Param("id") long id,@Param("token") String token);
    int retrySend(@Param("id") long id,@Param("token") String token,@Param("delay") int delay,@Param("error") String error);
    int wake(@Param("id") long id);
    List<Long> runnable(@Param("limit") int limit);
    int claimRun(@Param("id") long id,@Param("token") String token,@Param("seconds") int seconds);
    int freeze(@Param("id") long id,@Param("token") String token,@Param("maximum") long maximum);
    int advance(@Param("id") long id,@Param("token") String token,@Param("after") long after,@Param("done") boolean done);
    int retryRun(@Param("id") long id,@Param("token") String token,@Param("error") String error);
    int finishObsolete(@Param("id") long id);
    int insertNotices(@Param("plan") SalePlan plan,@Param("users") List<Long> users);
    int ensureNoticeUsers(@Param("users") List<Long> users);
    int advanceNoticeSequences(@Param("plan") SalePlan plan,@Param("users") List<Long> users);
    record Subscriber(long id,long userId) { }
}
