package org.javaup.web;

import org.javaup.dto.UserDTO;
import org.javaup.service.impl.UserServiceImpl;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionRegressionTest {
    StringRedisTemplate redis;
    UserServiceImpl service;
    @BeforeEach void setup() {
        redis=mock(StringRedisTemplate.class);service=new UserServiceImpl();
        ReflectionTestUtils.setField(service,"stringRedisTemplate",redis);
        var user=new UserDTO();user.setId(17L);UserHolder.saveUser(user);
    }
    @AfterEach void clear() { UserHolder.removeUser(); }
    @Test void logoutRevokesOnlyTheSuppliedSessionAndClearsThreadIdentity() {
        assertTrue(service.logout("current-session").getSuccess());
        verify(redis).delete("login:token:current-session");
        verifyNoMoreInteractions(redis);assertNull(UserHolder.getUser());
    }
    @Test void missingTokenCannotRevokeAnotherSession() {
        assertThrows(ResponseStatusException.class,()->service.logout(" "));
        verifyNoInteractions(redis);
    }
    @Test void redisFailureIsNotReportedAsSuccessfulLogout() {
        when(redis.delete(anyString())).thenThrow(new IllegalStateException("offline"));
        assertThrows(IllegalStateException.class,()->service.logout("current-session"));
        assertNotNull(UserHolder.getUser());
    }
}
