package com.agentforge.agent.execution;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentExecutionRepository extends JpaRepository<AgentExecution, UUID> {

    Page<AgentExecution> findByAgentIdOrderByCreatedAtDesc(UUID agentId, Pageable pageable);

    List<AgentExecution> findByWorkspaceIdOrderByCreatedAtDesc(UUID workspaceId);

    Optional<AgentExecution> findByIdAndAgentId(UUID id, UUID agentId);
}
