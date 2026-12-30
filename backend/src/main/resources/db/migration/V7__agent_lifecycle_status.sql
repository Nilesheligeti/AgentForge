-- Phase 4: Persist agent lifecycle status.
-- Allowed values: CREATED, CONFIGURED, CONNECTED, TESTED, READY, FAILED.

ALTER TABLE agents
    ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'CONFIGURED';

ALTER TABLE agents
    ADD CONSTRAINT ck_agents_status
    CHECK (status IN ('CREATED', 'CONFIGURED', 'CONNECTED', 'TESTED', 'READY', 'FAILED'));
