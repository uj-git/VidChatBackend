package org.uj777.service;

import org.uj777.dto.presence.PresenceResponse;

public interface PresenceService {
    void markOnline(String phoneNumber);
    void markOffline(String phoneNumber);
    PresenceResponse getPresence(String phoneNumber);
}
