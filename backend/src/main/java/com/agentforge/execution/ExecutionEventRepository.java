package com.agentforge.execution;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionEventRepository extends JpaRepository<ExecutionEvent, UUID> {

    List<ExecutionEvent> findByExecutionIdOrderBySequenceAsc(UUID executionId);

    List<ExecutionEvent> findByExecutionIdAndSequenceGreaterThanOrderBySequenceAsc(
            UUID executionId, long afterSequence);

    @Query("select coalesce(max(e.sequence), 0) from ExecutionEvent e where e.executionId = :executionId")
    long maxSequence(@Param("executionId") UUID executionId);

    List<ExecutionEvent> findByWorkspaceIdOrderByOccurredAtDesc(UUID workspaceId);

    @Modifying(flushAutomatically = true)
    @Query("delete from ExecutionEvent e where e.executionId in :executionIds")
    int deleteByExecutionIdIn(@Param("executionIds") Collection<UUID> executionIds);

    @Modifying(flushAutomatically = true)
    @Query("delete from ExecutionEvent e where e.workflowId = :workflowId")
    int deleteByWorkflowId(@Param("workflowId") UUID workflowId);

    @Modifying(flushAutomatically = true)
    @Query("delete from ExecutionEvent e where e.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
