-- API callers. Only the SHA-256 hash of a key is stored.
create table api_client (
    id                  varchar(40)    primary key,
    key_sha256          char(64)       not null unique,
    requests_per_minute integer        not null check (requests_per_minute > 0),
    max_concurrent      integer        not null check (max_concurrent > 0),
    daily_budget_usd    numeric(12, 4) not null check (daily_budget_usd > 0),
    active              boolean        not null default true,
    created_at          timestamptz    not null
);

-- Background jobs and their results. owner is null when access is disabled.
create table job (
    id                 varchar(36)    primary key,
    owner              varchar(40),
    type               varchar(20)    not null,
    status             varchar(20)    not null,
    question           text           not null,
    fact_check         boolean,
    created_at         timestamptz    not null,
    started_at         timestamptz,
    finished_at        timestamptz,
    estimated_cost_usd numeric(12, 4),
    result             jsonb,
    error              jsonb
);
create index job_owner_created_at on job (owner, created_at desc);
create index job_finished_at on job (finished_at) where finished_at is not null;
create index job_unfinished on job (status) where status in ('QUEUED', 'RUNNING');

-- What each finished request cost: daily budgets and billing. client_id is null when access is disabled.
create table usage_charge (
    id         bigserial      primary key,
    client_id  varchar(40),
    kind       varchar(20)    not null,
    reference  varchar(36),
    cost_usd   numeric(12, 4) not null,
    charged_at timestamptz    not null
);
create index usage_charge_charged_at on usage_charge (charged_at);
create index usage_charge_client_charged_at on usage_charge (client_id, charged_at);
