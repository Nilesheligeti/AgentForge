package com.agentforge.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.security.CredentialCipher;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

class ModelConnectionControllerTest extends AbstractIntegrationTest {

    private static final String FIRST_SECRET = "sk-test-secret-12345";
    private static final String SECOND_SECRET = "sk-second-secret-67890";

    @Autowired
    private ModelConnectionRepository modelConnectionRepository;

    @Autowired
    private CredentialCipher credentialCipher;

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("models"));
    }

    private Map<String, Object> openAiBody(String name, String apiKey) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("provider", "openai");
        body.put("baseUrl", "https://api.openai.com/v1");
        body.put("defaultModel", "gpt-4o-mini");
        if (apiKey != null) {
            body.put("apiKey", apiKey);
        }
        return body;
    }

    @Test
    void createEncryptsApiKeyAndNeverReturnsIt() throws Exception {
        MvcResult result = postJson("/api/v1/models", openAiBody("OpenAI Prod", FIRST_SECRET), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("OpenAI Prod"))
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.defaultModel").value("gpt-4o-mini"))
                .andExpect(jsonPath("$.hasApiKey").value(true))
                .andExpect(jsonPath("$.apiKey").doesNotExist())
                .andExpect(jsonPath("$.apiKeyCiphertext").doesNotExist())
                .andReturn();

        String responseBody = bodyOf(result);
        assertThat(responseBody).doesNotContain(FIRST_SECRET);
        UUID connectionId = UUID.fromString(objectMapper.readTree(responseBody).get("id").asText());

        ModelConnection stored = modelConnectionRepository.findById(connectionId).orElseThrow();
        assertThat(stored.getApiKeyCiphertext())
                .isNotNull()
                .isNotEqualTo(FIRST_SECRET)
                .doesNotContain(FIRST_SECRET);
        assertThat(credentialCipher.decrypt(stored.getApiKeyCiphertext())).isEqualTo(FIRST_SECRET);

        String listBody = getJson("/api/v1/models?workspaceId=" + workspace.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].hasApiKey").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(listBody).doesNotContain(FIRST_SECRET).doesNotContain(stored.getApiKeyCiphertext());

        String getBody = getJson("/api/v1/models/" + connectionId, owner.accessToken())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(getBody).doesNotContain(FIRST_SECRET).doesNotContain(stored.getApiKeyCiphertext());
    }

    @Test
    void updateRotatesKeepsAndClearsApiKey() throws Exception {
        MvcResult result = postJson("/api/v1/models", openAiBody("Rotate Me", FIRST_SECRET), owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID connectionId = UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
        String firstCiphertext = modelConnectionRepository.findById(connectionId).orElseThrow()
                .getApiKeyCiphertext();

        // Replace the key.
        String rotateBody = patchJson("/api/v1/models/" + connectionId,
                Map.of("apiKey", SECOND_SECRET), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasApiKey").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(rotateBody).doesNotContain(SECOND_SECRET);
        ModelConnection afterRotate = modelConnectionRepository.findById(connectionId).orElseThrow();
        assertThat(afterRotate.getApiKeyCiphertext()).isNotEqualTo(firstCiphertext);
        assertThat(credentialCipher.decrypt(afterRotate.getApiKeyCiphertext())).isEqualTo(SECOND_SECRET);

        // A patch without apiKey keeps the stored credential.
        patchJson("/api/v1/models/" + connectionId,
                Map.of("defaultModel", "gpt-4.1-mini"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultModel").value("gpt-4.1-mini"))
                .andExpect(jsonPath("$.hasApiKey").value(true));
        ModelConnection afterKeep = modelConnectionRepository.findById(connectionId).orElseThrow();
        assertThat(afterKeep.getApiKeyCiphertext()).isEqualTo(afterRotate.getApiKeyCiphertext());

        // A blank apiKey removes the stored credential.
        patchJson("/api/v1/models/" + connectionId,
                Map.of("apiKey", ""), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasApiKey").value(false));
        ModelConnection afterClear = modelConnectionRepository.findById(connectionId).orElseThrow();
        assertThat(afterClear.getApiKeyCiphertext()).isNull();
    }

    @Test
    void ollamaMetadataWorksWithoutApiKey() throws Exception {
        postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Local Ollama",
                        "provider", "ollama",
                        "baseUrl", "http://localhost:11434",
                        "defaultModel", "qwen2.5:3b"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.provider").value("ollama"))
                .andExpect(jsonPath("$.baseUrl").value("http://localhost:11434"))
                .andExpect(jsonPath("$.defaultModel").value("qwen2.5:3b"))
                .andExpect(jsonPath("$.hasApiKey").value(false));

        // Gemini metadata is also supported.
        postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Gemini Prod",
                        "provider", "gemini",
                        "defaultModel", "gemini-2.0-flash"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.provider").value("gemini"))
                .andExpect(jsonPath("$.hasApiKey").value(false));
    }

    @Test
    void validationRejectsBadBaseUrlProviderAndDuplicateName() throws Exception {
        postJson("/api/v1/models", openAiBody("dup-connection", null), owner.accessToken())
                .andExpect(status().isCreated());
        postJson("/api/v1/models", openAiBody("dup-connection", null), owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("model_connection_exists"));

        Map<String, Object> badUrl = openAiBody("bad-url", null);
        badUrl.put("baseUrl", "ftp://example.com");
        postJson("/api/v1/models", badUrl, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_base_url"));

        Map<String, Object> badProvider = openAiBody("bad-provider", null);
        badProvider.put("provider", "anthropic");
        postJson("/api/v1/models", badProvider, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));

        // SSRF protection: cloud connections must use HTTPS and public addresses.
        String[] blockedUrls = {
                "http://api.openai.com/v1",
                "https://127.0.0.1/v1",
                "https://localhost/v1",
                "https://localhost./v1",
                "https://127.1/v1",
                "https://2130706433/v1",
                "https://169.254.169.254/latest",
                "https://10.0.0.5/v1",
                "https://192.168.1.10/v1",
                "https://[::1]/v1",
                "https://[::ffff:127.0.0.1]/v1",
                "https://metadata.google.internal/v1",
                "https://user:pass@api.openai.com/v1"};
        for (int i = 0; i < blockedUrls.length; i++) {
            Map<String, Object> ssrf = openAiBody("ssrf-" + i, null);
            ssrf.put("baseUrl", blockedUrls[i]);
            postJson("/api/v1/models", ssrf, owner.accessToken())
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_base_url"));
        }

        // Public domains that start with fc/fd or are IPv4 literals stay allowed.
        String[] allowedUrls = {
                "https://fc.example.com/v1",
                "https://fd.example.com/v1",
                "https://8.8.8.8/v1"};
        for (int i = 0; i < allowedUrls.length; i++) {
            Map<String, Object> ok = openAiBody("public-" + i, null);
            ok.put("baseUrl", allowedUrls[i]);
            postJson("/api/v1/models", ok, owner.accessToken())
                    .andExpect(status().isCreated());
        }

        // Ollama stays allowed on local and private addresses.
        postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Ollama Private",
                        "provider", "ollama",
                        "baseUrl", "http://192.168.1.20:11434"),
                owner.accessToken())
                .andExpect(status().isCreated());

        Map<String, Object> missingName = openAiBody("x", null);
        missingName.remove("name");
        postJson("/api/v1/models", missingName, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.name").exists());
    }

    @Test
    void permissionsAreEnforcedForMembersViewersAndOutsiders() throws Exception {
        String adminEmail = uniqueEmail("admin");
        AuthResponse admin = register(adminEmail);
        addMember(owner.accessToken(), workspace.id(), adminEmail, "ADMIN");
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        AuthResponse outsider = register(uniqueEmail("outsider"));

        // ADMIN can manage model connections.
        MvcResult adminResult = postJson("/api/v1/models",
                openAiBody("Admin Connection", FIRST_SECRET), admin.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID connectionId = UUID.fromString(objectMapper.readTree(bodyOf(adminResult)).get("id").asText());
        patchJson("/api/v1/models/" + connectionId,
                Map.of("defaultModel", "gpt-4.1-mini"), admin.accessToken())
                .andExpect(status().isOk());

        // MEMBER can read only.
        getJson("/api/v1/models?workspaceId=" + workspace.id(), member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        getJson("/api/v1/models/" + connectionId, member.accessToken())
                .andExpect(status().isOk());
        postJson("/api/v1/models", openAiBody("Member Connection", null), member.accessToken())
                .andExpect(status().isForbidden());
        patchJson("/api/v1/models/" + connectionId,
                Map.of("name", "Member Rename"), member.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/models/" + connectionId, member.accessToken())
                .andExpect(status().isForbidden());

        // Outsider has no access at all.
        getJson("/api/v1/models?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/models/" + connectionId, outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/models", openAiBody("Outsider Connection", null), outsider.accessToken())
                .andExpect(status().isForbidden());
        patchJson("/api/v1/models/" + connectionId,
                Map.of("name", "Outsider Rename"), outsider.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/models/" + connectionId, outsider.accessToken())
                .andExpect(status().isForbidden());

        // ADMIN can delete. The connection is gone.
        deleteJson("/api/v1/models/" + connectionId, admin.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/models/" + connectionId, owner.accessToken())
                .andExpect(status().isNotFound());
    }

    @Test
    void deletingConnectionUnlinksAgents() throws Exception {
        MvcResult connectionResult = postJson("/api/v1/models",
                openAiBody("Linked Connection", FIRST_SECRET), owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID connectionId = UUID.fromString(objectMapper.readTree(bodyOf(connectionResult)).get("id").asText());

        Map<String, Object> agentBody = new HashMap<>();
        agentBody.put("workspaceId", workspace.id());
        agentBody.put("name", "Linked Agent");
        agentBody.put("provider", "openai");
        agentBody.put("model", "gpt-4o-mini");
        agentBody.put("modelConnectionId", connectionId);
        MvcResult agentResult = postJson("/api/v1/agents", agentBody, owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.modelConnectionId").value(connectionId.toString()))
                .andReturn();
        UUID agentId = UUID.fromString(objectMapper.readTree(bodyOf(agentResult)).get("id").asText());

        deleteJson("/api/v1/models/" + connectionId, owner.accessToken())
                .andExpect(status().isNoContent());

        MvcResult agentAfter = getJson("/api/v1/agents/" + agentId, owner.accessToken())
                .andExpect(status().isOk())
                .andReturn();
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = objectMapper.readValue(bodyOf(agentAfter), Map.class);
        assertThat(parsed.get("modelConnectionId")).isNull();
    }
}
