package com.agentforge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import com.agentforge.audit.AuditLogService;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.common.error.ApiException;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.model.ModelConnectionService;
import com.agentforge.model.Provider;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;

class SecurityHardeningTest extends AbstractIntegrationTest {

    @Autowired private ModelConnectionService modelConnectionService;
    @Autowired private ModelConnectionRepository modelConnectionRepository;
    @Autowired private CredentialCipher cipher;
    @Autowired private AuditLogService auditLogService;

    @Test
    void blocksSsrfCloudMetadataEvenForOllamaWhileAllowingLocalAndDockerHosts() {
        // Allowed for local Ollama
        assertThat(ModelConnectionService.validateBaseUrl(Provider.OLLAMA, "http://localhost:11434"))
                .isEqualTo("http://localhost:11434");
        assertThat(ModelConnectionService.validateBaseUrl(Provider.OLLAMA, "http://host.docker.internal:11434"))
                .isEqualTo("http://host.docker.internal:11434");

        // Blocked cloud metadata / link-local even for Ollama
        for (String blocked : new String[] {
                "http://169.254.169.254/latest/meta-data",
                "http://metadata.google.internal/computeMetadata/v1/",
                "http://2852039166/",
                "http://0xa9fea9fe/",
                "http://[fe80::1]:8080",
                "https://user:pass@api.openai.com/v1"
        }) {
            assertThatThrownBy(() -> ModelConnectionService.validateBaseUrl(Provider.OLLAMA, blocked))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Base URL");
        }

        // Blocked private/http URLs for cloud providers
        for (String blocked : new String[] {
                "http://api.openai.com/v1",
                "https://127.0.0.1/v1",
                "https://localhost/v1",
                "https://10.0.0.5/v1",
                "https://192.168.1.10/v1",
                "https://169.254.169.254/v1"
        }) {
            assertThatThrownBy(() -> ModelConnectionService.validateBaseUrl(Provider.OPENAI, blocked))
                    .isInstanceOf(ApiException.class);
        }
    }

    @Test
    void redactsCredentialsInStringsAndNestedMaps() {
        String raw = "Failed calling Authorization: Bearer abc.def.ghi with sk-proj-1234567890abcdef and AIzaSyD1234567890123456789012345 and api_key=supersecret";
        String scrubbed = CredentialRedactor.redact(raw);
        assertThat(scrubbed)
                .doesNotContain("abc.def.ghi")
                .doesNotContain("sk-proj-1234567890abcdef")
                .doesNotContain("AIzaSyD1234567890123456789012345")
                .doesNotContain("supersecret")
                .contains("[REDACTED]");

        Map<String, Object> clean = CredentialRedactor.redactMap(Map.of(
                "provider", "openai",
                "apiKey", "sk-secret",
                "nested", Map.of("x-goog-api-key", "AIza123", "note", "Bearer xyz123")));
        assertThat(clean.get("apiKey")).isEqualTo("[REDACTED]");
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) clean.get("nested");
        assertThat(nested.get("x-goog-api-key")).isEqualTo("[REDACTED]");
        assertThat(String.valueOf(nested.get("note"))).contains("[REDACTED]").doesNotContain("xyz123");
    }

    @Test
    void rateLimitsHighCostExecutionEndpoints() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(objectMapper, 5, 2);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/orchestrations/delegate");
            req.setRemoteAddr("198.51.100.7");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).isEqualTo(200);
        }

        MockHttpServletRequest blocked = new MockHttpServletRequest("POST", "/api/v1/orchestrations/delegate");
        blocked.setRemoteAddr("198.51.100.7");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blocked, blockedRes, new MockFilterChain());
        assertThat(blockedRes.getStatus()).isEqualTo(429);
        assertThat(blockedRes.getHeader("Retry-After")).isNotBlank();
        assertThat(blockedRes.getContentAsString()).contains("rate_limited");
    }

    @Test
    void encryptsKeysAtRestWritesRedactedAuditLogsAndEnforcesAdminAccess() throws Exception {
        AuthResponse owner = register(uniqueEmail("sec-owner"));
        AuthResponse member = register(uniqueEmail("sec-member"));
        AuthResponse stranger = register(uniqueEmail("sec-stranger"));
        WorkspaceResponse ws = createWorkspace(owner.accessToken(), "Security WS");
        addMember(owner.accessToken(), ws.id(), member.user().email(), "MEMBER");

        String secretKey = "sk-test-1234567890abcdef";
        MvcResult createRes = postJson("/api/v1/models", Map.of(
                        "workspaceId", ws.id(),
                        "name", "OpenAI Prod",
                        "provider", "openai",
                        "apiKey", secretKey),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hasApiKey").value(true))
                .andReturn();
        String responseBody = bodyOf(createRes);
        assertThat(responseBody).doesNotContain(secretKey);

        UUID connId = UUID.fromString(objectMapper.readTree(responseBody).get("id").asText());
        ModelConnection saved = modelConnectionRepository.findById(connId).orElseThrow();
        assertThat(saved.getApiKeyCiphertext()).isNotBlank().isNotEqualTo(secretKey);
        assertThat(cipher.decrypt(saved.getApiKeyCiphertext())).isEqualTo(secretKey);

        // Audit log contains event with NO secret leaked
        auditLogService.record(ws.id(), owner.user().id(), "SECURITY_CHECK", "TEST", "1", "OK",
                "Checked Bearer topsecret123", Map.of("apiKey", secretKey, "ok", true));

        MvcResult auditRes = mockMvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", ws.id().toString())
                        .header("Authorization", "Bearer " + owner.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].action").value("SECURITY_CHECK"))
                .andReturn();
        String auditBody = bodyOf(auditRes);
        assertThat(auditBody).doesNotContain(secretKey).doesNotContain("topsecret123").contains("[REDACTED]");

        // MEMBER and stranger cannot read admin-only audit logs
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", ws.id().toString())
                        .header("Authorization", "Bearer " + member.accessToken()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", ws.id().toString())
                        .header("Authorization", "Bearer " + stranger.accessToken()))
                .andExpect(status().isForbidden());
    }
}
