package org.javaup.recovery;

import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.orders.MonthlyOrderProperties;
import org.javaup.config.IdGeneratorProperties;
import org.javaup.seckill.CoreSeckillProperties;
import org.javaup.reminder.ReminderProperties;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MonitoringConfigurationTest {
    @Configuration(proxyBeanMethods=false)
    @EnableConfigurationProperties({RecoveryProperties.class,ActivityCacheProperties.class,MonthlyOrderProperties.class,DataSourceProperties.class,
            CoreSeckillProperties.class,ReminderProperties.class,IdGeneratorProperties.class})
    static class Config { }
    @Test void publicTemplateBindsTheRecoveryProfileAndCredentialOverrideWithoutStartingBusinessServices(){
        try(var context=new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .properties("spring.config.location=classpath:application.example.yml,classpath:application-core.yml")
                .run("--XYQG_MIDDLEWARE_HOST=127.0.0.1","--XYQG_MYSQL_DATABASE=xyqg_core","--XYQG_METRICS_TOKEN="+"f".repeat(64))){
            var props=context.getBean(RecoveryProperties.class);assertEquals("f".repeat(64),props.getMetricsToken());
            assertEquals("127.0.0.1:9876",props.getNameserver());assertEquals(2,props.getSharedQps());assertEquals(3,props.getMaxAttempts());
            assertTrue(context.getBean(ActivityCacheProperties.class).getManagerUserIds().isEmpty());
            assertEquals("xyqg-core",context.getBean(CoreSeckillProperties.class).getRedisPrefix());
            assertEquals("xyqg-core-orders",context.getBean(CoreSeckillProperties.class).getTopic());
            assertEquals("xyqg-core-order-consumer",context.getBean(CoreSeckillProperties.class).getConsumerGroup());
            assertEquals("xyqg-core-orders-replay",props.getReplayTopic());
            assertEquals("xyqg-core-replay-consumer",props.getReplayConsumerGroup());
            assertEquals("xyqg-core-dlq-reader",props.getDlqReaderGroup());
            assertEquals("xyqg-core-reminders",context.getBean(ReminderProperties.class).getTopic());
            assertEquals("xyqg-core-reminder-consumer",context.getBean(ReminderProperties.class).getConsumerGroup());
            assertEquals("xyqg-core:activity-cache",context.getBean(ActivityCacheProperties.class).getPrefix());
            assertEquals("xyqg-core",context.getBean(ActivityCacheProperties.class).getHotkey().getAppName());
            assertEquals("xyqg-core:snowflake",context.getBean(IdGeneratorProperties.class).getPrefix());
            assertEquals("xyqg-core",context.getEnvironment().getProperty("prefix.distinction.name"));
            assertEquals("true",context.getEnvironment().getProperty("management.metrics.distribution.percentiles-histogram.seckill.core.consume.duration"));
        }
    }
    @Test void localMaintenanceIdentitiesAndSharedHostSurviveCoreProfileLoading(@TempDir Path directory)throws Exception {
        String template;
        try(var source=getClass().getResourceAsStream("/application.example.yml")){
            assertNotNull(source);template=new String(source.readAllBytes(),StandardCharsets.UTF_8);
        }
        assertTrue(template.contains("manager-user-ids: []"));
        Path local=directory.resolve("application.yml");
        Files.writeString(local,template.replace("manager-user-ids: []","manager-user-ids: [41,42]"));
        try(var context=new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .properties("spring.config.location="+local.toUri()+",classpath:application-core.yml")
                .run("--XYQG_MIDDLEWARE_HOST=192.0.2.25","--XYQG_MYSQL_DATABASE=publication_config_check")){
            var activity=context.getBean(ActivityCacheProperties.class);
            assertEquals(List.of(41L,42L),activity.getManagerUserIds());
            assertEquals(List.of("192.0.2.25:11111"),activity.getHotkey().getWorkers());
            assertEquals("192.0.2.25:9876",context.getBean(RecoveryProperties.class).getNameserver());
            assertEquals("publication_config_check",context.getBean(MonthlyOrderProperties.class).getSchema());
            assertTrue(context.getBean(DataSourceProperties.class).getUrl().startsWith("jdbc:mysql://192.0.2.25:3306/publication_config_check?"));
        }
    }
    @Test void localResourceAliasesSurviveTheCoreProfileWithoutChangingExistingDataIdentity(@TempDir Path directory)throws Exception {
        String template;
        try(var source=getClass().getResourceAsStream("/application.example.yml")){
            assertNotNull(source);template=new String(source.readAllBytes(),StandardCharsets.UTF_8);
        }
        Path local=directory.resolve("application.yml");
        Files.writeString(local,template.replace("xyqg:\n", """
                xyqg:
                  runtime:
                    redis-key-prefix: legacy-core
                    seckill-prefix: legacy-core
                    orders-topic: legacy-orders
                    orders-group: legacy-orders-consumer
                    replay-topic: legacy-replay
                    replay-group: legacy-replay-consumer
                    dlq-reader-group: legacy-dlq-reader
                    reminder-topic: legacy-reminders
                    reminder-group: legacy-reminder-consumer
                    activity-cache-prefix: legacy-core:activity-cache
                    hotkey-app-name: legacy-core
                    snowflake-prefix: legacy-core:snowflake
                """));
        try(var context=new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .properties("spring.config.location="+local.toUri()+",classpath:application-core.yml")
                .run("--XYQG_MYSQL_DATABASE=legacy_orders")){
            var core=context.getBean(CoreSeckillProperties.class);
            var recovery=context.getBean(RecoveryProperties.class);
            var reminders=context.getBean(ReminderProperties.class);
            var activity=context.getBean(ActivityCacheProperties.class);
            assertEquals("legacy-core",core.getRedisPrefix());assertEquals("legacy-orders",core.getTopic());
            assertEquals("legacy-orders-consumer",core.getConsumerGroup());
            assertEquals("legacy-replay",recovery.getReplayTopic());assertEquals("legacy-replay-consumer",recovery.getReplayConsumerGroup());
            assertEquals("legacy-dlq-reader",recovery.getDlqReaderGroup());
            assertEquals("legacy-reminders",reminders.getTopic());assertEquals("legacy-reminder-consumer",reminders.getConsumerGroup());
            assertEquals("legacy-core:activity-cache",activity.getPrefix());assertEquals("legacy-core",activity.getHotkey().getAppName());
            assertEquals("legacy-core:snowflake",context.getBean(IdGeneratorProperties.class).getPrefix());
            assertEquals("legacy-core",context.getEnvironment().getProperty("prefix.distinction.name"));
            assertEquals("legacy_orders",context.getBean(MonthlyOrderProperties.class).getSchema());
            assertTrue(context.getBean(DataSourceProperties.class).getUrl().contains("/legacy_orders?"));
            assertEquals("xyqg",context.getEnvironment().getProperty("spring.application.name"));
        }
    }
}
