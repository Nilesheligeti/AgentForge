package com.agentforge.agent;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentRepository extends JpaRepository<Agent, UUID> {

    Page<Agent> findByWorkspaceId(UUID workspaceId, Pageable pageable);

    Page<Agent> findByWorkspaceIdAndNameContainingIgnoreCase(UUID workspaceId, String name, Pageable pageable);

    boolean existsByWorkspaceIdAndName(UUID workspaceId, String name);

    boolean existsByWorkspaceIdAndNameAndIdNot(UUID workspaceId, String name, UUID id);

    @Query("select a.id from Agent a where a.workspaceId = :workspaceId")
    List<UUID> findIdsByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    @Modifying(flushAutomatically = true)
    @Query("update Agent a set a.modelConnectionId = null where a.modelConnectionId = :connectionId")
    int clearModelConnection(@Param("connectionId") UUID connectionId);

    @Modifying(flushAutomatically = true)
    @Query("delete from Agent a where a.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
