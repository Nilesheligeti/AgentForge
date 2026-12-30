package com.agentforge.delegation;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DelegationHistoryRepository extends JpaRepository<DelegationHistoryRecord, UUID> {
    List<DelegationHistoryRecord> findByRunIdOrderByDepthAscStartedAtAsc(UUID runId);

    List<DelegationHistoryRecord> findByRunIdIn(Collection<UUID> runIds);
}
