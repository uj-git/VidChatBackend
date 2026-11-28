package org.uj777.service;

import org.uj777.dto.call.IceServersResponse;

public interface CallService {
    IceServersResponse getIceServers(String phoneNumber);
}
