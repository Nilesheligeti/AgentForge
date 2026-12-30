package com.agentforge.execution;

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

public interface ExecutionRepository extends JpaRepository<Execution, UUID> {

    Optional<Execution> findByWorkspaceIdAndIdempotencyKey(UUID workspaceId, String idempotencyKey);

    Page<Execution> findByWorkspaceId(UUID workspaceId, Pageable pageable);

    List<Execution> findByWorkspaceIdOrderByCreatedAtDesc(UUID workspaceId);

    Page<Execution> findByWorkspaceIdAndWorkflowId(UUID workspaceId, UUID workflowId, Pageable pageable);

    Page<Execution> findByWorkspaceIdAndStatus(
            UUID workspaceId, ExecutionStatus status, Pageable pageable);

    Page<Execution> findByWorkspaceIdAndWorkflowIdAndStatus(
            UUID workspaceId, UUID workflowId, ExecutionStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Execution e where e.id = :id")
    Optional<Execution> findByIdForUpdate(@Param("id") UUID id);

    @Query("select e.id from Execution e where e.workflowId = :workflowId")
    List<UUID> findIdsByWorkflowId(@Param("workflowId") UUID workflowId);

    @Query("select e.id from Execution e where e.workspaceId = :workspaceId")
    List<UUID> findIdsByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    @Modifying(flushAutomatically = true)
    @Query("delete from Execution e where e.workflowId = :workflowId")
    int deleteByWorkflowId(@Param("workflowId") UUID workflowId);

    @Modifying(flushAutomatically = true)
    @Query("delete from Execution e where e.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
