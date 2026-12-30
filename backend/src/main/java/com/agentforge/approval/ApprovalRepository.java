package com.agentforge.approval;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ApprovalRepository extends JpaRepository<Approval, UUID> {

    Page<Approval> findByWorkspaceId(UUID workspaceId, Pageable pageable);

    Page<Approval> findByWorkspaceIdAndStatus(UUID workspaceId, ApprovalStatus status, Pageable pageable);

    List<Approval> findByExecutionIdOrderByCreatedAtAsc(UUID executionId);

    Optional<Approval> findFirstByExecutionIdAndNodeIdAndStatusOrderByCreatedAtDesc(
            UUID executionId, String nodeId, ApprovalStatus status);

    Optional<Approval> findFirstByExecutionIdAndNodeIdAndKindAndStatusOrderByCreatedAtDesc(
            UUID executionId, String nodeId, ApprovalKind kind, ApprovalStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Approval a where a.id = :id")
    Optional<Approval> findForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("update Approval a set a.status = :status " +
            "where a.executionId = :executionId and a.status = :current")
    int updateStatusForExecution(
            @Param("executionId") UUID executionId,
            @Param("current") ApprovalStatus current,
            @Param("status") ApprovalStatus status);

    @Modifying
    @Query("delete from Approval a where a.executionId in :executionIds")
    void deleteByExecutionIdIn(@Param("executionIds") List<UUID> executionIds);

    @Modifying
    @Query("delete from Approval a where a.workflowId = :workflowId")
    void deleteByWorkflowId(@Param("workflowId") UUID workflowId);

    @Modifying
    @Query("delete from Approval a where a.workspaceId = :workspaceId")
    void deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
