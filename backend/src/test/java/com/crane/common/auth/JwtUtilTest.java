package com.crane.common.auth;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 令牌有效期回归：显式有效期用于管理员短时效令牌，缺省有效期用于移动端；
 * 绑定凭据保持 10 分钟且不可当业务令牌使用。
 */
class JwtUtilTest {

    private JwtUtil newJwtUtil() {
        JwtUtil jwt = new JwtUtil();
        ReflectionTestUtils.setField(jwt, "secret", "unit-test-secret-0123456789abcdef0123456789abcdef");
        ReflectionTestUtils.setField(jwt, "expireHours", 720L);
        ReflectionTestUtils.setField(jwt, "bindTicketMinutes", 10L);
        return jwt;
    }

    @Test
    void 管理员令牌按显式有效期12小时签发() {
        JwtUtil jwt = newJwtUtil();
        Claims claims = jwt.parse(jwt.createToken(1L, "ADMIN", 12L));

        long ttlMs = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
        assertEquals(TimeUnit.HOURS.toMillis(12), ttlMs);
        assertEquals("access", claims.get("typ", String.class));
        assertEquals("ADMIN", claims.get("role", String.class));
    }

    @Test
    void 缺省有效期保持30天() {
        JwtUtil jwt = newJwtUtil();
        Claims claims = jwt.parse(jwt.createToken(2L, "DRIVER"));

        long ttlMs = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
        assertEquals(TimeUnit.HOURS.toMillis(720), ttlMs);
    }

    @Test
    void 绑定凭据有效期为10分钟且类型为bind() {
        JwtUtil jwt = newJwtUtil();
        Claims claims = jwt.parse(jwt.createBindTicket("openid", null));

        long ttlMs = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
        assertEquals(TimeUnit.MINUTES.toMillis(10), ttlMs);
        assertTrue(jwt.isBindTicket(claims));
    }
}
