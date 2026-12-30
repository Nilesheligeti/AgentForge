package com.agentforge.workflow;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkflowVersionRepository extends JpaRepository<WorkflowVersion, UUID> {

    List<WorkflowVersion> findByWorkflowIdOrderByVersionDesc(UUID workflowId);

    Optional<WorkflowVersion> findByWorkflowIdAndVersion(UUID workflowId, int version);

    @Modifying(flushAutomatically = true)
    @Query("delete from WorkflowVersion v where v.workflowId = :workflowId")
    int deleteByWorkflowId(@Param("workflowId") UUID workflowId);

    @Modifying(flushAutomatically = true)
    @Query("delete from WorkflowVersion v where v.workflowId in :workflowIds")
    int deleteByWorkflowIdIn(@Param("workflowIds") Collection<UUID> workflowIds);
}
