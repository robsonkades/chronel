-- Sample ledger. All amounts are in BRL.
create table demo_invoice (
    number bigint primary key,
    customer_id bigint not null,
    issued_on date not null,
    amount decimal(12, 2) not null,
    paid decimal(12, 2) not null
);

insert into demo_invoice (number, customer_id, issued_on, amount, paid) values
    (1001, 123, date '2025-01-15', 120.00, 120.00),
    (1002, 456, date '2025-03-20', 250.00, 200.00),
    (1003, 789, date '2025-05-08',  89.90,  89.90),
    (1004, 123, date '2025-07-10', 175.50,   0.00),
    (1005, 456, date '2025-10-21',  49.90,  49.90);

create table demo_delivery (
    id varchar(64) primary key,
    access_key varchar(64) not null unique,
    invoice_number bigint not null references demo_invoice(number),
    delivered_at timestamp with time zone
);

create table demo_seat (
    seat varchar(4) primary key,
    hold_id uuid,
    expires_at timestamp with time zone,
    confirmed boolean not null default false
);

insert into demo_seat (seat) values ('A1'), ('A2'), ('A3');
