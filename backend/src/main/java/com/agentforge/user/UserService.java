package com.agentforge.user;

import java.util.UUID;

import com.agentforge.common.error.ApiException;
import com.agentforge.user.dto.UpdateProfileRequest;
import com.agentforge.user.dto.UserResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private final UserRepository userRepository;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(UUID userId) {
        return UserResponse.from(requireUser(userId));
    }

    @Transactional
    public UserResponse updateProfile(UUID userId, UpdateProfileRequest request) {
        User user = requireUser(userId);
        String displayName = request.displayName().trim();
        if (displayName.isEmpty()) {
            throw ApiException.badRequest("validation_error", "Display name must not be blank");
        }
        user.setDisplayName(displayName);
        return UserResponse.from(userRepository.save(user));
    }

    private User requireUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Authentication is required"));
    }
}
