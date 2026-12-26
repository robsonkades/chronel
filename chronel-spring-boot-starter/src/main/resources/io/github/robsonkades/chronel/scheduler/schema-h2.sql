-- For registry mode, run SET @chronel_acquisition = 'registry' in this session first.
CREATE TABLE IF NOT EXISTS chronel_task (
    task_name
    VARCHAR (
    128
) NOT NULL,
    task_id VARCHAR (
    128
) NOT NULL,
    payload VARCHAR (
    65535
) NOT NULL,
    recurrence VARCHAR (
    65535
) NULL,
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
    ADD COLUMN IF NOT EXISTS recurrence VARCHAR (65535) NULL;

CREATE INDEX IF NOT EXISTS chronel_due ON chronel_task (picked, paused, execution_time, priority DESC, task_name, task_id);

CREATE INDEX IF NOT EXISTS chronel_expired ON chronel_task (picked, last_heartbeat);

EXECUTE IMMEDIATE CASE
                      WHEN @chronel_acquisition = 'registry' THEN
                          'CREATE TABLE IF NOT EXISTS chronel_registry (
                              registry_id VARCHAR(64) NOT NULL,
                              task_name   VARCHAR(128) NOT NULL,
                              PRIMARY KEY (registry_id, task_name)
                          )'
                      ELSE ''
    END;
