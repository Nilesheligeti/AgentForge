package com.agentforge.model;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ModelConnectionRepository extends JpaRepository<ModelConnection, UUID> {

    List<ModelConnection> findByWorkspaceIdOrderByNameAsc(UUID workspaceId);

    boolean existsByWorkspaceIdAndName(UUID workspaceId, String name);

    boolean existsByWorkspaceIdAndNameAndIdNot(UUID workspaceId, String name, UUID id);

    @Modifying(flushAutomatically = true)
    @Query("delete from ModelConnection m where m.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
