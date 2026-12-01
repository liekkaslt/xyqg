package org.javaup.orders;

import org.javaup.dto.UserDTO;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.LocalDateTime;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MyOrderControllerTest {
    private MyOrderQueryService service;
    private MockMvc mvc;
    @BeforeEach void setup() {
        service=mock(MyOrderQueryService.class);mvc=MockMvcBuilders.standaloneSetup(new MyOrderController(service)).build();
        var user=new UserDTO();user.setId(1001L);UserHolder.saveUser(user);
    }
    @AfterEach void clear() { UserHolder.removeUser(); }
    @Test void explicitParametersBindWithoutCompilerParameterNamesAndIgnoreClientUserId() throws Exception {
        var from=LocalDateTime.parse("2026-11-01T00:00:00");var to=LocalDateTime.parse("2026-12-01T00:00:00");
        when(service.page(1001,200L,10,from,to)).thenReturn(new MyOrderQueryService.OrderPage(List.of(),null,false));
        mvc.perform(get("/orders").param("before","200").param("userId","999").param("from",from.toString()).param("to",to.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        verify(service).page(1001,200L,10,from,to);
    }
    @Test void detailUsesAuthenticatedUserAndExplicitPathVariable() throws Exception {
        mvc.perform(get("/orders/2124887233478537218").param("userId","999")).andExpect(status().isOk());
        verify(service).detail(1001,2124887233478537218L);
    }
}
