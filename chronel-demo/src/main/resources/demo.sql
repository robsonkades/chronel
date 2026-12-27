-- Sample ledger. All amounts are in BRL.
CREATE TABLE demo_invoice (
    number      BIGINT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    issued_on   DATE NOT NULL,
    amount      DECIMAL(12, 2) NOT NULL,
    paid        DECIMAL(12, 2) NOT NULL
);

INSERT INTO demo_invoice (number, customer_id, issued_on, amount, paid)
VALUES (1001, 123, DATE '2025-01-15', 120.00, 120.00),
       (1002, 456, DATE '2025-03-20', 250.00, 200.00),
       (1003, 789, DATE '2025-05-08', 89.90, 89.90),
       (1004, 123, DATE '2025-07-10', 175.50, 0.00),
       (1005, 456, DATE '2025-10-21', 49.90, 49.90);

CREATE TABLE demo_customer_schedule (
    customer_id BIGINT PRIMARY KEY,
    task_id     VARCHAR(128) NOT NULL
);

CREATE TABLE demo_delivery (
    id             VARCHAR(64) PRIMARY KEY,
    access_key     VARCHAR(64) NOT NULL UNIQUE,
    invoice_number BIGINT NOT NULL REFERENCES demo_invoice (number),
    delivered_at   TIMESTAMP WITH TIME ZONE
);

CREATE TABLE demo_seat (
    seat       VARCHAR(4) PRIMARY KEY,
    hold_id    UUID,
    expires_at TIMESTAMP WITH TIME ZONE,
    confirmed  BOOLEAN NOT NULL DEFAULT FALSE
);

INSERT INTO demo_seat (seat)
VALUES ('A1'),
       ('A2'),
       ('A3');
