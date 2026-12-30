package com.agentforge.execution;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionStepRepository extends JpaRepository<ExecutionStep, UUID> {

    List<ExecutionStep> findByExecutionIdOrderByStepIndexAscCreatedAtAsc(UUID executionId);

    List<ExecutionStep> findByExecutionIdIn(Collection<UUID> executionIds);

    Optional<ExecutionStep> findByExecutionIdAndNodeId(UUID executionId, String nodeId);

    @Modifying(flushAutomatically = true)
    @Query("delete from ExecutionStep s where s.executionId = :executionId")
    int deleteByExecutionId(@Param("executionId") UUID executionId);

    @Modifying(flushAutomatically = true)
    @Query("delete from ExecutionStep s where s.executionId in :executionIds")
    int deleteByExecutionIdIn(@Param("executionIds") Collection<UUID> executionIds);
}
