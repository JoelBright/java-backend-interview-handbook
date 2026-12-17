set time zone 'UTC';
set statement_timeout = '20s';
set lock_timeout = '2s';
set plpgsql.check_asserts = on;

create table product (
    tenant int not null, sku text not null, current_price int not null check(current_price>=0),
    primary key(tenant,sku)
);
create table sale (
    tenant int not null, id bigint not null, total_cents int not null check(total_cents>=0),
    primary key(tenant,id)
);
create table item (
    tenant int not null, sale_id bigint not null, line_no int not null,
    sku text not null, quantity int not null check(quantity>0),
    unit_cents int not null check(unit_cents>=0),
    primary key(tenant,sale_id,line_no),
    foreign key(tenant,sale_id) references sale(tenant,id),
    foreign key(tenant,sku) references product(tenant,sku)
);
insert into product values (1,'A',120),(1,'B',40),(2,'A',80);
insert into sale values (1,7,280),(2,7,80);
insert into item values (1,7,1,'A',2,120),(1,7,2,'B',1,40),(2,7,1,'A',1,80);
update product set current_price=170 where tenant=1 and sku='A';

create view reconciliation as
select s.tenant,s.id,s.total_cents,coalesce(sum(i.quantity::bigint*i.unit_cents),0) as expected
from sale s left join item i on (s.tenant,s.id)=(i.tenant,i.sale_id)
group by s.tenant,s.id;
do $$
begin
    assert not exists (select from reconciliation where total_cents<>expected);
    assert (select expected from reconciliation where tenant=1 and id=7)=280;
    begin
        insert into item values(2,7,2,'B',1,40);
        raise exception 'cross-tenant reference accepted';
    exception when foreign_key_violation then
        raise notice 'tenant boundary enforced';
    end;
end $$;

create table sale_event (
    tenant int not null, sale_id bigint not null, event_id bigint not null,
    at_time timestamptz not null, kind text not null,
    primary key(tenant,at_time,event_id),
    foreign key(tenant,sale_id) references sale(tenant,id)
) partition by range(at_time);
create table event_jan partition of sale_event
    for values from ('2025-01-01 00:00Z') to ('2025-02-01 00:00Z');
create table event_feb partition of sale_event
    for values from ('2025-02-01 00:00Z') to ('2025-03-01 00:00Z');
insert into sale_event values
    (1,7,10,'2025-01-31 23:59:59Z','created'),
    (1,7,11,'2025-02-01 00:00Z','paid'),
    (2,7,12,'2025-02-02 00:00Z','created');
explain (costs off)
select kind from sale_event where tenant=1 and at_time >= '2025-02-01 00:00Z'
                                    and at_time < '2025-03-01 00:00Z';
do $$
begin
    assert (select count(*) from event_jan)=1;
    assert (select count(*) from event_feb)=2;
    begin
        insert into sale_event values (1,7,13,'2025-03-01 00:00Z','shipped');
        raise exception 'expected a missing partition';
    exception when check_violation then
        raise notice 'missing partition detected';
    end;
end $$;

-- Expand. The old column owns the value during overlap.
begin;
alter table sale add column total_minor bigint;
create function mirror_total() returns trigger language plpgsql as $$
begin
    new.total_minor := new.total_cents;
    return new;
end $$;
create trigger mirror before insert or update on sale
    for each row execute function mirror_total();
commit;
insert into sale values (1,8,0);
do $$
begin
    assert (select total_minor from sale where tenant=1 and id=8)=0;
    assert (select count(*) from sale where total_minor is null)=2;
end $$;

-- Backfill a bounded, restartable batch. Each call is a separate statement.
create function fill_batch() returns int language plpgsql as $$
declare changed int;
begin
    with batch as (
        select tenant,id from sale where total_minor is null
        order by tenant,id limit 1 for update skip locked
    )
    update sale s set total_minor=s.total_cents
    from batch b where (s.tenant,s.id)=(b.tenant,b.id) and s.total_minor is null;
    get diagnostics changed = row_count;
    return changed;
end $$;
select fill_batch();
select fill_batch();
select fill_batch();

alter table sale add constraint total_ready
    check (total_minor is not null and total_minor>=0) not valid;
alter table sale validate constraint total_ready;
do $$
begin
    assert not exists (select from sale where total_minor is distinct from total_cents::bigint);
    assert fill_batch()=0;
end $$;

-- Cut over only after retiring every old writer and reader in this fixture.
begin;
drop trigger mirror on sale;
drop function mirror_total();
drop function fill_batch();
drop view reconciliation;
alter table sale alter column total_minor set not null;
alter table sale drop column total_cents;
create view reconciliation as
select s.tenant,s.id,s.total_minor,coalesce(sum(i.quantity::bigint*i.unit_cents),0) as expected
from sale s left join item i on (s.tenant,s.id)=(i.tenant,i.sale_id)
group by s.tenant,s.id;
commit;

insert into sale values (1,9,3000000000);
insert into item values (1,9,1,'A',20000000,150);
do $$
begin
    assert (select total_minor from sale where tenant=1 and id=9)=3000000000;
    assert not exists (select from reconciliation where total_minor<>expected);
end $$;
select * from reconciliation order by tenant,id;
