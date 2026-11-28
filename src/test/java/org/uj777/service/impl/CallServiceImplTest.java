package org.uj777.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.uj777.dto.call.IceServer;
import org.uj777.dto.call.IceServersResponse;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class CallServiceImplTest {

    private static final String PHONE = "+910000000001";
    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);

    @Test
    void turnCredentialsFollowTheCoturnRestScheme() {
        CallServiceImpl service = configured("stun:stun.example:3478", "turn:turn.example:3478?transport=udp, turns:turn.example:5349", "s3cret-turn");

        IceServersResponse response = service.getIceServers(PHONE, NOW);

        assertThat(response.ttlSeconds()).isEqualTo(3600L);
        assertThat(response.iceServers()).hasSize(2);
        IceServer turn = response.iceServers().get(1);
        assertThat(turn.urls()).containsExactly("turn:turn.example:3478?transport=udp", "turns:turn.example:5349");
        assertThat(turn.username()).isEqualTo("1700003600:" + PHONE);
        // base64(HMAC-SHA1("s3cret-turn", "1700003600:+910000000001")), computed independently with Python's hmac module
        assertThat(turn.credential()).isEqualTo("J4rdMnxTDLOB/JO6wEH2frtHeW8=");
    }

    @Test
    void withoutASecretOrUrlsOnlyStunIsReturned() {
        IceServersResponse noSecret = configured("stun:stun.example:3478", "turn:turn.example:3478", "").getIceServers(PHONE, NOW);
        IceServersResponse noUrls = configured("stun:stun.example:3478", "", "s3cret").getIceServers(PHONE, NOW);

        assertThat(noSecret.iceServers()).extracting(IceServer::username).containsExactly((String) null);
        assertThat(noSecret.ttlSeconds()).isNull();
        assertThat(noUrls.iceServers()).hasSize(1);
    }

    private CallServiceImpl configured(String stun, String turn, String secret) {
        CallServiceImpl service = new CallServiceImpl();
        ReflectionTestUtils.setField(service, "stunUrlsRaw", stun);
        ReflectionTestUtils.setField(service, "turnUrlsRaw", turn);
        ReflectionTestUtils.setField(service, "turnSecret", secret);
        ReflectionTestUtils.setField(service, "turnCredentialTtlSeconds", 3600L);
        return service;
    }
}
