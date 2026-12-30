package com.agentforge.agent;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentToolRepository extends JpaRepository<AgentTool, UUID> {

    List<AgentTool> findByAgentId(UUID agentId);

    List<AgentTool> findByAgentIdIn(Collection<UUID> agentIds);

    @Modifying(flushAutomatically = true)
    @Query("delete from AgentTool at where at.agentId = :agentId")
    int deleteByAgentId(@Param("agentId") UUID agentId);

    @Modifying(flushAutomatically = true)
    @Query("delete from AgentTool at where at.toolId = :toolId")
    int deleteByToolId(@Param("toolId") UUID toolId);

    @Modifying(flushAutomatically = true)
    @Query("delete from AgentTool at where at.agentId in (:agentIds)")
    int deleteByAgentIdIn(@Param("agentIds") Collection<UUID> agentIds);
}
