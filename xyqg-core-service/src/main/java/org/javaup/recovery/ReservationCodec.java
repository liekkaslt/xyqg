package org.javaup.recovery;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.javaup.seckill.Reservation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Replays use the stored original body, never operator supplied order or inventory fields. */
public final class ReservationCodec {
    public static final int MAX_BYTES=16384;
    private static final ObjectMapper JSON=new ObjectMapper();
    public static Reservation decode(byte[] bytes) {
        if(bytes==null || bytes.length==0 || bytes.length>MAX_BYTES)throw new IllegalArgumentException("消息体大小不合法");
        try {
            Reservation r=JSON.readValue(bytes,Reservation.class);
            positive(r.getOrderId());positive(r.getTraceId());positive(r.getUserId());positive(r.getVoucherId());
            if(r.getQuantity()!=1 || !"RESERVED".equals(r.getStatus()) || r.getReservedAtMs()<=0
                    || r.getValidUntilMs()<r.getReservedAtMs()
                    || (r.getSource()!=null && !java.util.Set.of("DIRECT","WAITLIST").contains(r.getSource())))
                throw new IllegalArgumentException("原预扣消息不合法");
            return r;
        } catch(Exception e) { throw new IllegalArgumentException("无法读取原预扣消息",e); }
    }
    public static Reservation decode(String value) { return decode(value.getBytes(StandardCharsets.UTF_8)); }
    public static String encode(Reservation r) {
        try { return JSON.writeValueAsString(r); }catch(Exception e){throw new IllegalArgumentException("原预扣无法序列化",e);}
    }
    public static long positive(String value) {
        if(value==null || !value.matches("[1-9][0-9]{0,18}"))throw new IllegalArgumentException("消息标识不合法");
        return Long.parseLong(value);
    }
    public static String hash(String value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    private ReservationCodec() { }
}
