create table wallet (
    id integer primary key,
    balance bigint not null check (balance >= 0)
);
create table outbox (
    event_id uuid primary key,
    wallet_id integer not null references wallet(id),
    amount bigint not null check (amount > 0),
    sent boolean not null default false
);
create table audit_log (note text not null);
