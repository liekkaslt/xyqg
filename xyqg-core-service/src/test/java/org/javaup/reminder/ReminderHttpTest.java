package org.javaup.reminder;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.config.WebExceptionAdvice;
import org.javaup.execute.RateLimitHandler;
import org.javaup.mapper.ReminderMapper;
import org.javaup.utils.*;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReminderHttpTest {
    MockMvc mvc;NoticeHub hub;NoticeService notices;ReminderTransactions tx;ReminderMapper mapper;
    StringRedisTemplate redis;HashOperations<String,Object,Object> hashes;ReminderProperties props;
    @BeforeEach @SuppressWarnings("unchecked") void init() {
        redis=mock(StringRedisTemplate.class);hashes=mock(HashOperations.class);when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries(RedisConstants.LOGIN_USER_KEY+"session")).thenReturn(Map.of("id","1001","nickName","test"));
        when(hashes.get(RedisConstants.LOGIN_USER_KEY+"session","id")).thenReturn("1001");
        props=new ReminderProperties();props.setConnectionsPerUser(1);props.setMaxConnections(2);
        hub=new NoticeHub(redis,props,new SimpleMeterRegistry());notices=mock(NoticeService.class);tx=mock(ReminderTransactions.class);mapper=mock(ReminderMapper.class);
        var controller=new ReminderController(tx,mapper,props,new ActivityCacheProperties(),mock(RateLimitHandler.class),notices,hub);
        mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new WebExceptionAdvice())
                .addInterceptors(new RefreshTokenInterceptor(redis),new LoginInterceptor()).build();
    }
    @AfterEach void close(){hub.stop();UserHolder.removeUser();}
    @Test void anonymousRequestsAndQueryStringTokensAreRejected() throws Exception {
        mvc.perform(get("/notices")).andExpect(status().isUnauthorized());
        mvc.perform(get("/notices/stream?token=session")).andExpect(status().isUnauthorized());
        verifyNoInteractions(notices);
    }
    @Test void noticesAlwaysUseTheAuthenticatedUserInsteadOfClientUserId() throws Exception {
        when(notices.page(1001,null,null,20)).thenReturn(new NoticeService.Page(List.of(),null,false));
        mvc.perform(get("/notices?userId=9999").header("Authorization","session")).andExpect(status().isOk());
        verify(notices).page(1001,null,null,20);
    }
    @Test void subscriptionAndReadUseOriginalStringIdsWithoutClientIdentity() throws Exception {
        var plan=new SalePlan();when(mapper.plan(42)).thenReturn(plan);
        mvc.perform(post("/reminders/42?userId=9999").header("Authorization","session")).andExpect(status().isOk());
        verify(tx).subscription(42,1001,true);
        mvc.perform(post("/notices/9007199254740993/read").header("Authorization","session")).andExpect(status().isOk());
        verify(notices).read(1001,9007199254740993L);
    }
    @Test void maintenanceRequiresAnExplicitManagerAccount() throws Exception {
        mvc.perform(get("/activity-admin/42/sale-plan").header("Authorization","session")).andExpect(status().isForbidden());
        verifyNoInteractions(tx);
    }
    @Test void sseIsAuthenticatedBoundedAndDoesNotLeaveThreadLocalIdentityBehind() throws Exception {
        var result=mvc.perform(get("/notices/stream").header("Authorization","session")).andExpect(request().asyncStarted()).andReturn();
        assertNull(UserHolder.getUser());assertEquals(1,hub.connections());
        mvc.perform(get("/notices/stream").header("Authorization","session")).andExpect(status().isTooManyRequests());
        mvc.perform(get("/notices")).andExpect(status().isUnauthorized());
        hub.changed(List.of(1001L),"task:1");
        long deadline=System.currentTimeMillis()+2000;
        while(System.currentTimeMillis()<deadline && !result.getResponse().getContentAsString().contains("notice-changed"))Thread.sleep(10);
        assertTrue(result.getResponse().getContentAsString().contains("event:ready"));
        assertTrue(result.getResponse().getContentAsString().contains("event:notice-changed"));
        assertFalse(result.getResponse().getContentAsString().contains("session"));
    }
    @Test void asynchronousInterceptorClearsAnIdentityEvenOnAReusedThread() throws Exception {
        var u=new org.javaup.dto.UserDTO();u.setId(1001L);UserHolder.saveUser(u);
        var interceptor=new RefreshTokenInterceptor(redis);var request=new org.springframework.mock.web.MockHttpServletRequest();var response=new org.springframework.mock.web.MockHttpServletResponse();
        interceptor.afterConcurrentHandlingStarted(request,response,new Object());assertNull(UserHolder.getUser());
        UserHolder.saveUser(u);interceptor.preHandle(request,response,new Object());assertNull(UserHolder.getUser());
    }
}
