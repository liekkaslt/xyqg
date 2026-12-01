package org.javaup.mapper;

import org.apache.ibatis.annotations.Param;
import java.time.LocalDateTime;
import java.util.List;

/** Composite primary key (user_id,order_id): explicit scoped statements avoid a fake single @TableId. */
public interface CoreUserOrderIndexMapper {
    org.javaup.database.UserOrderIndexRow findRow(@Param("userId") long userId,@Param("orderId") long orderId);
    int insertIfAbsent(@Param("userId") long userId,@Param("orderId") long orderId,
                       @Param("voucherId") long voucherId,@Param("createTime") LocalDateTime createTime);
    int insert(@Param("userId") long userId,@Param("orderId") long orderId,
               @Param("voucherId") long voucherId,@Param("createTime") LocalDateTime createTime);
    List<Long> pageIds(@Param("userId") long userId,@Param("before") Long before,
                      @Param("low") Long low,@Param("high") Long high,@Param("limit") int limit);
    long countForUserOrder(@Param("userId") long userId,@Param("orderId") long orderId);
    List<Long> findByVoucher(@Param("voucherId") long voucherId);
}
