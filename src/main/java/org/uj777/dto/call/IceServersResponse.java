package org.uj777.dto.call;

import java.util.List;

public record IceServersResponse(
        List<IceServer> iceServers
) {}
