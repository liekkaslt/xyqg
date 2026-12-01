package org.javaup.config;

import org.javaup.toolkit.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

@EnableConfigurationProperties(IdGeneratorProperties.class)
public class IdGeneratorAutoConfig {
    @Bean(destroyMethod="close")
    public SnowflakeNodeLease snowflakeNodeLease(StringRedisTemplate redis,IdGeneratorProperties properties) {
        return new SnowflakeNodeLease(new RedisNodeLeaseStore(redis,properties),properties);
    }
    @Bean public SnowflakeIdGenerator snowflakeIdGenerator(SnowflakeNodeLease lease) { return new SnowflakeIdGenerator(lease); }
}
