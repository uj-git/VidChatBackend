package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.uj777.dto.user.UpdateProfileRequest;
import org.uj777.dto.user.UserProfileResponse;
import org.uj777.entity.User;
import org.uj777.repository.UserRepository;
import org.uj777.service.UserService;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;

    @Override
    public UserProfileResponse getProfile(String phoneNumber) {
        return toResponse(findUserOrThrow(phoneNumber));
    }

    @Override
    public UserProfileResponse updateProfile(String phoneNumber, UpdateProfileRequest request) {
        User user = findUserOrThrow(phoneNumber);

        if (!request.email().equals(user.getEmail()) && userRepository.existsByEmail(request.email())) {
            throw new IllegalArgumentException("Email already in use");
        }

        user.setEmail(request.email());
        user.setDisplayName(request.displayName());
        return toResponse(userRepository.save(user));
    }

    @Override
    public void updateDeviceToken(String phoneNumber, String deviceToken) {
        User user = findUserOrThrow(phoneNumber);
        user.setDeviceToken(deviceToken);
        userRepository.save(user);
    }

    @Override
    public void clearDeviceToken(String phoneNumber) {
        User user = findUserOrThrow(phoneNumber);
        user.setDeviceToken(null);
        userRepository.save(user);
    }

    @Override
    public boolean isRegistered(String phoneNumber) {
        return userRepository.existsByPhoneNumber(phoneNumber);
    }

    private User findUserOrThrow(String phoneNumber) {
        return userRepository.findByPhoneNumber(phoneNumber)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
    }

    private UserProfileResponse toResponse(User user) {
        return new UserProfileResponse(
                user.getId(), user.getPhoneNumber(), user.getEmail(),
                user.getUsername(), user.getDisplayName(), user.getCreatedAt()
        );
    }
}