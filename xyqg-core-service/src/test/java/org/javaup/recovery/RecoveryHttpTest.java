package org.javaup.recovery;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.dto.UserDTO;
import org.javaup.mapper.*;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RecoveryHttpTest {
    CoreMessageFailureMapper failures;
    CoreReplayTaskMapper tasks;
    ReplayInspector inspector;
    ReplayRequests requests;
    MockMvc mvc;
    RecoveryProperties props;
    SimpleMeterRegistry metrics;
    @BeforeEach void setup(){
        failures=mock(CoreMessageFailureMapper.class);tasks=mock(CoreReplayTaskMapper.class);inspector=mock(ReplayInspector.class);requests=mock(ReplayRequests.class);props=new RecoveryProperties();
        var access=new ActivityCacheProperties();access.setManagerUserIds(List.of(7L));
        metrics=new SimpleMeterRegistry();mvc=MockMvcBuilders.standaloneSetup(new RecoveryController(access,failures,tasks,inspector,requests,props,metrics)).build();UserHolder.removeUser();
    }
    void user(long id){var u=new UserDTO();u.setId(id);UserHolder.saveUser(u);}
    @AfterEach void clear(){UserHolder.removeUser();}
    @Test void anonymousCannotReadOrMutateRecoveryRecords() throws Exception {
        mvc.perform(get("/recovery/failures")).andExpect(status().isUnauthorized());
        mvc.perform(post("/recovery/replays").contentType("application/json").content("{\"failureIds\":[1]}" )).andExpect(status().isUnauthorized());verifyNoInteractions(failures,tasks,inspector,requests);
    }
    @Test void ordinaryUsersCannotPreviewStartPauseOrReadOtherUsersFailures() throws Exception {
        user(8);mvc.perform(get("/recovery/failures")).andExpect(status().isForbidden());
        mvc.perform(get("/recovery/overview")).andExpect(status().isForbidden());
        mvc.perform(post("/recovery/preview").contentType("application/json").content("{\"failureIds\":[1]}" )).andExpect(status().isForbidden());
        mvc.perform(post("/recovery/replays/1/pause").contentType("application/json").content("{\"paused\":true}" )).andExpect(status().isForbidden());verifyNoInteractions(failures,tasks,inspector,requests);
    }
    @Test void permissionsDoNotExposePrivateDataOrMachineCredential() throws Exception {
        user(8);props.setMetricsToken("private-machine-token");mvc.perform(get("/recovery/permissions")).andExpect(status().isOk()).andExpect(jsonPath("$.data.canManage").value(false)).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-machine-token"))));
    }
    @Test void overviewIncludesOnlyTheExplicitPhysicalPoolMetricAllowlist() throws Exception {
        user(7);metrics.timer("hikaricp.connections.acquire","pool","test").record(12,java.util.concurrent.TimeUnit.MILLISECONDS);
        metrics.gauge("hikaricp.connections.pending",new java.util.concurrent.atomic.AtomicInteger(2));metrics.counter("unrelated.private.metric").increment();
        mvc.perform(get("/recovery/overview")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("hikaricp.connections.acquire")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("hikaricp.connections.pending")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("unrelated.private.metric"))));
        verifyNoInteractions(failures,tasks,inspector,requests);
    }
    @Test void requestBodyCannotSupplyAnOrderIdOrChooseAnotherActor() throws Exception {
        user(7);when(requests.create(List.of(9007199254740993L),7)).thenReturn(List.of(new ReplayRequests.Requested("9007199254740993","2","CREATED","ready")));
        mvc.perform(post("/recovery/replays").contentType("application/json").content("{\"failureIds\":[\"9007199254740993\"],\"actor\":99,\"orderId\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].failureId").value("9007199254740993"));verify(requests).create(List.of(9007199254740993L),7);
    }
    @Test void missingPauseDecisionIsRejectedInsteadOfResuming() throws Exception {
        user(7);mvc.perform(post("/recovery/replays/1/pause").contentType("application/json").content("{}" )).andExpect(status().isBadRequest());verifyNoInteractions(requests);
    }
    @Test void invalidOrUnboundedPaginationIsRejected() throws Exception {
        user(7);mvc.perform(get("/recovery/failures?limit=10000")).andExpect(status().isBadRequest());mvc.perform(get("/recovery/failures?voucherId=-1")).andExpect(status().isBadRequest());verifyNoInteractions(failures);
    }
    @Test void metricScrapingRequiresIndependentCredentialAndNeverUsesTheQueryString() throws Exception {
        props.setMetricsToken("a".repeat(64));var filter=new MetricsAccessFilter(props);var ran=new AtomicBoolean();
        var no=new MockHttpServletRequest("GET","/actuator/prometheus");no.setParameter("token",props.getMetricsToken());var denied=new MockHttpServletResponse();
        filter.doFilter(no,denied,(a,b)->ran.set(true));assertEquals(401,denied.getStatus());assertFalse(ran.get());
        var valid=new MockHttpServletRequest("GET","/actuator/prometheus");valid.addHeader("Authorization","Bearer "+props.getMetricsToken());
        filter.doFilter(valid,new MockHttpServletResponse(),(a,b)->ran.set(true));assertTrue(ran.get());
    }
    @Test void unconfiguredScrapeCredentialFailsClosedWithoutAffectingOtherEndpoints() throws Exception {
        var filter=new MetricsAccessFilter(props);var no=new MockHttpServletResponse();filter.doFilter(new MockHttpServletRequest("GET","/actuator/prometheus"),no,(a,b)->fail());assertEquals(503,no.getStatus());
        var ran=new AtomicBoolean();filter.doFilter(new MockHttpServletRequest("GET","/voucher/42/detail"),new MockHttpServletResponse(),(a,b)->ran.set(true));assertTrue(ran.get());
    }
}
