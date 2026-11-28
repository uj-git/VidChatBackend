package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.uj777.dto.presence.PresenceResponse;
import org.uj777.service.ContactService;
import org.uj777.service.PresenceService;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

@Service
@RequiredArgsConstructor
public class PresenceServiceImpl implements PresenceService {

    private static final String ONLINE_KEY_PREFIX = "presence:online:";
    private static final String LAST_SEEN_KEY_PREFIX = "presence:lastseen:";

    private final StringRedisTemplate redisTemplate;
    private final ContactService contactService;

    // The online key expires on its own unless PresenceHeartbeat keeps refreshing it, so a crashed or killed
    // server can't leave its users "online" forever. Must comfortably exceed presence.refresh-interval-ms.
    @Value("${presence.online-ttl-seconds:90}")
    private long onlineTtlSeconds;

    @Override
    public void markOnline(String phoneNumber) {
        redisTemplate.opsForValue().set(ONLINE_KEY_PREFIX + phoneNumber, "1", Duration.ofSeconds(onlineTtlSeconds));
    }

    @Override
    public void markOffline(String phoneNumber) {
        redisTemplate.delete(ONLINE_KEY_PREFIX + phoneNumber);
        redisTemplate.opsForValue().set(LAST_SEEN_KEY_PREFIX + phoneNumber, Instant.now().toString());
    }

    @Override
    public void refreshOnline(Collection<String> phoneNumbers) {
        phoneNumbers.forEach(this::markOnline);
    }

    @Override
    public PresenceResponse getPresence(String viewerPhoneNumber, String phoneNumber) {
        // presence is only for people you've added; otherwise any account could poll any number's online status
        if (!viewerPhoneNumber.equals(phoneNumber) && !contactService.isContact(viewerPhoneNumber, phoneNumber)) {
            throw new AccessDeniedException("Presence is only available for your contacts");
        }
        // someone who blocked the viewer looks like a user who has never been online: no online flag, no last seen
        if (contactService.isBlockedBy(phoneNumber, viewerPhoneNumber)) {
            return new PresenceResponse(phoneNumber, false, null);
        }
        boolean online = Boolean.TRUE.equals(redisTemplate.hasKey(ONLINE_KEY_PREFIX + phoneNumber));
        String lastSeenRaw = redisTemplate.opsForValue().get(LAST_SEEN_KEY_PREFIX + phoneNumber);
        Instant lastSeenAt = lastSeenRaw != null ? Instant.parse(lastSeenRaw) : null;
        return new PresenceResponse(phoneNumber, online, lastSeenAt);
    }
}
