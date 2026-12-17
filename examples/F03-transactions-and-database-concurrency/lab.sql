set statement_timeout = '15s';
set plpgsql.check_asserts = on;
create extension dblink;
create table stock (
    id int primary key,
    available int not null check (available >= 0),
    version int not null default 0
);
insert into stock(id,available) values (1,10),(2,10);
create table duty(id int primary key, active boolean not null);
insert into duty values (1,true),(2,true);
create table receipt (request_id text primary key, amount int not null check (amount>0));

select dblink_connect('peer', 'host=/tmp dbname=postgres user=postgres');
select dblink_exec('peer', 'set statement_timeout = ''10s''');

-- A committed change makes the version observed by the first reader stale.
do $$
declare v int; changed int;
begin
    select version into v from stock where id=1;
    perform dblink_exec('peer',
        'update stock set available=available-3, version=version+1 where id=1');
    update stock set available=available-4, version=version+1
    where id=1 and version=v and available>=4;
    get diagnostics changed = row_count;
    assert changed = 0;
    assert (select available from stock where id=1) = 7;
end $$;

-- PostgreSQL repeatable read retains the snapshot and rejects a conflicting update.
begin isolation level repeatable read;
select available from stock where id=1;
select dblink_exec('peer',
    'update stock set available=available-2, version=version+1 where id=1');
do $$
begin
    assert (select available from stock where id=1) = 7;
    begin
        update stock set available=available-1 where id=1;
        raise exception 'expected a serialization failure';
    exception when serialization_failure then
        raise notice 'stale snapshot SQLSTATE %', sqlstate;
    end;
end $$;
rollback;

-- Replay the decision in a new transaction against the current stock.
begin isolation level repeatable read;
do $$
begin
    assert (select available from stock where id=1) = 5;
    update stock set available=available-1, version=version+1 where id=1 and available>=1;
    assert found;
end $$;
commit;

-- Each writer sees two people. They modify different rows.
begin isolation level repeatable read;
select dblink_exec('peer', 'begin isolation level repeatable read');
do $$
declare remote_count int;
begin
    assert (select count(*) from duty where active) = 2;
    select n into remote_count from dblink('peer',
        'select count(*)::int from duty where active') as t(n int);
    assert remote_count = 2;
    perform dblink_exec('peer','update duty set active=false where id=2');
    perform dblink_exec('peer','commit');
    update duty set active=false where id=1;
end $$;
commit;
do $$ begin
    assert (select count(*) from duty where active) = 0;
    raise notice 'write skew reproduced';
end $$;

-- Repeat the same decision under serializable isolation.
update duty set active=true;
begin isolation level serializable;
select dblink_exec('peer', 'begin isolation level serializable');
do $$
declare remote_count int;
begin
    assert (select count(*) from duty where active) = 2;
    select n into remote_count from dblink('peer',
        'select count(*)::int from duty where active') as t(n int);
    assert remote_count = 2;
    perform dblink_exec('peer','update duty set active=false where id=2');
    perform dblink_exec('peer','commit');
    begin
        update duty set active=false where id=1;
        raise exception 'expected write skew prevention';
    exception when serialization_failure then
        raise notice 'write skew prevented SQLSTATE %', sqlstate;
    end;
end $$;
rollback;
do $$ begin
    assert (select count(*) from duty where active) = 1;
end $$;

-- Lock cycle. Bias detection to the local backend for this isolated experiment.
set deadlock_timeout = '100ms';
select dblink_exec('peer', 'set deadlock_timeout = ''5s''');
select dblink_exec('peer', 'begin');
select dblink_exec('peer', 'update stock set available=available where id=2');
do $$
declare peer_pid int; deadline timestamptz;
begin
    select pid into peer_pid from dblink('peer','select pg_backend_pid()') as t(pid int);
    perform id from stock where id=1 for update;
    perform dblink_send_query('peer','select id from stock where id=1 for update');
    deadline := clock_timestamp() + interval '3 seconds';
    while not (pg_backend_pid() = any(pg_blocking_pids(peer_pid))) loop
        if clock_timestamp() > deadline then raise exception 'wait not observed'; end if;
        perform pg_sleep(0.01);
    end loop;
    begin
        perform id from stock where id=2 for update;
        raise exception 'expected deadlock';
    exception when deadlock_detected then
        raise notice 'cycle SQLSTATE %', sqlstate;
    end;
end $$;
-- The DO statement committed, releasing row 1. Drain both async result calls.
select * from dblink_get_result('peer') as t(id int);
select * from dblink_get_result('peer') as t(id int);
select dblink_exec('peer','rollback');

-- Database backstops and command identity.
do $$
begin
    begin
        update stock set available=-1 where id=1;
        raise exception 'missing check';
    exception when check_violation then
        raise notice 'constraint SQLSTATE %', sqlstate;
    end;
    insert into receipt values ('r1',4);
    insert into receipt values ('r1',4) on conflict (request_id) do nothing;
    assert not found;
    assert (select count(*) from receipt) = 1;
    assert (select available from stock where id=1) = 4;
end $$;
select dblink_disconnect('peer');
select * from stock order by id;
