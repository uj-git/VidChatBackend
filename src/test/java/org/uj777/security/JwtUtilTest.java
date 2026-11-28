package org.uj777.security;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatNoException;

class JwtUtilTest {

    @Test
    void refusesToStartWithoutASecretOrWithAShortOne() {
        assertThatThrownBy(() -> withSecret(null).validateSecret()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
        assertThatThrownBy(() -> withSecret("").validateSecret()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> withSecret("x".repeat(31)).validateSecret()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void acceptsA32CharacterSecretAndRoundTripsATokenWithIt() {
        JwtUtil jwtUtil = withSecret("x".repeat(32));
        ReflectionTestUtils.setField(jwtUtil, "expirationMs", 60_000L);

        assertThatNoException().isThrownBy(jwtUtil::validateSecret);
        String token = jwtUtil.generateToken(1L, "+910000000001");
        assertThat(jwtUtil.isTokenValid(token)).isTrue();
        assertThat(jwtUtil.extractClaims(token).getSubject()).isEqualTo("+910000000001");
    }

    private JwtUtil withSecret(String secret) {
        JwtUtil jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", secret);
        return jwtUtil;
    }
}
