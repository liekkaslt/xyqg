package org.javaup.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisReservationIdentityTest {
    @SuppressWarnings("unchecked")
    @Test void completeIdentityAndWaitlistSourceMustMatchBeforeMysqlConsumption() throws Exception {
        var redis=mock(StringRedisTemplate.class);var json=new ObjectMapper();
        var reservations=new RedisReservations(redis,json,new CoreSeckillProperties());
        var expected=CoreOrderTransactionTest.reservation(9);var actual=json.readValue(json.writeValueAsString(expected),Reservation.class);
        doAnswer(call->json.writeValueAsString(Map.of("code","OK","reservation",actual)))
                .when(redis).execute(any(RedisScript.class),anyList(),any(Object[].class));
        assertTrue(reservations.valid(expected));
        actual.setTraceId("123");assertFalse(reservations.valid(expected));actual.setTraceId(expected.getTraceId());
        actual.setVoucherId("43");assertFalse(reservations.valid(expected));actual.setVoucherId("42");
        actual.setSource("WAITLIST");actual.setWaitRegistrationId("123");assertFalse(reservations.valid(expected));
        expected.setSource("WAITLIST");expected.setWaitRegistrationId("123");assertTrue(reservations.valid(expected));
        actual.setOrderId(null);assertFalse(reservations.valid(expected));
    }
    @SuppressWarnings("unchecked")
    @Test void claimAndTypedCorruptionNeverReturnAnotherUsersReservation() throws Exception {
        var redis=mock(StringRedisTemplate.class);var json=new ObjectMapper();var r=CoreOrderTransactionTest.reservation(9);
        var reservations=new RedisReservations(redis,json,new CoreSeckillProperties());
        doAnswer(call->json.writeValueAsString(Map.of("code","OK","reservation",r)))
                .when(redis).execute(any(RedisScript.class),anyList(),any(Object[].class));
        assertEquals(r,reservations.claim(42,1001));r.setUserId("1002");
        assertThrows(RedisReservations.CorruptReservationException.class,()->reservations.claim(42,1001));
        doReturn("{\"code\":\"CORRUPT\",\"role\":\"reservations\"}").when(redis).execute(any(RedisScript.class),anyList(),any(Object[].class));
        assertThrows(RedisReservations.CorruptRedisStateException.class,()->reservations.get("42","1009"));
    }
}
