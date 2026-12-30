package com.agentforge.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.user.User;
import com.agentforge.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

class AuthControllerTest extends AbstractIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Test
    void registerCreatesUserAndReturnsWorkingTokens() throws Exception {
        String email = uniqueEmail("register");
        MvcResult result = postJson("/api/v1/auth/register", Map.of(
                        "email", email,
                        "password", "Password123!",
                        "displayName", "Ada Lovelace"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.expiresInSeconds").value(900))
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.displayName").value("Ada Lovelace"))
                .andExpect(jsonPath("$.user.password").doesNotExist())
                .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
                .andReturn();

        AuthResponse auth = readBody(result, AuthResponse.class);
        User stored = userRepository.findByEmail(email).orElseThrow();
        assertThat(stored.getPasswordHash()).isNotEqualTo("Password123!").startsWith("$2");

        getJson("/api/v1/auth/me", auth.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        getJson("/api/v1/users/me", auth.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(stored.getId().toString()));
    }

    @Test
    void registerRejectsDuplicateEmailCaseInsensitive() throws Exception {
        String email = uniqueEmail("duplicate");
        register(email);

        postJson("/api/v1/auth/register", Map.of(
                "email", email.toUpperCase(),
                "password", "Password123!",
                "displayName", "Second User"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("email_taken"));
    }

    @Test
    void registerRejectsInvalidInput() throws Exception {
        postJson("/api/v1/auth/register", Map.of(
                "email", "not-an-email",
                "password", "short",
                "displayName", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"))
                .andExpect(jsonPath("$.details.email").exists())
                .andExpect(jsonPath("$.details.password").exists())
                .andExpect(jsonPath("$.details.displayName").exists());
    }

    @Test
    void loginSucceedsWithValidCredentials() throws Exception {
        String email = uniqueEmail("login");
        register(email, "Password123!", "Grace Hopper");

        postJson("/api/v1/auth/login", Map.of("email", email, "password", "Password123!"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.displayName").value("Grace Hopper"));
    }

    @Test
    void loginRejectsWrongPasswordAndUnknownEmail() throws Exception {
        String email = uniqueEmail("wrongpass");
        register(email);

        postJson("/api/v1/auth/login", Map.of("email", email, "password", "NotThePassword1!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        postJson("/api/v1/auth/login", Map.of(
                "email", uniqueEmail("missing"), "password", "Password123!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"));
    }

    @Test
    void refreshRotatesTokenAndReuseRevokesFamily() throws Exception {
        AuthResponse auth = register(uniqueEmail("refresh"));

        MvcResult refreshResult = postJson("/api/v1/auth/refresh", Map.of("refreshToken", auth.refreshToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andReturn();
        AuthResponse rotated = readBody(refreshResult, AuthResponse.class);
        assertThat(rotated.refreshToken()).isNotEqualTo(auth.refreshToken());

        // The old token is revoked. Presenting it again revokes all active tokens of the user.
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", auth.refreshToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_refresh_token"));

        postJson("/api/v1/auth/refresh", Map.of("refreshToken", rotated.refreshToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_refresh_token"));
    }

    @Test
    void refreshRejectsUnknownToken() throws Exception {
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", "not-a-real-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_refresh_token"));
    }

    @Test
    void logoutRevokesRefreshToken() throws Exception {
        AuthResponse auth = register(uniqueEmail("logout"));

        postJson("/api/v1/auth/logout", Map.of("refreshToken", auth.refreshToken()), auth.accessToken())
                .andExpect(status().isNoContent());

        postJson("/api/v1/auth/refresh", Map.of("refreshToken", auth.refreshToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_refresh_token"));
    }

    @Test
    void logoutRequiresAuthentication() throws Exception {
        postJson("/api/v1/auth/logout", Map.of("refreshToken", "any-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void currentUserEndpointRequiresAuthentication() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void accessTokenOfTamperedValueIsRejected() throws Exception {
        AuthResponse auth = register(uniqueEmail("tampered"));
        String tampered = auth.accessToken().substring(0, auth.accessToken().length() - 2) + "xx";

        getJson("/api/v1/auth/me", tampered)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void userCanUpdateDisplayName() throws Exception {
        AuthResponse auth = register(uniqueEmail("profile"));

        patchJson("/api/v1/users/me", Map.of("displayName", "New Name"), auth.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New Name"));

        getJson("/api/v1/users/me", auth.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New Name"));
    }
}
