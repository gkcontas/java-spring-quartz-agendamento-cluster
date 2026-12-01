-- Every execution of every probe, Quartz or ShedLock, one row each. The start is
-- written in its own autocommit before the work begins, so a node killed mid-run
-- leaves a RUNNING row behind: that is how an abandoned execution shows up.
create table job_execution (
    id           bigserial    primary key,
    engine       varchar(16)  not null,
    job_name     varchar(200) not null,
    node         varchar(64)  not null,
    scheduled_at timestamptz  not null,
    started_at   timestamptz  not null,
    finished_at  timestamptz,
    recovering   boolean      not null default false,
    outcome      varchar(16)  not null
);

create index idx_job_execution_job on job_execution (job_name, scheduled_at);

-- Settlement works on these in committed batches. settle_count exists only to prove
-- that a recovered (re-executed) settlement never settles the same payment twice.
create table payment (
    id           bigserial     primary key,
    amount       numeric(12,2) not null,
    status       varchar(16)   not null,
    settled_at   timestamptz,
    settled_by   varchar(64),
    settle_count int           not null default 0
);

create index idx_payment_pending on payment (id) where status = 'PENDING';

create table invoice (
    id         bigserial     primary key,
    customer   varchar(120)  not null,
    amount     numeric(12,2) not null,
    remind_at  timestamptz   not null,
    created_at timestamptz   not null default now()
);

-- One reminder per invoice: the reminder job is recoverable, so it may run twice.
create table invoice_reminder (
    invoice_id bigint      primary key references invoice (id),
    node       varchar(64) not null,
    sent_at    timestamptz not null
);

create table shedlock (
    name       varchar(64)  primary key,
    lock_until timestamptz  not null,
    locked_at  timestamptz  not null,
    locked_by  varchar(255) not null
);
