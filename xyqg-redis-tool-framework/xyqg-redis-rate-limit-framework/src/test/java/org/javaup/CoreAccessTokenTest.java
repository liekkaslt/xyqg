package org.javaup;

import org.javaup.exception.XyqgFrameException;
import org.javaup.redis.RedisCache;
import org.javaup.service.impl.SeckillAccessTokenServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CoreAccessTokenTest {
    private SeckillAccessTokenServiceImpl service(RedisCache redis) {
        SeckillAccessTokenServiceImpl s = new SeckillAccessTokenServiceImpl();
        ReflectionTestUtils.setField(s, "redisCache", redis);
        ReflectionTestUtils.setField(s, "ttlSeconds", 30L);
        return s;
    }

    @Test void returnsExistingCredentialWithoutReplacingIt() {
        RedisCache redis = mock(RedisCache.class);
        when(redis.setIfAbsent(any(), any(), anyLong(), any())).thenReturn(false);
        when(redis.get(any(), eq(String.class))).thenReturn("existing");
        // RedisKeyBuild needs the framework prefix. Set its normal Spring context.
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(org.javaup.core.SpringUtil.class);
            new org.javaup.core.SpringUtil().initialize(context);
            context.refresh();
            assertEquals("existing", service(redis).issueAccessToken(42L, 1001L));
            verify(redis, times(1)).setIfAbsent(any(), any(), eq(30L), eq(TimeUnit.SECONDS));
        }
    }

    @Test void retriesWhenCredentialDisappearsBetweenNxAndGet() {
        RedisCache redis = mock(RedisCache.class);
        when(redis.setIfAbsent(any(), any(), anyLong(), any())).thenReturn(false, true);
        when(redis.get(any(), eq(String.class))).thenReturn(null);
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(org.javaup.core.SpringUtil.class);
            new org.javaup.core.SpringUtil().initialize(context);
            context.refresh();
            String issued = service(redis).issueAccessToken(42L, 1001L);
            var saved = org.mockito.ArgumentCaptor.forClass(Object.class);
            verify(redis, times(2)).setIfAbsent(any(), saved.capture(), eq(30L), eq(TimeUnit.SECONDS));
            assertEquals(saved.getAllValues().get(1), issued);
        }
    }

    @Test void neverReturnsAnUnstoredCredentialAfterRepeatedRaces() {
        RedisCache redis = mock(RedisCache.class);
        when(redis.setIfAbsent(any(), any(), anyLong(), any())).thenReturn(false);
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(org.javaup.core.SpringUtil.class);
            new org.javaup.core.SpringUtil().initialize(context);
            context.refresh();
            assertThrows(XyqgFrameException.class, () -> service(redis).issueAccessToken(42L, 1001L));
            verify(redis, times(3)).setIfAbsent(any(), any(), anyLong(), any());
        }
    }
}
