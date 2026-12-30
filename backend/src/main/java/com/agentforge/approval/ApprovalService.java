package com.agentforge.approval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.approval.dto.ApprovalDecisionRequest;
import com.agentforge.approval.dto.ApprovalResponse;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionEventService;
import com.agentforge.execution.ExecutionEventType;
import com.agentforge.execution.ExecutionRecovery;
import com.agentforge.execution.ExecutionRecoveryRepository;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.ExecutionStatus;
import com.agentforge.execution.ExecutionStep;
import com.agentforge.execution.ExecutionStepRepository;
import com.agentforge.execution.RecoveryAction;
import com.agentforge.execution.RecoveryStatus;
import com.agentforge.execution.StepStatus;
import com.agentforge.execution.dto.EngineResumeRequest;
import com.agentforge.execution.dto.RecoveryResponse;
import com.agentforge.user.User;
import com.agentforge.user.UserRepository;
import com.agentforge.workflow.Workflow;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceMember;
import com.agentforge.workspace.WorkspaceRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Approval decision workflow. Database changes commit before the engine call,
 * so the backend never keeps a request open while a run continues.
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final ApprovalRepository approvalRepository;
    private final ExecutionRepository executionRepository;
    private final ExecutionStepRepository stepRepository;
    private final ExecutionRecoveryRepository recoveryRepository;
    private final WorkflowRepository workflowRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccess access;
    private final ExecutionEventService eventService;
    private final AiEngineClient engineClient;
    private final TransactionTemplate transactionTemplate;

    public ApprovalService(
            ApprovalRepository approvalRepository,
            ExecutionRepository executionRepository,
            ExecutionStepRepository stepRepository,
            ExecutionRecoveryRepository recoveryRepository,
            WorkflowRepository workflowRepository,
            UserRepository userRepository,
            WorkspaceAccess access,
            ExecutionEventService eventService,
            AiEngineClient engineClient,
            TransactionTemplate transactionTemplate) {
        this.approvalRepository = approvalRepository;
        this.executionRepository = executionRepository;
        this.stepRepository = stepRepository;
        this.recoveryRepository = recoveryRepository;
        this.workflowRepository = workflowRepository;
        this.userRepository = userRepository;
        this.access = access;
        this.eventService = eventService;
        this.engineClient = engineClient;
        this.transactionTemplate = transactionTemplate;
    }

    // ---------- read ----------

    public PageResponse<ApprovalResponse> list(
            UUID workspaceId, UUID actorId, ApprovalStatus status, int page, int size) {
        access.requireMember(workspaceId, actorId);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<Approval> result = status == null
                ? approvalRepository.findByWorkspaceId(workspaceId, pageable)
                : approvalRepository.findByWorkspaceIdAndStatus(workspaceId, status, pageable);
        return PageResponse.from(result.map(this::toResponse));
    }

    public ApprovalResponse get(UUID approvalId, UUID actorId) {
        Approval approval = approvalRepository.findById(approvalId)
                .orElseThrow(() -> ApiException.notFound("Approval not found"));
        access.requireMember(approval.getWorkspaceId(), actorId);
        return toResponse(approval);
    }

    // ---------- decisions ----------

    public ApprovalResponse approve(UUID approvalId, UUID actorId, ApprovalDecisionRequest request) {
        String note = request == null ? null : trimToNull(request.message());
        DecisionContext context = transactionTemplate.execute(status ->
                decide(approvalId, actorId, true, note, null));
        if (context == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                    "Approval decision did not complete.");
        }
        dispatchDecision(context, true, note);
        return transactionTemplate.execute(status -> toResponse(
                approvalRepository.findById(approvalId).orElseThrow()));
    }

    public ApprovalResponse reject(UUID approvalId, UUID actorId, ApprovalDecisionRequest request) {
        String reason = request == null ? null
                : trimToNull(request.reason() != null ? request.reason() : request.message());
        if (reason == null) {
            throw ApiException.badRequest("validation_error", "A rejection reason is required.");
        }
        String note = request == null ? null : trimToNull(request.message());
        DecisionContext context = transactionTemplate.execute(status ->
                decide(approvalId, actorId, false, note, reason));
        if (context == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                    "Approval decision did not complete.");
        }
        dispatchDecision(context, false, reason);
        return transactionTemplate.execute(status -> toResponse(
                approvalRepository.findById(approvalId).orElseThrow()));
    }

    private static final class DecisionContext {
        ApprovalKind kind;
        String nodeId;
        UUID executionId;
        UUID workspaceId;
        UUID reviewRequestedBy;
        UUID reviewerId;
        String reviewerName;
        String message;
        String reason;
        String nodeInput;
        String previousInput;
        String previousOutput;
    }

    private DecisionContext decide(
            UUID approvalId,
            UUID actorId,
            boolean approved,
            String message,
            String reason) {
        Approval approval = approvalRepository.findForUpdate(approvalId)
                .orElseThrow(() -> ApiException.notFound("Approval not found"));
        WorkspaceMember member = access.requireRole(
                approval.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        if (approval.getStatus() != ApprovalStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "approval_already_decided",
                    "This approval has already been decided.");
        }
        if (approval.getRequestedReviewerId() != null
                && !approval.getRequestedReviewerId().equals(actorId)) {
            throw ApiException.forbidden("This approval is assigned to another reviewer.");
        }
        Execution execution = executionRepository.findByIdForUpdate(approval.getExecutionId())
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        Instant now = Instant.now();
        User reviewer = userRepository.findById(actorId).orElse(null);

        approval.setReviewerId(actorId);
        approval.setDecisionTimestamp(now);
        if (message != null) {
            approval.setMessage(message);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", approval.getId().toString());
        payload.put("nodeId", approval.getNodeId());
        payload.put("reviewerId", actorId.toString());
        payload.put("reviewerName", reviewer == null ? null : reviewer.getDisplayName());
        payload.put("kind", approval.getKind().name());
        DecisionContext context = new DecisionContext();
        context.kind = approval.getKind();
        context.nodeId = approval.getNodeId();
        context.executionId = execution.getId();
        context.workspaceId = execution.getWorkspaceId();
        context.reviewRequestedBy = execution.getTriggeredBy();
        context.reviewerId = actorId;
        context.reviewerName = reviewer == null ? null : reviewer.getDisplayName();
        context.message = message;
        context.reason = reason;

        if (approved) {
            approval.setStatus(ApprovalStatus.APPROVED);
            approval.setRejectionReason(null);
            approvalRepository.saveAndFlush(approval);
            payload.put("message", message);
            eventService.record(execution, ExecutionEventType.APPROVAL_APPROVED,
                    approval.getNodeId(), "Approval approved by reviewer.", payload);

            if (approval.getKind() == ApprovalKind.REPLAY) {
                ExecutionStep step = stepRepository
                        .findByExecutionIdAndNodeId(execution.getId(), approval.getNodeId())
                        .orElse(null);
                ExecutionRecovery recovery = new ExecutionRecovery();
                recovery.setExecutionId(execution.getId());
                recovery.setWorkspaceId(execution.getWorkspaceId());
                recovery.setNodeId(approval.getNodeId());
                recovery.setAction(RecoveryAction.REPLAY);
                recovery.setStatus(RecoveryStatus.RUNNING);
                recovery.setRequestedBy(actorId);
                if (step != null) {
                    recovery.setPreviousInput(step.getInput());
                    recovery.setPreviousOutput(step.getOutput());
                }
                recoveryRepository.saveAndFlush(recovery);
                execution.setStatus(ExecutionStatus.RUNNING);
                execution.setFinishedAt(null);
                execution.setErrorCode(null);
                execution.setErrorMessage(null);
                executionRepository.saveAndFlush(execution);
                payload.put("recoveryId", recovery.getId().toString());
                eventService.record(execution, ExecutionEventType.EXECUTION_RESUMED,
                        approval.getNodeId(), "Execution resumed for approved replay.", payload);
            } else {
                execution.setStatus(ExecutionStatus.RUNNING);
                execution.setFinishedAt(null);
                execution.setErrorCode(null);
                execution.setErrorMessage(null);
                executionRepository.saveAndFlush(execution);
                eventService.record(execution, ExecutionEventType.EXECUTION_RESUMED, null,
                        "Execution resumed after approval.", payload);
            }
        } else {
            approval.setStatus(ApprovalStatus.REJECTED);
            approval.setRejectionReason(reason);
            approvalRepository.saveAndFlush(approval);
            payload.put("reason", reason);
            if (approval.getKind() == ApprovalKind.APPROVAL) {
                execution.setStatus(ExecutionStatus.FAILED);
                execution.setErrorCode("approval_rejected");
                execution.setErrorMessage(reason);
                execution.setFinishedAt(now);
                executionRepository.saveAndFlush(execution);
                ExecutionStep step = stepRepository
                        .findByExecutionIdAndNodeId(execution.getId(), approval.getNodeId())
                        .orElse(null);
                if (step != null) {
                    step.setStatus(StepStatus.FAILED);
                    step.setErrorCode("approval_rejected");
                    step.setErrorMessage(reason);
                    step.setFinishedAt(now);
                    stepRepository.saveAndFlush(step);
                }
            }
            eventService.record(execution, ExecutionEventType.APPROVAL_REJECTED,
                    approval.getNodeId(), "Approval rejected by reviewer.", payload);
        }
        context.previousInput = null;
        context.previousOutput = null;
        return context;
    }

    private void dispatchDecision(DecisionContext context, boolean approved, String text) {
        try {
            if (context.kind == ApprovalKind.REPLAY) {
                if (approved) {
                    engineClient.replayExecution(
                            context.executionId.toString(), context.nodeId, true);
                }
                return;
            }
            engineClient.resumeExecution(
                    context.executionId.toString(),
                    new EngineResumeRequest(
                            null,
                            approved ? "approved" : "rejected",
                            context.reviewerId == null ? null : context.reviewerId.toString(),
                            context.reviewerName,
                            text));
        } catch (ApiException ex) {
            log.warn("Engine recovery dispatch failed for {} ({}): {}",
                    context.executionId, ex.getCode(), ex.getMessage());
            if (approved) {
                markResumeFailed(context, ex);
            }
            throw ex;
        }
    }

    private void markResumeFailed(DecisionContext context, ApiException ex) {
        transactionTemplate.executeWithoutResult(status -> {
            Execution execution = executionRepository.findByIdForUpdate(context.executionId)
                    .orElse(null);
            if (execution == null || execution.getStatus().isTerminal()) {
                return;
            }
            execution.setStatus(ExecutionStatus.FAILED);
            execution.setErrorCode("approval_resume_failed");
            execution.setErrorMessage(truncate(ex.getMessage(), 2000));
            execution.setFinishedAt(Instant.now());
            executionRepository.saveAndFlush(execution);
            eventService.record(execution, ExecutionEventType.EXECUTION_FAILED, context.nodeId,
                    "Execution could not resume after approval: " + ex.getCode(), Map.of(
                            "errorCode", "approval_resume_failed",
                            "errorMessage", String.valueOf(ex.getMessage())));
        });
    }

    // ---------- mapping ----------

    private ApprovalResponse toResponse(Approval approval) {
        Execution execution = executionRepository.findById(approval.getExecutionId()).orElse(null);
        String workflowName = workflowRepository.findById(approval.getWorkflowId())
                .map(Workflow::getName)
                .orElse(null);
        return ApprovalResponse.from(
                approval,
                workflowName,
                execution == null ? null : execution.getStatus(),
                execution == null ? null : execution.getTriggeredBy(),
                execution == null ? 0 : execution.getWorkflowVersion(),
                execution == null ? null : execution.getInput(),
                execution == null ? null : execution.getState(),
                execution == null ? null : execution.getOutput());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
