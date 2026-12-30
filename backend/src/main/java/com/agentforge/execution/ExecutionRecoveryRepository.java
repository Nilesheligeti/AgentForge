package com.agentforge.execution;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionRecoveryRepository extends JpaRepository<ExecutionRecovery, UUID> {

    List<ExecutionRecovery> findByExecutionIdOrderByCreatedAtAsc(UUID executionId);

    Optional<ExecutionRecovery> findFirstByExecutionIdAndNodeIdAndStatusOrderByCreatedAtDesc(
            UUID executionId, String nodeId, RecoveryStatus status);

    @Modifying
    @Query("delete from ExecutionRecovery r where r.executionId in :executionIds")
    void deleteByExecutionIdIn(@Param("executionIds") List<UUID> executionIds);

    @Modifying
    @Query("delete from ExecutionRecovery r where r.workspaceId = :workspaceId")
    void deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
