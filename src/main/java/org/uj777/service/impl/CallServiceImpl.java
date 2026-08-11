package org.uj777.service.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.uj777.dto.call.IceServer;
import org.uj777.dto.call.IceServersResponse;
import org.uj777.service.CallService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Service
public class CallServiceImpl implements CallService {

    @Value("${webrtc.stun-servers:}")
    private String stunServersRaw;

    @Value("${webrtc.turn-servers:}")
    private String turnServersRaw;

    @Value("${webrtc.turn-username:}")
    private String turnUsername;

    @Value("${webrtc.turn-credential:}")
    private String turnCredential;

    @Override
    public IceServersResponse getIceServers() {
        List<IceServer> servers = new ArrayList<>();

        if (!stunServersRaw.isBlank()) {
            servers.add(new IceServer(Arrays.asList(stunServersRaw.split(",")), null, null));
        }

        if (!turnServersRaw.isBlank()) {
            servers.add(new IceServer(Arrays.asList(turnServersRaw.split(",")), turnUsername, turnCredential));
        }

        return new IceServersResponse(servers);
    }
}
