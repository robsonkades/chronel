-- mysql-striped only. Includes the registry. Do not apply to a standard queue.
CREATE TABLE IF NOT EXISTS chronel_task (
    task_name
    VARCHAR (
    128
) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR (
    128
) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload LONGTEXT NOT NULL,
    recurrence LONGTEXT NULL,
    scheduled_time DATETIME (
    6
) NOT NULL,
    execution_time DATETIME (
    6
) NOT NULL,
    priority INTEGER NOT NULL,
    paused BOOLEAN NOT NULL,
    picked BOOLEAN NOT NULL,
    picked_by BINARY (
    16
),
    claim_token BINARY (
    16
),
    last_heartbeat DATETIME (
    6
),
    last_success DATETIME (
    6
),
    last_failure DATETIME (
    6
),
    consecutive_failures INTEGER NOT NULL CHECK (
    consecutive_failures
    >=
    0
),
    version BIGINT NOT NULL,
    lane TINYINT UNSIGNED NOT NULL DEFAULT (
    CRC32(
    task_id
) & 31),
    CONSTRAINT chronel_lane CHECK (
    lane = (
    CRC32(
    task_id
) & 31)),
    PRIMARY KEY (
    lane,
    task_name,
    task_id
),
    UNIQUE KEY chronel_key (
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
    ) ENGINE=InnoDB ROW_FORMAT=REDUNDANT DEFAULT CHARSET=utf8mb4;

-- MySQL 8.0 lacks ADD COLUMN IF NOT EXISTS.
SET
@chronel_ddl = IF(
    EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
            AND TABLE_NAME = 'chronel_task'
            AND COLUMN_NAME = 'recurrence'
    ),
    'DO 0',
    'ALTER TABLE chronel_task ADD recurrence LONGTEXT NULL'
);

PREPARE chronel_statement FROM @chronel_ddl;

EXECUTE chronel_statement;

DEALLOCATE PREPARE chronel_statement;

CREATE TABLE IF NOT EXISTS chronel_registry (
    registry_id
    VARCHAR (
    64
) NOT NULL,
    task_name VARCHAR (
    128
) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (
    registry_id,
    task_name
)
    ) ENGINE=InnoDB;

SET
@chronel_ddl = NULL;
