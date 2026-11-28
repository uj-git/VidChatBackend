package org.uj777.service.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.uj777.dto.call.IceServer;
import org.uj777.dto.call.IceServersResponse;
import org.uj777.service.CallService;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

// TURN credentials use coturn's REST-API scheme (use-auth-secret / static-auth-secret): the server and coturn share
// a secret, and every credential is derived from it and expires on its own. Nothing per-user is stored, and a
// leaked credential is only good until its expiry -- unlike one static TURN username/password baked into every client.
@Service
public class CallServiceImpl implements CallService {

    @Value("${webrtc.stun-urls:}")
    private String stunUrlsRaw;

    @Value("${webrtc.turn-urls:}")
    private String turnUrlsRaw;

    @Value("${webrtc.turn-secret:}")
    private String turnSecret;

    @Value("${webrtc.turn-credential-ttl-seconds:3600}")
    private long turnCredentialTtlSeconds;

    @Override
    public IceServersResponse getIceServers(String phoneNumber) {
        return getIceServers(phoneNumber, Instant.now());
    }

    IceServersResponse getIceServers(String phoneNumber, Instant now) {
        List<IceServer> servers = new ArrayList<>();
        List<String> stunUrls = split(stunUrlsRaw);
        if (!stunUrls.isEmpty()) {
            servers.add(new IceServer(stunUrls, null, null));
        }

        List<String> turnUrls = split(turnUrlsRaw);
        if (turnUrls.isEmpty() || turnSecret.isBlank()) {
            return new IceServersResponse(servers, null);
        }

        // username = "<expiry unix seconds>:<user>"; coturn rejects it once the expiry has passed
        String username = (now.getEpochSecond() + turnCredentialTtlSeconds) + ":" + phoneNumber;
        servers.add(new IceServer(turnUrls, username, hmacSha1Base64(turnSecret, username)));
        return new IceServersResponse(servers, turnCredentialTtlSeconds);
    }

    private static String hmacSha1Base64(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 is a required JCA algorithm", e);
        }
    }

    private static List<String> split(String raw) {
        return Arrays.stream(raw.split(",")).map(String::trim).filter(url -> !url.isEmpty()).toList();
    }
}
