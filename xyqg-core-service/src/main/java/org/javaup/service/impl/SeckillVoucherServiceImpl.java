package org.javaup.service.impl;

import org.javaup.activity.ActivityQueryService;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.service.ISeckillVoucherService;
import org.springframework.stereotype.Service;

@Service
public class SeckillVoucherServiceImpl implements ISeckillVoucherService {
    private final ActivityQueryService activities;
    public SeckillVoucherServiceImpl(ActivityQueryService activities) { this.activities = activities; }
    @Override public SeckillVoucherFullModel queryByVoucherId(Long voucherId) {
        return activities.get(voucherId).toSeckillModel();
    }
}
