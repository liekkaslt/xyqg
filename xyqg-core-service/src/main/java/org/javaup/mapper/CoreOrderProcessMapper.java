package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.seckill.OrderProcess;
import org.javaup.seckill.Reservation;

public interface CoreOrderProcessMapper extends BaseMapper<OrderProcess> {
    int insertPending(@Param("r") Reservation reservation);
    OrderProcess lockByOrderId(@Param("orderId") long orderId);
}
