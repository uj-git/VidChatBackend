package org.uj777.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.uj777.dto.user.DeviceTokenRequest;
import org.uj777.dto.user.UpdateProfileRequest;
import org.uj777.dto.user.UserProfileResponse;
import org.uj777.service.UserService;

@RestController
@RequestMapping("/users")
@RequiredArgsConstructor
public class UserController {
    private final UserService userService;

    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> getMyProfile(Authentication authentication) {
        return ResponseEntity.ok(userService.getProfile(authentication.getName()));
    }

    @PutMapping("/me")
    public ResponseEntity<UserProfileResponse> updateMyProfile(
            Authentication authentication,
            @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(userService.updateProfile(authentication.getName(), request));
    }

    @PutMapping("/me/device-token")
    public ResponseEntity<Void> updateDeviceToken(
            Authentication authentication,
            @Valid @RequestBody DeviceTokenRequest request) {
        userService.updateDeviceToken(authentication.getName(), request.deviceToken());
        return ResponseEntity.noContent().build();
    }

    // the client calls this on logout so the device stops receiving pushes for an account no longer signed in on it
    @DeleteMapping("/me/device-token")
    public ResponseEntity<Void> clearDeviceToken(Authentication authentication) {
        userService.clearDeviceToken(authentication.getName());
        return ResponseEntity.noContent().build();
    }
}
