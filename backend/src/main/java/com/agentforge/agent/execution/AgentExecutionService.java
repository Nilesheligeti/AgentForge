package com.agentforge.agent.execution;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.AgentTool;
import com.agentforge.agent.AgentToolRepository;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.audit.AuditLogService;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.security.CredentialCipher;
import com.agentforge.security.CredentialRedactor;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.websocket.ExecutionEventBroadcaster;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Executes saved agents using their persisted configuration, system prompt,
 * provider/model, generation settings, and authorized workspace tools.
 * Persists every execution and supports real streaming and cancellation.
 */
@Service
public class AgentExecutionService {

    private static final class ActiveRun {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile InputStream upstream;

        void cancel() {
            cancelled.set(true);
            closeQuietly(upstream);
        }
    }

    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final AgentExecutionRepository executionRepository;
    private final WorkspaceAccess access;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<UUID, ActiveRun> activeRuns = new ConcurrentHashMap<>();
    private ExecutionEventBroadcaster broadcaster;
    private AuditLogService auditLogService;

    @Autowired(required = false)
    void setBroadcaster(ExecutionEventBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @Autowired(required = false)
    void setAuditLogService(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    private void auditRun(AgentExecution execution, String action) {
        if (auditLogService == null || execution.getWorkspaceId() == null) {
            return;
        }
        auditLogService.record(
                execution.getWorkspaceId(),
                execution.getTriggeredBy(),
                action,
                "AGENT_EXECUTION",
                execution.getId().toString(),
                execution.getStatus().name(),
                "Agent execution " + execution.getStatus().name() + " on " + execution.getModel(),
                Map.of(
                        "agentId", execution.getAgentId().toString(),
                        "provider", execution.getProvider() == null ? "" : execution.getProvider().value(),
                        "model", execution.getModel() == null ? "" : execution.getModel(),
                        "errorCode", execution.getErrorCode() == null ? "" : execution.getErrorCode()));
    }

    private void emitMonitoring(AgentExecution execution) {
        if (broadcaster == null || execution.getWorkspaceId() == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "AGENT");
        payload.put("executionId", execution.getId().toString());
        payload.put("workspaceId", execution.getWorkspaceId().toString());
        payload.put("agentId", execution.getAgentId().toString());
        payload.put("status", execution.getStatus().name());
        payload.put("provider", execution.getProvider() == null ? null : execution.getProvider().value());
        payload.put("model", execution.getModel());
        payload.put("totalTokens", execution.getTotalTokens());
        payload.put("durationMs", execution.getDurationMs());
        payload.put("errorCode", execution.getErrorCode());
        payload.put("updatedAt", Instant.now().toString());
        broadcaster.broadcastMonitoring(execution.getWorkspaceId(), payload);
    }

    public AgentExecutionService(
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            AgentExecutionRepository executionRepository,
            WorkspaceAccess access,
            CredentialCipher cipher,
            AiEngineClient engineClient,
            ObjectMapper objectMapper) {
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.executionRepository = executionRepository;
        this.access = access;
        this.cipher = cipher;
        this.engineClient = engineClient;
        this.objectMapper = objectMapper;
    }

    /** Non-streaming execution that persists full lifecycle, output, usage, and logs. */
    public AgentExecutionResponse run(UUID actorId, UUID agentId, RunAgentRequest request) {
        Agent agent = requireAgentAndMemberRole(actorId, agentId, WorkspaceRole.MEMBER);
        PreparedExecution prepared = prepareExecution(agent, actorId, request);
        AgentExecution execution = prepared.execution();

        execution.setStatus(AgentExecutionStatus.RUNNING);
        execution.setStartedAt(Instant.now());
        addLog(execution, "INFO", "Invoking " + agent.getProvider().value() + "/" + agent.getModel() + ".");
        execution = executionRepository.save(execution);
        emitMonitoring(execution);

        long startNanos = System.nanoTime();
        try {
            AgentTestResultDto result = engineClient.testAgent(prepared.engineRequest());
            double durationMs = elapsedMs(startNanos);
            execution.setDurationMs(
                    result.usage() != null && result.usage().latencyMs() != null
                            ? result.usage().latencyMs()
                            : durationMs);
            execution.setFinishReason(result.finishReason());
            if (result.usage() != null) {
                execution.setInputTokens(result.usage().inputTokens());
                execution.setOutputTokens(result.usage().outputTokens());
                execution.setTotalTokens(result.usage().totalTokens());
            }
            execution.setOutput(result.content());
            execution.setFinishedAt(Instant.now());

            if (Boolean.TRUE.equals(result.success())) {
                execution.setStatus(AgentExecutionStatus.COMPLETED);
                addLog(execution, "INFO", "Execution completed successfully.");
            } else {
                String code = result.error() == null ? "execution_failed" : result.error().code();
                String message = result.error() == null
                        ? "Agent execution failed."
                        : result.error().message();
                execution.setStatus(mapErrorStatus(code));
                execution.setErrorCode(code);
                execution.setErrorMessage(truncate(CredentialRedactor.redact(message), 2000));
                addLog(execution, "ERROR", CredentialRedactor.redact(message));
            }
        } catch (ApiException ex) {
            execution.setDurationMs(elapsedMs(startNanos));
            execution.setFinishedAt(Instant.now());
            execution.setStatus(mapErrorStatus(ex.getCode()));
            execution.setErrorCode(ex.getCode());
            execution.setErrorMessage(truncate(CredentialRedactor.redact(ex.getMessage()), 2000));
            addLog(execution, "ERROR", CredentialRedactor.redact(ex.getMessage()));
        }

        AgentExecution savedRun = executionRepository.save(execution);
        emitMonitoring(savedRun);
        auditRun(savedRun, "AGENT_EXECUTION_" + savedRun.getStatus().name());
        return AgentExecutionResponse.from(savedRun);
    }

    /** Streaming SSE execution relaying real token deltas and persisting final output. */
    public SseEmitter stream(UUID actorId, UUID agentId, RunAgentRequest request) {
        Agent agent = requireAgentAndMemberRole(actorId, agentId, WorkspaceRole.MEMBER);
        PreparedExecution prepared = prepareExecution(agent, actorId, request);
        AgentExecution execution = prepared.execution();
        UUID executionId = execution.getId();

        long emitterTimeoutMs = Math.max(30_000L, agent.getTimeoutSeconds() * 1000L + 20_000L);
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        ActiveRun activeRun = new ActiveRun();
        activeRuns.put(executionId, activeRun);

        emitter.onCompletion(() -> {
            activeRuns.remove(executionId);
            closeQuietly(activeRun.upstream);
        });
        emitter.onTimeout(() -> {
            activeRun.cancel();
            activeRuns.remove(executionId);
        });
        emitter.onError(ex -> {
            activeRun.cancel();
            activeRuns.remove(executionId);
        });

        execution.setStatus(AgentExecutionStatus.RUNNING);
        execution.setStartedAt(Instant.now());
        addLog(execution, "INFO", "Starting streaming execution on " + agent.getProvider().value() + "/" + agent.getModel() + ".");
        AgentExecution startedExecution = executionRepository.save(execution);
        emitMonitoring(startedExecution);
        sendEvent(emitter, "started", AgentExecutionResponse.from(startedExecution));

        Thread worker = new Thread(() -> runStreamWorker(startedExecution, prepared.engineRequest(), activeRun, emitter),
                "agentforge-agent-stream-" + executionId);
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    private void runStreamWorker(
            AgentExecution execution,
            EngineAgentTestRequest engineRequest,
            ActiveRun activeRun,
            SseEmitter emitter) {
        UUID executionId = execution.getId();
        long startNanos = System.nanoTime();
        StringBuilder outputBuilder = new StringBuilder();
        int chunkCount = 0;
        Integer inputTokens = null;
        Integer outputTokens = null;
        Integer totalTokens = null;
        String finishReason = null;
        String errorCode = null;
        String errorMessage = null;

        try {
            InputStream upstream = engineClient.streamAgent(engineRequest);
            activeRun.upstream = upstream;
            if (activeRun.cancelled.get()) {
                closeQuietly(upstream);
            } else {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(upstream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (activeRun.cancelled.get()) {
                            break;
                        }
                        String trimmed = line.trim();
                        if (trimmed.isEmpty()) {
                            continue;
                        }
                        chunkCount++;
                        try {
                            JsonNode node = objectMapper.readTree(trimmed);
                            String delta = node.path("delta").asText("");
                            if (!delta.isEmpty()) {
                                outputBuilder.append(delta);
                            }
                            if (node.hasNonNull("input_tokens")) {
                                inputTokens = node.get("input_tokens").asInt();
                            }
                            if (node.hasNonNull("output_tokens")) {
                                outputTokens = node.get("output_tokens").asInt();
                            }
                            if (node.hasNonNull("total_tokens")) {
                                totalTokens = node.get("total_tokens").asInt();
                            }
                            if (node.hasNonNull("finish_reason")) {
                                finishReason = node.get("finish_reason").asText();
                            }
                            if (node.hasNonNull("error") && node.get("error").isObject()) {
                                JsonNode err = node.get("error");
                                errorCode = err.path("code").asText("provider_error");
                                errorMessage = err.path("message").asText("Streaming execution failed.");
                            }
                        } catch (Exception ignored) {
                            // Forward raw line even if parsing metadata fails.
                        }
                        sendRawEvent(emitter, "chunk", trimmed);
                    }
                }
            }
        } catch (ApiException ex) {
            if (!activeRun.cancelled.get()) {
                errorCode = ex.getCode();
                errorMessage = ex.getMessage();
            }
        } catch (IOException ex) {
            if (!activeRun.cancelled.get()) {
                errorCode = "stream_interrupted";
                errorMessage = "Agent stream was interrupted.";
            }
        } finally {
            activeRuns.remove(executionId);
            closeQuietly(activeRun.upstream);
        }

        double durationMs = elapsedMs(startNanos);
        execution.setOutput(outputBuilder.toString());
        execution.setInputTokens(inputTokens);
        execution.setOutputTokens(outputTokens);
        execution.setTotalTokens(totalTokens);
        execution.setFinishReason(finishReason);
        execution.setDurationMs(durationMs);
        execution.setFinishedAt(Instant.now());

        if (activeRun.cancelled.get()) {
            execution.setStatus(AgentExecutionStatus.CANCELLED);
            execution.setErrorCode("cancelled");
            execution.setErrorMessage("Execution was cancelled by user.");
            addLog(execution, "WARN", "Execution cancelled after " + chunkCount + " chunk(s).");
        } else if (errorCode != null) {
            execution.setStatus(mapErrorStatus(errorCode));
            execution.setErrorCode(errorCode);
            execution.setErrorMessage(truncate(errorMessage, 2000));
            addLog(execution, "ERROR", errorMessage);
        } else {
            execution.setStatus(AgentExecutionStatus.COMPLETED);
            addLog(execution, "INFO", "Stream completed (" + chunkCount + " chunk(s), "
                    + Math.round(durationMs) + " ms).");
        }

        AgentExecution saved = executionRepository.save(execution);
        emitMonitoring(saved);
        auditRun(saved, "AGENT_EXECUTION_" + saved.getStatus().name());
        sendEvent(emitter, "completed", AgentExecutionResponse.from(saved));
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Client already disconnected.
        }
    }

    public PageResponse<AgentExecutionResponse> list(UUID actorId, UUID agentId, int page, int size) {
        requireAgentAndMemberRole(actorId, agentId, WorkspaceRole.VIEWER);
        Page<AgentExecutionResponse> result = executionRepository
                .findByAgentIdOrderByCreatedAtDesc(agentId, PageRequest.of(page, size))
                .map(AgentExecutionResponse::from);
        return PageResponse.from(result);
    }

    public AgentExecutionResponse get(UUID actorId, UUID agentId, UUID executionId) {
        requireAgentAndMemberRole(actorId, agentId, WorkspaceRole.VIEWER);
        AgentExecution execution = executionRepository.findByIdAndAgentId(executionId, agentId)
                .orElseThrow(() -> ApiException.notFound("Agent execution not found"));
        return AgentExecutionResponse.from(execution);
    }

    public AgentExecutionResponse cancel(UUID actorId, UUID agentId, UUID executionId) {
        requireAgentAndMemberRole(actorId, agentId, WorkspaceRole.MEMBER);
        AgentExecution execution = executionRepository.findByIdAndAgentId(executionId, agentId)
                .orElseThrow(() -> ApiException.notFound("Agent execution not found"));
        if (execution.getStatus() != AgentExecutionStatus.PENDING
                && execution.getStatus() != AgentExecutionStatus.RUNNING) {
            return AgentExecutionResponse.from(execution);
        }
        ActiveRun active = activeRuns.get(executionId);
        if (active != null) {
            active.cancel();
        }
        execution.setStatus(AgentExecutionStatus.CANCELLED);
        execution.setErrorCode("cancelled");
        execution.setErrorMessage("Execution was cancelled by user.");
        execution.setFinishedAt(Instant.now());
        if (execution.getStartedAt() != null) {
            execution.setDurationMs(
                    (double) Math.max(0L, execution.getFinishedAt().toEpochMilli() - execution.getStartedAt().toEpochMilli()));
        }
        addLog(execution, "WARN", "Cancellation requested by user.");
        AgentExecution saved = executionRepository.save(execution);
        emitMonitoring(saved);
        auditRun(saved, "AGENT_EXECUTION_CANCELLED");
        return AgentExecutionResponse.from(saved);
    }

    private Agent requireAgentAndMemberRole(UUID actorId, UUID agentId, WorkspaceRole role) {
        Agent agent = agentRepository.findById(agentId)
                .orElseThrow(() -> ApiException.notFound("Agent not found"));
        access.requireRole(agent.getWorkspaceId(), actorId, role);
        return agent;
    }

    private PreparedExecution prepareExecution(Agent agent, UUID actorId, RunAgentRequest request) {
        List<Tool> tools = toolRepository
                .findAllById(agentToolRepository.findByAgentId(agent.getId()).stream()
                        .map(AgentTool::getToolId)
                        .toList())
                .stream()
                .filter(Tool::isEnabled)
                .filter(t -> t.getWorkspaceId().equals(agent.getWorkspaceId()))
                .toList();

        EngineAgentTestRequest.EngineConnection engineConnection = null;
        if (agent.getModelConnectionId() != null) {
            ModelConnection modelConnection = modelConnectionRepository
                    .findById(agent.getModelConnectionId())
                    .filter(found -> found.getWorkspaceId().equals(agent.getWorkspaceId()))
                    .orElse(null);
            if (modelConnection != null) {
                engineConnection = new EngineAgentTestRequest.EngineConnection(
                        modelConnection.getBaseUrl(),
                        decrypt(modelConnection.getApiKeyCiphertext()));
            }
        }

        List<EngineAgentTestRequest.EngineTool> engineTools = tools.stream()
                .map(t -> new EngineAgentTestRequest.EngineTool(
                        t.getName(),
                        t.getDescription() == null ? "" : t.getDescription(),
                        null))
                .toList();

        EngineAgentTestRequest.EngineAgent engineAgent = new EngineAgentTestRequest.EngineAgent(
                agent.getName(),
                agent.getSystemPrompt(),
                agent.getProvider().value(),
                agent.getModel(),
                agent.getTemperature(),
                agent.getMaxTokens(),
                agent.getTimeoutSeconds(),
                agent.getRetryMaxAttempts(),
                agent.getRetryBackoffMs());

        String prompt = request.input().trim();
        EngineAgentTestRequest.EngineInput input = new EngineAgentTestRequest.EngineInput(
                prompt,
                request.variables() == null ? Map.of() : request.variables(),
                request.context());

        EngineAgentTestRequest engineRequest = new EngineAgentTestRequest(
                engineAgent, engineConnection, engineTools, input, request.outputSchema());

        AgentExecution execution = new AgentExecution();
        execution.setWorkspaceId(agent.getWorkspaceId());
        execution.setAgentId(agent.getId());
        execution.setTriggeredBy(actorId);
        execution.setStatus(AgentExecutionStatus.PENDING);
        execution.setInputPrompt(prompt);
        execution.setProvider(agent.getProvider());
        execution.setModel(agent.getModel());
        addLog(execution, "INFO", "Resolved agent '" + agent.getName() + "' and validated workspace access.");
        addLog(execution, "INFO", "Loaded config: provider=" + agent.getProvider().value()
                + ", model=" + agent.getModel()
                + ", temp=" + agent.getTemperature()
                + ", maxTokens=" + agent.getMaxTokens()
                + ", timeout=" + agent.getTimeoutSeconds() + "s"
                + ", retries=" + agent.getRetryMaxAttempts()
                + ", tools=" + tools.size() + ".");
        execution = executionRepository.save(execution);
        return new PreparedExecution(execution, engineRequest);
    }

    private record PreparedExecution(AgentExecution execution, EngineAgentTestRequest engineRequest) {
    }

    private void sendEvent(SseEmitter emitter, String name, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(name).data(objectMapper.writeValueAsString(payload)));
        } catch (Exception ignored) {
            // Client disconnected.
        }
    }

    private void sendRawEvent(SseEmitter emitter, String name, String json) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json));
        } catch (Exception ignored) {
            // Client disconnected.
        }
    }

    private static void addLog(AgentExecution execution, String level, String message) {
        List<Map<String, Object>> logs = execution.getLogs();
        if (logs == null) {
            logs = new ArrayList<>();
            execution.setLogs(logs);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("timestamp", Instant.now().toString());
        entry.put("level", level);
        entry.put("message", message);
        logs.add(entry);
    }

    private static AgentExecutionStatus mapErrorStatus(String code) {
        if (code == null) {
            return AgentExecutionStatus.FAILED;
        }
        return switch (code) {
            case "provider_timeout", "execution_timeout" -> AgentExecutionStatus.TIMED_OUT;
            case "cancelled" -> AgentExecutionStatus.CANCELLED;
            default -> AgentExecutionStatus.FAILED;
        };
    }

    private String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        return cipher.decrypt(ciphertext);
    }

    private static double elapsedMs(long startNanos) {
        return Math.round(((System.nanoTime() - startNanos) / 1_000_000.0) * 100.0) / 100.0;
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }

    private static void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Best-effort close.
            }
        }
    }
}
