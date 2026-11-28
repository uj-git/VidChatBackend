package org.uj777.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.uj777.dto.presence.PresenceResponse;
import org.uj777.service.PresenceService;

@RestController
@RequestMapping("/presence")
@RequiredArgsConstructor
public class PresenceController {
    private final PresenceService presenceService;

    @GetMapping("/{phoneNumber}")
    public ResponseEntity<PresenceResponse> getPresence(Authentication authentication, @PathVariable String phoneNumber) {
        return ResponseEntity.ok(presenceService.getPresence(authentication.getName(), phoneNumber));
    }
}
