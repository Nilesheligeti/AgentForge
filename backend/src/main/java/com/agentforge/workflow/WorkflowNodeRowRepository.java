package com.agentforge.workflow;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkflowNodeRowRepository extends JpaRepository<WorkflowNodeRow, UUID> {

    List<WorkflowNodeRow> findByWorkflowVersionId(UUID workflowVersionId);

    List<WorkflowNodeRow> findByWorkflowId(UUID workflowId);

    @Modifying(flushAutomatically = true)
    @Query("delete from WorkflowNodeRow n where n.workflowId = :workflowId")
    int deleteByWorkflowId(@Param("workflowId") UUID workflowId);

    @Modifying(flushAutomatically = true)
    @Query("delete from WorkflowNodeRow n where n.workflowId in :workflowIds")
    int deleteByWorkflowIdIn(@Param("workflowIds") Collection<UUID> workflowIds);
}
