package org.javaup.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.javaup.entity.SeckillVoucher;
import java.util.List;
import java.util.Map;

public interface CoreStockMapper extends BaseMapper<SeckillVoucher> {
    Map<String,Object> lockStock(@Param("voucherId") long voucherId);
    List<Long> voucherIds(@Param("after") long after,@Param("limit") int limit);
}
