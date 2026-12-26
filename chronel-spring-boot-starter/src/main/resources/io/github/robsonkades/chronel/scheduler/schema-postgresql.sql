-- For registry mode, run SET chronel.acquisition = 'registry' in this session first.
CREATE TABLE IF NOT EXISTS chronel_task (
    task_name
    VARCHAR (
    128
) COLLATE "C" NOT NULL,
    task_id VARCHAR (
    128
) COLLATE "C" NOT NULL,
    payload TEXT NOT NULL,
    recurrence TEXT NULL,
    scheduled_time TIMESTAMP (
    6
) WITH TIME ZONE NOT NULL,
      execution_time TIMESTAMP (6)
  WITH TIME ZONE NOT NULL,
      priority INTEGER NOT NULL,
      paused BOOLEAN NOT NULL,
      picked BOOLEAN NOT NULL,
      picked_by UUID,
      claim_token UUID,
      last_heartbeat TIMESTAMP (6)
  WITH TIME ZONE,
      last_success TIMESTAMP (6)
  WITH TIME ZONE,
      last_failure TIMESTAMP (6)
  WITH TIME ZONE,
      consecutive_failures INTEGER NOT NULL CHECK (consecutive_failures >= 0),
    version BIGINT NOT NULL,
    PRIMARY KEY (
    task_name,
    task_id
),
    CONSTRAINT chronel_ownership CHECK (
(
    picked
    AND
    picked_by
    IS
    NOT
    NULL
    AND
    claim_token
    IS
    NOT
    NULL
    AND
    last_heartbeat
    IS
    NOT
    NULL
)
    OR (
    NOT
    picked
    AND
    picked_by
    IS
    NULL
    AND
    claim_token
    IS
    NULL
    AND
    last_heartbeat
    IS
    NULL
)
    )
    );

ALTER TABLE chronel_task
    ADD COLUMN IF NOT EXISTS recurrence TEXT NULL;

CREATE INDEX IF NOT EXISTS chronel_due ON chronel_task (execution_time, priority DESC, task_name, task_id)
    WHERE NOT picked AND NOT paused;

CREATE INDEX IF NOT EXISTS chronel_expired ON chronel_task (last_heartbeat)
    WHERE picked;

DO
'
BEGIN
    IF current_setting(''chronel.acquisition'', TRUE) IN (''registry'', ''postgresql-join'') THEN
        CREATE TABLE IF NOT EXISTS chronel_registry (
            registry_id VARCHAR(64) NOT NULL,
            task_name   VARCHAR(128) COLLATE "C" NOT NULL,
            PRIMARY KEY (registry_id, task_name)
        );
    END IF;
END';
