package org.uj777.websocket;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.uj777.service.PresenceService;

// Re-arms the presence:online TTL for every socket this instance holds open. If the process dies, the refresh
// stops and every key it owned expires within presence.online-ttl-seconds instead of lingering forever.
@Component
@RequiredArgsConstructor
public class PresenceHeartbeat {

    private final WebSocketSessionRegistry sessionRegistry;
    private final PresenceService presenceService;

    @Scheduled(fixedRateString = "${presence.refresh-interval-ms:30000}")
    public void refresh() {
        presenceService.refreshOnline(sessionRegistry.onlinePhoneNumbers());
    }
}
