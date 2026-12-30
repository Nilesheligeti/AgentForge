package com.agentforge.delegation;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DelegationRunRepository extends JpaRepository<DelegationRun, UUID> {
    Page<DelegationRun> findByWorkspaceIdOrderByCreatedAtDesc(UUID workspaceId, Pageable pageable);

    List<DelegationRun> findByWorkspaceIdOrderByCreatedAtDesc(UUID workspaceId);
}
