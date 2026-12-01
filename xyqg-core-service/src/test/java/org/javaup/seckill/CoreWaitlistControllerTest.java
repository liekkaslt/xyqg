package org.javaup.seckill;

import org.javaup.dto.UserDTO;
import org.javaup.utils.*;
import org.javaup.waitlist.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CoreWaitlistControllerTest {
    CoreWaitlistService service;
    MockMvc mvc;
    @BeforeEach void init() {
        service=mock(CoreWaitlistService.class);
        mvc=standaloneSetup(new CoreWaitlistController(service)).addInterceptors(new LoginInterceptor()).build();
        var user=new UserDTO();user.setId(1001L);UserHolder.saveUser(user);
    }
    @AfterEach void clear() { UserHolder.removeUser(); }
    @Test void signupAndQueriesUseTheLoggedInUserAndIgnoreClientUserId() throws Exception {
        mvc.perform(post("/voucher-order/core/waitlist/join").contentType("application/json").content("{\"voucherId\":\"42\",\"userId\":\"2002\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/voucher-order/core/waitlist/current/42").param("userId","2002")).andExpect(status().isOk());
        verify(service).join(42,1001);verify(service).current(42,1001);
    }
    @Test void signupRequiresAuthenticationAndPositiveIds() throws Exception {
        mvc.perform(post("/voucher-order/core/waitlist/join").contentType("application/json").content("{\"voucherId\":0}"))
                .andExpect(status().isBadRequest());
        UserHolder.removeUser();mvc.perform(get("/voucher-order/core/waitlist/current/42")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
    @Test void pausingSignupDoesNotHideExistingWaitlistControls() {
        var core=new CoreSeckillProperties();core.setEnabled(true);
        var wait=new WaitlistProperties();wait.setEnabled(false);
        var mode=new CoreModeController(core,wait).mode().getData();
        assertTrue(mode.get("waitlistSupported"));assertFalse(mode.get("waitlistEnabled"));
    }
}
