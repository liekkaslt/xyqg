package org.javaup.seckill;

import org.javaup.dto.UserDTO;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CoreSeckillControllerTest {
    @Test
    void currentRequestBindsVoucherIdFromPath() throws Exception {
        CoreSeckillService service = mock(CoreSeckillService.class);
        when(service.current(900001L, 42L)).thenReturn(
                new SeckillResult("2124871566662574081", "900001", "CREATED", null, null));
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        try {
            var mvc = MockMvcBuilders.standaloneSetup(new CoreSeckillController(service)).build();
            mvc.perform(get("/voucher-order/core/current/900001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data.orderId").value("2124871566662574081"));
            verify(service).current(900001L, 42L);
        } finally {
            UserHolder.removeUser();
        }
    }
}
