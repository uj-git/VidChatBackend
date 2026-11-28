package org.uj777.service;

import org.uj777.dto.presence.PresenceResponse;

import java.util.Collection;

public interface PresenceService {
    void markOnline(String phoneNumber);
    void markOffline(String phoneNumber);
    void refreshOnline(Collection<String> phoneNumbers);
    PresenceResponse getPresence(String viewerPhoneNumber, String phoneNumber);
}
