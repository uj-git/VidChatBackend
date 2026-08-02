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

        if (request.username() != null && !request.username().equals(user.getUsername())
                && userRepository.existsByUsername(request.username())) {
            throw new IllegalArgumentException("Username already taken");
        }
        if (!request.email().equals(user.getEmail()) && userRepository.existsByEmail(request.email())) {
            throw new IllegalArgumentException("Email already in use");
        }

        user.setEmail(request.email());
        user.setUsername(request.username());
        user.setDisplayName(request.displayName());

        return toResponse(userRepository.save(user));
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