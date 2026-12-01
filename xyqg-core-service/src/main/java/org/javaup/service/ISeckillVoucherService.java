package org.javaup.service;

import org.javaup.model.SeckillVoucherFullModel;

/** Activity metadata adapter used by the core seckill admission flow. */
public interface ISeckillVoucherService {
    SeckillVoucherFullModel queryByVoucherId(Long voucherId);
}
