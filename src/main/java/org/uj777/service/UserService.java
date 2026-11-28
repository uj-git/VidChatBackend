package org.uj777.service;

import org.uj777.dto.user.LoginRequest;
import org.uj777.dto.user.UpdateProfileRequest;
import org.uj777.dto.user.UserProfileResponse;

public interface UserService {
    UserProfileResponse getProfile(String number);
    UserProfileResponse updateProfile(String phoneNumber, UpdateProfileRequest request);
    void updateDeviceToken(String phoneNumber, String deviceToken);
    void clearDeviceToken(String phoneNumber);
    boolean isRegistered(String phoneNumber);
}

