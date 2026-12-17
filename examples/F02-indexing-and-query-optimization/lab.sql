set time zone 'UTC';
set statement_timeout = '30s';
set plpgsql.check_asserts = on;

create temporary table orders (
    id bigint primary key,
    tenant int not null,
    state text not null,
    created_at timestamptz not null,
    amount int not null
);
insert into orders
select i, i % 10, case when (i / 10) % 5 = 0 then 'OPEN' else 'PAID' end,
       timestamptz '2025-01-01 00:00Z' + (i / 100) * interval '1 minute',
       100 + i % 999
from generate_series(1,100000) as g(i);

vacuum analyze orders;
create temporary view feed as
select created_at, id, amount from orders where tenant=7 and state='PAID';

explain (analyze, buffers, timing off, costs off)
select * from feed order by created_at desc, id desc limit 20;

create index orders_feed on orders
    (tenant, state, created_at desc, id desc) include (amount);
analyze orders;
explain (analyze, buffers, timing off, costs off)
select * from feed order by created_at desc, id desc limit 20;

explain (analyze, buffers, timing off, costs off)
select * from feed order by created_at desc, id desc offset 6000 limit 20;

select created_at as last_time, id as last_id from feed
order by created_at desc, id desc offset 5999 limit 1
\gset
\echo Saved cursor :last_time :last_id

explain (analyze, buffers, timing off, costs off)
select * from feed
where (created_at,id) < (:'last_time'::timestamptz, :last_id)
order by created_at desc, id desc limit 20;

create temporary view by_offset as
select * from feed order by created_at desc, id desc offset 6000 limit 20;
create temporary view by_cursor as
select * from feed
where (created_at,id) < (:'last_time'::timestamptz, :last_id)
order by created_at desc, id desc limit 20;

explain (analyze, buffers, timing off, costs off)
select count(*) from feed where date_trunc('hour', created_at) = timestamptz '2025-01-01 04:00Z';
explain (analyze, buffers, timing off, costs off)
select count(*) from feed where created_at >= timestamptz '2025-01-01 04:00Z'
                         and created_at <  timestamptz '2025-01-01 05:00Z';

do $$
begin
    assert (select count(*) from feed) = 8000;
    assert (select count(*) from by_cursor) = 20;
    assert (select array_agg(id order by created_at desc, id desc) from by_cursor)
         = (select array_agg(id order by created_at desc, id desc) from by_offset);
    assert (select count(*) from feed
            where date_trunc('hour', created_at) = timestamptz '2025-01-01 04:00Z') = 480;
    assert (select count(*) from feed
            where created_at >= timestamptz '2025-01-01 04:00Z'
              and created_at < timestamptz '2025-01-01 05:00Z') = 480;
end $$;

create temporary table original_page as select * from by_cursor;
insert into orders values (100001,7,'PAID','2025-01-02 00:00Z',123);
do $$
begin
    assert not exists (select * from original_page except all select * from by_cursor);
    assert not exists (select * from by_cursor except all select * from original_page);
    assert exists (select * from by_offset except all select * from original_page);
end $$;
