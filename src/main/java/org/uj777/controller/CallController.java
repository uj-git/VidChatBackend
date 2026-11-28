package org.uj777.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.uj777.dto.call.IceServersResponse;
import org.uj777.service.CallService;

@RestController
@RequestMapping("/calls")
@RequiredArgsConstructor
public class CallController {
    private final CallService callService;

    @GetMapping("/ice-servers")
    public ResponseEntity<IceServersResponse> getIceServers(Authentication authentication) {
        return ResponseEntity.ok(callService.getIceServers(authentication.getName()));
    }
}
