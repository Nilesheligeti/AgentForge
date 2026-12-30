package com.agentforge.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.auth.dto.LoginRequest;
import com.agentforge.auth.dto.LogoutRequest;
import com.agentforge.auth.dto.RefreshRequest;
import com.agentforge.auth.dto.RegisterRequest;
import com.agentforge.common.error.ApiException;
import com.agentforge.security.JwtService;
import com.agentforge.user.User;
import com.agentforge.user.UserRepository;
import com.agentforge.user.dto.UserResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registration, login, refresh-token rotation and logout.
 * Refresh tokens are opaque random values. The database stores only their SHA-256 hash.
 * When a revoked refresh token is presented again, all active refresh tokens of that user are revoked.
 */
@Service
public class AuthService {

    private static final int REFRESH_TOKEN_BYTES = 32;

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final long refreshTokenTtlDays;
    private final SecureRandom secureRandom = new SecureRandom();
    /** Used to keep login timing similar when the email does not exist. */
    private final String dummyPasswordHash;

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            @Value("${app.auth.refresh-token-ttl-days:7}") long refreshTokenTtlDays) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.refreshTokenTtlDays = refreshTokenTtlDays;
        this.dummyPasswordHash = passwordEncoder.encode("agentforge-dummy-password");
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmail(email)) {
            throw ApiException.conflict("email_taken", "Email is already registered");
        }

        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setDisplayName(request.displayName().trim());
        user.setEnabled(true);
        try {
            user = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent registrations with the same email.
            throw ApiException.conflict("email_taken", "Email is already registered");
        }
        return issueTokenPair(user);
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        User user = userRepository.findByEmail(email).orElse(null);

        if (user == null) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            throw invalidCredentials();
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw invalidCredentials();
        }
        if (!user.isEnabled()) {
            throw ApiException.unauthorized("account_disabled", "This account is disabled");
        }
        return issueTokenPair(user);
    }

    // Revocations made before an ApiException (token reuse, expiry) must persist.
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse refresh(RefreshRequest request) {
        String hash = sha256Hex(request.refreshToken());
        RefreshToken stored = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(AuthService::invalidRefreshToken);

        Instant now = Instant.now();
        if (stored.getRevokedAt() != null) {
            // Token reuse: revoke every active token for this user.
            refreshTokenRepository.revokeAllActiveForUser(stored.getUserId(), now);
            throw invalidRefreshToken();
        }
        if (stored.getExpiresAt().isBefore(now)) {
            stored.setRevokedAt(now);
            refreshTokenRepository.save(stored);
            throw invalidRefreshToken();
        }

        User user = userRepository.findById(stored.getUserId())
                .orElseThrow(AuthService::invalidRefreshToken);
        if (!user.isEnabled()) {
            throw ApiException.unauthorized("account_disabled", "This account is disabled");
        }

        // Rotate: revoke the presented token and issue a new pair.
        stored.setRevokedAt(now);
        refreshTokenRepository.save(stored);
        return issueTokenPair(user);
    }

    @Transactional
    public void logout(UUID userId, LogoutRequest request) {
        String hash = sha256Hex(request.refreshToken());
        refreshTokenRepository.findByTokenHash(hash).ifPresent(stored -> {
            if (stored.getUserId().equals(userId) && stored.getRevokedAt() == null) {
                stored.setRevokedAt(Instant.now());
                refreshTokenRepository.save(stored);
            }
        });
    }

    @Transactional(readOnly = true)
    public UserResponse currentUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Authentication is required"));
        return UserResponse.from(user);
    }

    private AuthResponse issueTokenPair(User user) {
        Instant now = Instant.now();
        String refreshTokenRaw = generateRefreshToken();

        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setUserId(user.getId());
        refreshToken.setTokenHash(sha256Hex(refreshTokenRaw));
        refreshToken.setExpiresAt(now.plus(refreshTokenTtlDays, ChronoUnit.DAYS));
        refreshTokenRepository.save(refreshToken);

        String accessToken = jwtService.generateAccessToken(user.getId(), user.getEmail());
        return new AuthResponse(
                UserResponse.from(user),
                "Bearer",
                accessToken,
                refreshTokenRaw,
                jwtService.getAccessTtlSeconds());
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("invalid_credentials", "Invalid email or password");
    }

    private static ApiException invalidRefreshToken() {
        return ApiException.unauthorized("invalid_refresh_token", "Refresh token is invalid or expired");
    }
}
