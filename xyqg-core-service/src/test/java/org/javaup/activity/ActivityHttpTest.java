package org.javaup.activity;

import org.javaup.config.MvcConfig;
import org.javaup.dto.UserDTO;
import org.javaup.seckill.CoreSeckillProperties;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.*;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ActivityHttpTest {
    @Configuration @EnableWebMvc @Import(MvcConfig.class)
    static class Config {
        @Bean StringRedisTemplate redis(){return mock(StringRedisTemplate.class);}
        @Bean Probe probe(){return new Probe();}
    }
    @RestController static class Probe {
        @GetMapping("/voucher/42/detail") String publicDetail(){return "detail";}
        @GetMapping("/voucher-order/core/probe") String privateClaim(){return "claim";}
    }
    AnnotationConfigWebApplicationContext context;StringRedisTemplate redis;MockMvc mvc;
    @BeforeEach void setup(){
        context=new AnnotationConfigWebApplicationContext();context.setServletContext(new MockServletContext());
        context.register(Config.class);context.refresh();redis=context.getBean(StringRedisTemplate.class);
        mvc=MockMvcBuilders.webAppContextSetup(context).build();
        clearInvocations(redis); // Ignore Spring BeanNameAware/InitializingBean callbacks; verify request I/O only.
    }
    @AfterEach void close(){UserHolder.removeUser();context.close();}
    @Test void loggedInPublicDetailDoesNotRefreshSessionInRedis()throws Exception {
        mvc.perform(get("/voucher/42/detail").header("authorization","existing-login-token")).andExpect(status().isOk());
        verifyNoInteractions(redis);
    }
    @Test void privateClaimStillRequiresAuthentication()throws Exception {
        mvc.perform(get("/voucher-order/core/probe")).andExpect(status().isUnauthorized());
    }
    @Test void privateClaimLoadsAndRefreshesTheSession()throws Exception {
        @SuppressWarnings("unchecked") HashOperations<String,Object,Object> hashes=mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashes);when(hashes.entries(anyString())).thenReturn(Map.of("id","7","nickName","test"));
        mvc.perform(get("/voucher-order/core/probe").header("authorization","valid-login-token")).andExpect(status().isOk());
        verify(hashes).entries(anyString());verify(redis).expire(anyString(),anyLong(),any(java.util.concurrent.TimeUnit.class));
        assertNull(UserHolder.getUser());
    }
    @Test void maintenanceRequiresAnExplicitManagerAccount(){
        ActivityWriteService writer=mock(ActivityWriteService.class);ActivityCacheProperties props=new ActivityCacheProperties();
        var controller=new ActivityController(mock(ActivityQueryService.class),writer,props,mock(ActivityInventoryQueryService.class));
        UserDTO user=new UserDTO();user.setId(7L);UserHolder.saveUser(user);
        assertThrows(ActivityQueryException.class,()->controller.publish(null));verifyNoInteractions(writer);
    }
    @Test void stockEndpointDelegatesToTheProtectedInventoryService(){
        var inventory=mock(ActivityInventoryQueryService.class);
        when(inventory.get(42)).thenReturn(ActivityInventory.unavailable(42));
        var controller=new ActivityController(mock(ActivityQueryService.class),mock(ActivityWriteService.class),new ActivityCacheProperties(),inventory);
        assertFalse(controller.stock(42).getData().available());verify(inventory).get(42);
    }

}
