package com.agentforge.workflow;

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

public interface WorkflowRepository extends JpaRepository<Workflow, UUID> {

    Page<Workflow> findByWorkspaceId(UUID workspaceId, Pageable pageable);

    Page<Workflow> findByWorkspaceIdAndNameContainingIgnoreCase(UUID workspaceId, String name, Pageable pageable);

    boolean existsByWorkspaceIdAndName(UUID workspaceId, String name);

    boolean existsByWorkspaceIdAndNameAndIdNot(UUID workspaceId, String name, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Workflow w where w.id = :id")
    Optional<Workflow> findByIdForUpdate(@Param("id") UUID id);

    @Query("select w.id from Workflow w where w.workspaceId = :workspaceId")
    List<UUID> findIdsByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    @Modifying(flushAutomatically = true)
    @Query("delete from Workflow w where w.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
