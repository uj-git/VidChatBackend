package org.uj777.dto.call;

import java.util.List;

public record IceServer(
        List<String> urls,
        String username,
        String credential
) {}
