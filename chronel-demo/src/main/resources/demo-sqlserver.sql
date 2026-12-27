-- Seed each demo table only on first creation. Keep payments and reservations across restarts.
IF OBJECT_ID(N'demo_invoice', N'U') IS NULL
BEGIN
    CREATE TABLE demo_invoice (
        number      BIGINT PRIMARY KEY,
        customer_id BIGINT NOT NULL,
        issued_on   DATE NOT NULL,
        amount      DECIMAL(12, 2) NOT NULL,
        paid        DECIMAL(12, 2) NOT NULL
    )

    INSERT INTO demo_invoice (number, customer_id, issued_on, amount, paid)
    VALUES (1001, 123, '20250115', 120.00, 120.00),
           (1002, 456, '20250320', 250.00, 200.00),
           (1003, 789, '20250508', 89.90, 89.90),
           (1004, 123, '20250710', 175.50, 0.00),
           (1005, 456, '20251021', 49.90, 49.90)
END;

IF OBJECT_ID(N'demo_customer_schedule', N'U') IS NULL
    CREATE TABLE demo_customer_schedule (
        customer_id BIGINT PRIMARY KEY,
        task_id     VARCHAR(128) NOT NULL
    );

IF OBJECT_ID(N'demo_delivery', N'U') IS NULL
    CREATE TABLE demo_delivery (
        id             VARCHAR(64) PRIMARY KEY,
        access_key     VARCHAR(64) NOT NULL UNIQUE,
        invoice_number BIGINT NOT NULL REFERENCES demo_invoice (number),
        delivered_at   DATETIMEOFFSET(6)
    );

IF OBJECT_ID(N'demo_seat', N'U') IS NULL
BEGIN
    CREATE TABLE demo_seat (
        seat       VARCHAR(4) PRIMARY KEY,
        hold_id    UNIQUEIDENTIFIER,
        expires_at DATETIMEOFFSET(6),
        confirmed  BIT NOT NULL DEFAULT 0
    )

    INSERT INTO demo_seat (seat) VALUES ('A1'), ('A2'), ('A3')
END;
