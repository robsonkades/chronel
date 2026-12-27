-- sqlserver-striped only. Includes the registry. Do not apply to a standard queue.
IF OBJECT_ID(N'chronel_task', N'U') IS NULL
    BEGIN
        CREATE TABLE chronel_task (
            task_name            VARCHAR(128) COLLATE Latin1_General_100_BIN2 NOT NULL,
            task_id              VARCHAR(128) COLLATE Latin1_General_100_BIN2 NOT NULL,
            payload              NVARCHAR(MAX) NOT NULL,
            recurrence           NVARCHAR(MAX) NULL,
            scheduled_time       DATETIMEOFFSET(6) NOT NULL,
            execution_time       DATETIMEOFFSET(6) NOT NULL,
            priority             INTEGER NOT NULL,
            paused               BIT NOT NULL,
            picked               BIT NOT NULL,
            picked_by            UNIQUEIDENTIFIER,
            claim_token          UNIQUEIDENTIFIER,
            last_heartbeat       DATETIMEOFFSET(6),
            last_success         DATETIMEOFFSET(6),
            last_failure         DATETIMEOFFSET(6),
            consecutive_failures INTEGER NOT NULL CHECK (consecutive_failures >= 0),
            version              BIGINT NOT NULL,
            lane                 AS (CONVERT(INT, HASHBYTES('SHA2_256', task_id)) & 31) PERSISTED,
            PRIMARY KEY NONCLUSTERED (task_name, task_id),
            CONSTRAINT chronel_ownership CHECK (
                (picked = 1 AND picked_by IS NOT NULL AND claim_token IS NOT NULL AND last_heartbeat IS NOT NULL)
                    OR (picked = 0 AND picked_by IS NULL AND claim_token IS NULL AND last_heartbeat IS NULL)
                )
        )

        -- Stable placement keeps both lease transitions off secondary indexes.
        CREATE UNIQUE CLUSTERED INDEX chronel_lane ON chronel_task (lane, task_name, task_id)
            WITH (ALLOW_PAGE_LOCKS = OFF)

        -- Shared starting range only. A gap or restart never advances a task or grants ownership.
        CREATE SEQUENCE chronel_turn AS BIGINT START WITH 0 INCREMENT BY 1 CACHE 1024
    END
ELSE
    IF COL_LENGTH(N'chronel_task', N'recurrence') IS NULL
    ALTER TABLE chronel_task
        ADD recurrence NVARCHAR(MAX) NULL;

IF OBJECT_ID(N'chronel_registry', N'U') IS NULL
CREATE TABLE chronel_registry (
    registry_id VARCHAR(64) NOT NULL,
    task_name   VARCHAR(128) COLLATE Latin1_General_100_BIN2 NOT NULL,
    PRIMARY KEY (registry_id, task_name)
);
