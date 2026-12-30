package com.agentforge.ai;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.AgentTool;
import com.agentforge.agent.AgentToolRepository;
import com.agentforge.ai.dto.AgentTestRequest;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.EngineProviderGenerateRequest;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.EngineProviderShowRequest;
import com.agentforge.ai.dto.EngineProviderTestRequest;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.ModelDetailDto;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.ai.dto.ProviderGenerateRequest;
import com.agentforge.ai.dto.ProviderHealthDto;
import com.agentforge.ai.dto.ProviderRequest;
import com.agentforge.ai.dto.ProviderShowRequest;
import com.agentforge.ai.dto.ProviderTestRequest;
import com.agentforge.ai.dto.ValidationDto;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.agentforge.common.error.ApiException;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.model.Provider;
import com.agentforge.security.CredentialCipher;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Frontend-facing AI operations. Checks workspace roles, loads server-side
 * credentials, decrypts them only for the internal engine call and never
 * returns a key to the caller.
 */
@Service
public class AiService {

    private static final Set<String> PROVIDERS = Set.of("ollama", "groq", "openai", "deepseek", "openrouter", "gemini");

    private final ModelConnectionRepository modelConnectionRepository;
    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final WorkspaceAccess access;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;

    public AiService(
            ModelConnectionRepository modelConnectionRepository,
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            WorkspaceAccess access,
            CredentialCipher cipher,
            AiEngineClient engineClient) {
        this.modelConnectionRepository = modelConnectionRepository;
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.access = access;
        this.cipher = cipher;
        this.engineClient = engineClient;
    }

    @Transactional(readOnly = true)
    public ProviderHealthDto providerHealth(UUID actorId, ProviderRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        return engineClient.providerHealth(resolveProviderRequest(request));
    }

    @Transactional(readOnly = true)
    public ModelsDto listModels(UUID actorId, ProviderRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        return engineClient.listModels(resolveProviderRequest(request));
    }

    @Transactional(readOnly = true)
    public LlmResponseDto testProviderModel(UUID actorId, ProviderTestRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        String provider = normalizeProvider(request.provider());
        String baseUrl = null;
        String apiKey = null;
        if (request.connectionId() != null) {
            ModelConnection connection = requireConnection(request.connectionId());
            if (!connection.getWorkspaceId().equals(request.workspaceId())) {
                throw ApiException.badRequest(
                        "invalid_model_connection", "Model connection not found in this workspace");
            }
            if (!connection.getProvider().value().equals(provider)) {
                throw ApiException.badRequest(
                        "invalid_model_connection",
                        "Model connection provider does not match the requested provider");
            }
            baseUrl = connection.getBaseUrl();
            apiKey = decrypt(connection.getApiKeyCiphertext());
        }
        String prompt = request.prompt() == null || request.prompt().isBlank()
                ? "Reply with OK"
                : request.prompt().trim();
        EngineProviderTestRequest engineRequest = new EngineProviderTestRequest(
                provider,
                baseUrl,
                apiKey,
                request.model(),
                prompt);
        return engineClient.testProviderModel(engineRequest);
    }

    @Transactional(readOnly = true)
    public ModelDetailDto getModelInformation(UUID actorId, ProviderShowRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        String provider = normalizeProvider(request.provider());
        ModelConnection connection = resolveOptionalConnection(
                request.workspaceId(), provider, request.connectionId());
        EngineProviderShowRequest engineRequest = new EngineProviderShowRequest(
                provider,
                connection == null ? null : connection.getBaseUrl(),
                connection == null ? null : decrypt(connection.getApiKeyCiphertext()),
                request.model());
        return engineClient.getModelInformation(engineRequest);
    }

    @Transactional(readOnly = true)
    public LlmResponseDto generate(UUID actorId, ProviderGenerateRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        return engineClient.generate(toEngineGenerateRequest(request));
    }

    public SseEmitter stream(UUID actorId, ProviderGenerateRequest request) {
        access.requireMember(request.workspaceId(), actorId);
        EngineProviderGenerateRequest engineRequest = toEngineGenerateRequest(request);
        long emitterTimeoutMs = request.timeoutSeconds() != null
                ? (long) (request.timeoutSeconds() * 1000) + 15_000L
                : 195_000L;
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        InputStream upstream = engineClient.stream(engineRequest);
        emitter.onCompletion(() -> closeQuietly(upstream));
        emitter.onTimeout(() -> closeQuietly(upstream));
        emitter.onError(ex -> closeQuietly(upstream));

        Thread worker = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(upstream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        emitter.send(SseEmitter.event().name("chunk").data(trimmed));
                    }
                }
                emitter.complete();
            } catch (IOException ex) {
                emitter.completeWithError(ex);
            } finally {
                closeQuietly(upstream);
            }
        }, "agentforge-llm-stream");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    private EngineProviderGenerateRequest toEngineGenerateRequest(ProviderGenerateRequest request) {
        String provider = normalizeProvider(request.provider());
        ModelConnection connection = resolveOptionalConnection(
                request.workspaceId(), provider, request.connectionId());
        List<EngineProviderGenerateRequest.Message> messages = request.messages().stream()
                .map(msg -> new EngineProviderGenerateRequest.Message(msg.role(), msg.content()))
                .toList();
        return new EngineProviderGenerateRequest(
                provider,
                connection == null ? null : connection.getBaseUrl(),
                connection == null ? null : decrypt(connection.getApiKeyCiphertext()),
                request.model(),
                messages,
                request.temperature(),
                request.maxTokens(),
                request.timeoutSeconds(),
                request.retryMaxAttempts() == null ? 1 : request.retryMaxAttempts(),
                request.retryBackoffMs() == null ? 500 : request.retryBackoffMs(),
                request.maxBackoffMs() == null ? 30_000 : request.maxBackoffMs());
    }

    private ModelConnection resolveOptionalConnection(
            UUID workspaceId, String provider, UUID connectionId) {
        if (connectionId == null) {
            return null;
        }
        ModelConnection connection = requireConnection(connectionId);
        if (!connection.getWorkspaceId().equals(workspaceId)) {
            throw ApiException.badRequest(
                    "invalid_model_connection", "Model connection not found in this workspace");
        }
        if (!connection.getProvider().value().equals(provider)) {
            throw ApiException.badRequest(
                    "invalid_model_connection",
                    "Model connection provider does not match the requested provider");
        }
        return connection;
    }

    private static void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Closing best-effort on stream completion/disconnect.
            }
        }
    }

    @Transactional(readOnly = true)
    public ValidationDto validateConnection(UUID actorId, UUID connectionId) {
        ModelConnection connection = requireConnection(connectionId);
        access.requireRole(connection.getWorkspaceId(), actorId, WorkspaceRole.ADMIN);
        String provider = normalizeProvider(connection.getProvider().value());
        EngineProviderRequest engineRequest = new EngineProviderRequest(
                provider,
                connection.getBaseUrl(),
                decrypt(connection.getApiKeyCiphertext()),
                connection.getDefaultModel());
        return engineClient.validateProvider(engineRequest);
    }

    @Transactional(readOnly = true)
    public AgentTestResultDto testAgent(UUID actorId, UUID agentId, AgentTestRequest request) {
        Agent agent = agentRepository.findById(agentId)
                .orElseThrow(() -> ApiException.notFound("Agent not found"));
        access.requireRole(agent.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        String provider = normalizeProvider(agent.getProvider().value());

        EngineAgentTestRequest.EngineConnection connection = null;
        if (agent.getModelConnectionId() != null) {
            ModelConnection modelConnection = modelConnectionRepository
                    .findById(agent.getModelConnectionId())
                    .filter(found -> found.getWorkspaceId().equals(agent.getWorkspaceId()))
                    .orElse(null);
            if (modelConnection != null) {
                connection = new EngineAgentTestRequest.EngineConnection(
                        modelConnection.getBaseUrl(),
                        decrypt(modelConnection.getApiKeyCiphertext()));
            }
        }

        List<EngineAgentTestRequest.EngineTool> tools = toolRepository
                .findAllById(agentToolRepository.findByAgentId(agentId).stream()
                        .map(AgentTool::getToolId)
                        .toList())
                .stream()
                .map(this::toEngineTool)
                .toList();

        EngineAgentTestRequest.EngineAgent engineAgent = new EngineAgentTestRequest.EngineAgent(
                agent.getName(),
                agent.getSystemPrompt(),
                provider,
                agent.getModel(),
                agent.getTemperature(),
                agent.getMaxTokens(),
                agent.getTimeoutSeconds(),
                agent.getRetryMaxAttempts(),
                agent.getRetryBackoffMs());
        EngineAgentTestRequest.EngineInput input = new EngineAgentTestRequest.EngineInput(
                request.message().trim(),
                request.variables() == null ? Map.of() : request.variables(),
                request.context());
        EngineAgentTestRequest engineRequest = new EngineAgentTestRequest(
                engineAgent,
                connection,
                tools,
                input,
                request.outputSchema());
        return engineClient.testAgent(engineRequest);
    }

    private EngineProviderRequest resolveProviderRequest(ProviderRequest request) {
        String provider = normalizeProvider(request.provider());
        boolean refresh = Boolean.TRUE.equals(request.refresh());
        if (request.connectionId() == null) {
            return new EngineProviderRequest(provider, null, null, null, refresh);
        }
        ModelConnection connection = requireConnection(request.connectionId());
        if (!connection.getWorkspaceId().equals(request.workspaceId())) {
            throw ApiException.badRequest(
                    "invalid_model_connection", "Model connection not found in this workspace");
        }
        if (!connection.getProvider().value().equals(provider)) {
            throw ApiException.badRequest(
                    "invalid_model_connection",
                    "Model connection provider does not match the requested provider");
        }
        return new EngineProviderRequest(
                provider,
                connection.getBaseUrl(),
                decrypt(connection.getApiKeyCiphertext()),
                null,
                refresh);
    }

    private EngineAgentTestRequest.EngineTool toEngineTool(Tool tool) {
        String description = tool.getDescription() == null ? "" : tool.getDescription();
        return new EngineAgentTestRequest.EngineTool(tool.getName(), description, null);
    }

    private ModelConnection requireConnection(UUID connectionId) {
        return modelConnectionRepository.findById(connectionId)
                .orElseThrow(() -> ApiException.notFound("Model connection not found"));
    }

    private String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        return cipher.decrypt(ciphertext);
    }

    private static String normalizeProvider(String raw) {
        String provider = raw == null ? "" : raw.trim().toLowerCase();
        if (!PROVIDERS.contains(provider)) {
            throw ApiException.badRequest(
                    "invalid_provider", "Provider must be ollama, gemini or openai");
        }
        return provider;
    }
}
