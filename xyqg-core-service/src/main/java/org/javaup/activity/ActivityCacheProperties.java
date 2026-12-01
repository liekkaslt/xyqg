package org.javaup.activity;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import java.util.List;

@Data
@ConfigurationProperties("activity.cache")
public class ActivityCacheProperties {
    private String prefix = "xyqg-core:activity-cache";
    private long localTtlMillis = 10000;
    private long redisTtlSeconds = 300;
    private long redisJitterSeconds = 60;
    private long nullTtlSeconds = 30;
    private int localCapacity = 10000;
    private int loaderThreads = 4;
    private int loaderQueueCapacity = 128;
    private long waitMillis = 80;
    private double originQps = 20;
    private long redisCircuitMillis = 3000;
    private List<Long> managerUserIds = List.of();
    private Hotkey hotkey = new Hotkey();
    @Data public static class Hotkey {
        private boolean enabled = true;
        private String appName = "xyqg-core";
        private List<String> workers = List.of("127.0.0.1:11111");
        private long hotTtlMillis = 60000;
        private int maxTrackedKeys = 10000;
    }
}
