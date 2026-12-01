package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.activity.*;
import org.javaup.entity.Voucher;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public interface CoreActivityMapper extends BaseMapper<Voucher> {
    ActivityDetail findDetail(@Param("id") long id);
    Map<String,Object> inventory(@Param("id") long id);
    List<Long> ids(@Param("after") long after,@Param("limit") int limit);
    int addTask(@Param("id") long id,@Param("version") long version,@Param("type") String type);
    List<ActivityRepository.Task> tasks(@Param("limit") int limit);
    int complete(@Param("task") ActivityRepository.Task task);
    int retry(@Param("task") ActivityRepository.Task task,@Param("nextAttempt") LocalDateTime nextAttempt);
    int insertVoucher(@Param("id") long id,@Param("p") ActivityWriteService.Publish publish);
    int insertSeckill(@Param("id") long id,@Param("p") ActivityWriteService.Publish publish);
    Long lockVersion(@Param("id") long id);
    int editVoucher(@Param("id") long id,@Param("p") ActivityWriteService.Edit edit);
    int incrementVersion(@Param("id") long id);
}
