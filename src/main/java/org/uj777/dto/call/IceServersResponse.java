package org.uj777.dto.call;

import java.util.List;

public record IceServersResponse(
        List<IceServer> iceServers,
        // lifetime of the TURN credentials in iceServers; null when only STUN is configured.
        // Clients should fetch again before starting a call once this has elapsed.
        Long ttlSeconds
) {}
