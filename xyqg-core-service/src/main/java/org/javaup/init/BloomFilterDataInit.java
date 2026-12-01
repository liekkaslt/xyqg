package org.javaup.init;

import jakarta.annotation.PostConstruct;
import org.javaup.handler.BloomFilterHandlerFactory;
import org.javaup.service.IShopService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import static org.javaup.constant.Constant.BLOOM_FILTER_HANDLER_SHOP;

/** Shop queries still use this bloom; activity bloom has its own bounded batch warm-up. */
@Component
public class BloomFilterDataInit {
    private static final Logger log = LoggerFactory.getLogger(BloomFilterDataInit.class);
    private final IShopService shops;
    private final BloomFilterHandlerFactory blooms;
    public BloomFilterDataInit(IShopService shops, BloomFilterHandlerFactory blooms) {
        this.shops = shops; this.blooms = blooms;
    }
    @PostConstruct public void init() {
        log.info("初始化商铺布隆过滤器");
        for (var shop : shops.list()) blooms.get(BLOOM_FILTER_HANDLER_SHOP).add(Long.toString(shop.getId()));
    }
}
