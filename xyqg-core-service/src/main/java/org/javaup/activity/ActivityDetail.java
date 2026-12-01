package org.javaup.activity;

import org.javaup.model.SeckillVoucherFullModel;
import java.time.LocalDateTime;

/** Immutable metadata only. Stock, claims and reservation state never enter this cache. */
public record ActivityDetail(long id, long shopId, String title, String subTitle, String rules,
                             long payValue, long actualValue, int status,
                             LocalDateTime beginTime, LocalDateTime endTime,
                             String allowedLevels, Integer minLevel, long version) {
    public SeckillVoucherFullModel toSeckillModel() {
        return new SeckillVoucherFullModel().setId(id).setVoucherId(id).setShopId(shopId)
                .setBeginTime(beginTime).setEndTime(endTime).setStatus(status)
                .setAllowedLevels(allowedLevels).setMinLevel(minLevel);
    }
}
