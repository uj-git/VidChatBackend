package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.uj777.dto.presence.PresenceResponse;
import org.uj777.service.PresenceService;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class PresenceServiceImpl implements PresenceService {

    private static final String ONLINE_KEY_PREFIX = "presence:online:";
    private static final String LAST_SEEN_KEY_PREFIX = "presence:lastseen:";

    private final StringRedisTemplate redisTemplate;

    @Override
    public void markOnline(String phoneNumber) {
        redisTemplate.opsForValue().set(ONLINE_KEY_PREFIX + phoneNumber, "1");
    }

    @Override
    public void markOffline(String phoneNumber) {
        redisTemplate.delete(ONLINE_KEY_PREFIX + phoneNumber);
        redisTemplate.opsForValue().set(LAST_SEEN_KEY_PREFIX + phoneNumber, Instant.now().toString());
    }

    @Override
    public PresenceResponse getPresence(String phoneNumber) {
        boolean online = Boolean.TRUE.equals(redisTemplate.hasKey(ONLINE_KEY_PREFIX + phoneNumber));
        String lastSeenRaw = redisTemplate.opsForValue().get(LAST_SEEN_KEY_PREFIX + phoneNumber);
        Instant lastSeenAt = lastSeenRaw != null ? Instant.parse(lastSeenRaw) : null;
        return new PresenceResponse(phoneNumber, online, lastSeenAt);
    }
}
