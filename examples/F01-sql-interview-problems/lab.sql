begin;
set local time zone 'UTC';
set local statement_timeout = '10s';
set local plpgsql.check_asserts = on;

create temporary table employee (
    id int primary key, dept text not null, salary int check (salary >= 0)
);
insert into employee values
    (1,'A',90), (2,'A',90), (3,'A',70), (4,'A',null),
    (5,'B',40), (6,'C',null), (7,'D',50), (8,'D',40), (9,'D',40);

create temporary table customer (id int primary key);
insert into customer values (1),(2),(3),(4),(5);

create temporary table purchase (
    id int primary key,
    customer_id int references customer(id),
    paid_at timestamptz not null,
    amount int not null check (amount >= 0)
);
insert into purchase values
    (11,1,'2025-01-01 00:00Z',20),
    (12,1,'2025-01-01 00:00Z',20),
    (13,2,'2025-01-31 23:59:59.999999Z',50),
    (14,2,'2025-02-01 00:00Z',70),
    (15,3,'2025-02-15 12:00Z',60),
    (16,null,'2025-02-10 00:00Z',10),
    (17,4,'2025-01-30 12:00Z',80),
    (18,4,'2025-03-01 00:00Z',90),
    (19,5,'2024-01-02 00:00Z',30);

create temporary table refund (
    id int primary key, purchase_id int not null references purchase(id),
    amount int not null check (amount > 0)
);
insert into refund values (1,11,3),(2,11,2),(3,13,10);

create temporary view ranked as
select id, dept, salary,
       dense_rank() over (partition by dept order by salary desc) as pay_rank
from employee
where salary is not null;

create temporary view jan_only as
select c.id
from customer c
where exists (
    select 1 from purchase p
    where p.customer_id = c.id
      and p.paid_at >= timestamptz '2025-01-01 00:00Z'
      and p.paid_at <  timestamptz '2025-02-01 00:00Z'
)
and not exists (
    select 1 from purchase p
    where p.customer_id = c.id
      and p.paid_at >= timestamptz '2025-02-01 00:00Z'
      and p.paid_at <  timestamptz '2025-03-01 00:00Z'
);

create temporary view january as
with refunded as (
    select purchase_id, sum(amount) as total
    from refund group by purchase_id
)
select c.id, count(p.id) as orders,
       coalesce(sum(p.amount - coalesce(r.total, 0)), 0) as net
from customer c
left join purchase p on p.customer_id = c.id
    and p.paid_at >= timestamptz '2025-01-01 00:00Z'
    and p.paid_at <  timestamptz '2025-02-01 00:00Z'
left join refunded r on r.purchase_id = p.id
group by c.id;

create temporary view timeline as
select id, customer_id, paid_at, amount,
       sum(amount) over (
           partition by customer_id order by paid_at, id
           rows between unbounded preceding and current row
       ) as running,
       lag(amount) over (partition by customer_id order by paid_at, id) as previous
from purchase
where customer_id is not null;

select * from ranked where pay_rank <= 2 order by dept, pay_rank, id;
select * from jan_only order by id;
select * from january order by id;
select id, sum(amount) as gross from (
    select customer_id as id, amount from purchase
    where paid_at >= timestamptz '2025-01-01 00:00Z'
      and paid_at <  timestamptz '2025-02-01 00:00Z'
      and customer_id is not null
) as paid
group by id having count(*) >= 2 order by id;
select id, running, previous from timeline where customer_id = 1 order by paid_at, id;

do $$
begin
    assert (select array_agg(id order by id) from ranked where pay_rank=1) = array[1,2,5,7];
    assert (select array_agg(id order by id) from ranked where pay_rank=2) = array[3,8,9];
    assert (select array_agg(id order by id) from jan_only) = array[1,4];
    assert (select count(*) from customer where id not in
            (select customer_id from purchase where id in (14,15,16))) = 0;
    assert (select array_agg(orders order by id) from january) = array[2,1,0,1,0]::bigint[];
    assert (select array_agg(net order by id) from january) = array[35,40,0,80,0]::numeric[];
    assert (select array_agg(id order by id) from january where orders>=2) = array[1];
    assert (select array_agg(running order by id) from timeline where customer_id=1)
           = array[20,40]::bigint[];
    assert (select previous is null from timeline where id=11);
    assert (select previous from timeline where id=12) = 20;
end $$;
rollback;
