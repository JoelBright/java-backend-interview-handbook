# F04 — Data modeling and scaling

## 1. Metadata and learning objectives

**Volume F · Databases and persistence · P0 · PostgreSQL 17 · Java 25 LTS handbook**

- **Prerequisites** · F01 on result grain, F02 on access paths, F03 on locking and E09 on connection budgets.
- **Goals** · Model tenant-safe relationships, distinguish duplicated state from historical facts, design read scaling and shard routing, and plan a migration while old and new binaries overlap.
- **Lab** · [Executable sales schema and staged migration](../../examples/F04-data-modeling-and-scaling/lab.sql). The fixture verifies constraints, range partition routing, backfill replay and a change from 32-bit to 64-bit totals.

[Scaling mechanisms](#4-internal-mechanics) · [SQL lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A product costs 120 when a customer buys two units. The catalog price later changes to 170. Should an old invoice change? Should an order summary be recomputed every time it is opened? Which database should serve a customer immediately after checkout?

The sale price is a historical fact, so it belongs on the line. The stored order total is a derived value with a maintenance obligation. A read replica can serve a historical report when its lag is acceptable. A checkout confirmation may require a primary read or a verified freshness boundary.

These choices start with access patterns, ownership, invariants and acceptable staleness. Scaling can move a decision from one transaction to several machines. Identify which database guarantees disappear at that boundary and how the design recovers them.

## 3. Fundamentals

### Model a fact at its natural grain

| Relation | Key | Meaning |
|---|---|---|
| product | tenant, sku | Current product state within one tenant |
| sale | tenant, id | One sale header and cached total |
| item | tenant, sale_id, line_no | One historical sale line at the agreed unit price |
| sale_event | tenant, at_time, event_id | An event routed by timestamp with a partition-compatible key |

A surrogate ID simplifies references but does not automatically express business uniqueness. A product SKU may be unique only per tenant. A foreign key on SKU alone could select another tenant's catalog entry. Composite keys in the fixture preserve the relationship. Authorization remains necessary to restrict which tenant a caller can query.

### Normalize by functional dependency

Suppose a spreadsheet stores sale ID, a repeating list of products, current product name, tenant address and a calculated sale total on every line.

- **First normal form.** Choose one row per intended fact and values appropriate to their domains. A repeating set of numbered product columns makes arbitrary line counts and constraints difficult. Model individual lines.
- **Second normal form.** A non-prime attribute should depend on the whole candidate key. A sale-level delivery instruction depends on the sale key, not the full line key, so repeating it on every line creates an update anomaly.
- **Third normal form.** For a nontrivial functional dependency, the determinant should be a superkey or the dependent attribute should be prime. In everyday modeling, separate attributes that depend transitively on a non-key description. A carrier's current support number belongs with the carrier when carrier ID determines that number.
- **Boyce–Codd normal form.** Every determinant of a nontrivial dependency is a superkey. Check candidate keys beyond the chosen primary key. Consider lossless joins and whether the decomposed schema can enforce important dependencies locally.

Historical values can have a different determinant. A product's current price depends on the current catalog entry. The agreed price depends on the sale line and its commercial terms. Keeping both can be the normalized representation of two different facts.

### Denormalization has a maintenance contract

A sale total is derivable from quantities and charged prices. Storing it can remove repeated aggregation on a hot read path. Before duplicating it, answer four questions.

1. Which facts are authoritative when the two values disagree?
2. Which write path updates the derived value and how does it handle concurrent edits?
3. How stale may a reader's summary be?
4. How will a reconciliation job detect and repair drift without overwriting a newer correction?

For a strongly consistent total, change lines and total in one transaction with an explicit concurrency strategy. For an asynchronous reporting projection, version the source and track projection progress. Rebuild from authoritative records after verifying retention and replay semantics.

## 4. Internal mechanics

### Replication, partitioning and sharding

```text
Application request
  -> authorized tenant
  -> routing directory and shard epoch
       -> shard A primary  -> read replicas
            -> January event partition
            -> February event partition
       -> shard B primary  -> read replicas
            -> local partitions
```

This conceptual architecture layers three independent choices. The lab implements local partitioning only.

| Mechanism | What changes | What remains difficult |
|---|---|---|
| Replication | Additional copies of state | Write coordination, lag, failover and fencing |
| Table partitioning | One logical table split into child relations | Same database resource ceiling and partition lifecycle |
| Sharding | Data ownership distributed across databases | Routing, resharding, cross-shard reads and transactions |
| Pooling | Reuse and bound client connections | Aggregate connections across applications, jobs and replicas |

### Replication and freshness

PostgreSQL physical streaming replication transfers WAL for cluster recovery and standby replay. Logical replication can publish selected changes through publications and subscriptions, subject to identity, schema and operation constraints. Ordinary logical replication does not automatically distribute all DDL or sequence state. Plan schema changes at subscribers too.

An asynchronous standby may lag after a primary commit. A successful synchronous acknowledgement depends on configuration. Receipt or durable flush of WAL is different from replay making the change visible to queries. PostgreSQL remote_apply can wait for replay on the selected synchronous standby. It does not make every replica equally fresh.

For read-your-writes use a primary read, a returned representation from the write, or a commit-related replay position checked against the chosen replica with a bounded fallback. A time-based sticky window is an approximation. A lag spike can exceed it. On failover, ensure the former primary is fenced and reassess any token tied to the previous replication timeline.

An available replica is not a backup. A mistaken deletion can replicate too. Restore drills need separate backups, recovery objectives and a verified procedure for replaying changes to an appropriate point.

### Partition routing and pruning

A PostgreSQL declarative partitioned parent routes rows to child tables. With RANGE partitioning, the lower bound is inclusive and the upper bound exclusive. Planning or execution can prune partitions when the query bounds prove they cannot contribute. The fixture's February query visits only event_feb.

Partition pruning and index selection are separate decisions. A pruned query may still scan the entire remaining partition. A query lacking the partition key may touch many children. Too many small partitions can add planning and maintenance overhead. Choose a period based on retention, write volume and the typical query interval.

A PostgreSQL 17 primary key or unique constraint on a partitioned table must include all partition key columns for this design. The example's key contains at_time. It does not enforce tenant-wide uniqueness of event_id across dates. If the event contract requires that stronger invariant, add an independently keyed deduplication record or reconsider partitioning. Create future partitions before the next boundary and test delayed historical arrivals.

### Shard selection and movement

A tenant key keeps most orders, inventory and local transactions together when a tenant fits on one shard. A single very large tenant can dominate a shard. Hashing by order ID spreads that tenant but turns customer history and inventory decisions into multi-shard work. A directory mapping logical buckets to physical owners lets operators move a subset without changing every client's hash function.

A conceptual resharding sequence follows.

1. Establish a source snapshot and a change position from which no intervening writes will be lost.
2. Copy records using stable key ranges. Apply subsequent changes idempotently and monitor lag.
3. Compare counts, keys, representative values and domain totals at an equivalent point. Counts alone can hide overwritten or misplaced rows.
4. Fence old writes, catch up to an agreed cutover position and atomically advance the routing epoch. Reject stale writers at the ownership boundary.
5. Monitor the new owner. A rollback after new writes requires reverse synchronization or a deliberate forward repair. Retain the old copy only under the agreed data handling policy.

A scatter-gather query over many shards needs bounded parallelism, deadlines, merge ordering and a policy for partial results. A transfer spanning independent databases no longer has a single local foreign key or local commit. Consider co-location, reservation and compensation or a supported distributed transaction protocol.

### Migration history and deployment order

Flyway records applied migrations in schema history. Versioned migrations are normally applied once in order with tracked checksums. Liquibase records changesets identified by author, ID and file path, with controls for contexts, preconditions and repeated execution. Choose one owner for production schema changes. Avoid competing automatic schema generation and migration systems.

Treat applied release migrations as immutable. Correct mistakes with reviewed follow-up changes. Validate migration history on both a clean schema and an upgrade from representative prior state. Check transaction restrictions. A PostgreSQL concurrent index build cannot run inside a normal transaction block. A migration tool's default transaction behavior may need a per-migration adjustment.

The lab uses explicit SQL phases rather than invoking either migration tool. It isolates data and deployment semantics from tool configuration. A versioned migration can add the column and compatibility logic. A separate resumable worker can own a long backfill. A later release can enforce constraints after verification.

## 5. Implementation

### Minimal migration pattern

Illustrative additive first step for a column that must support a larger range.

```sql
alter table sale add column total_minor bigint;
```

An existing row initially has null in the new column. A safe overlap needs an authoritative writer, a fallback for reads and a method of converging existing rows. The fixture uses a temporary trigger that copies the old total to the new column for every insert or update while old values remain authoritative.

During this phase a new client must keep writing the old representation within its range. Writing only the new column is incorrect because the trigger will overwrite it. A reader can use `coalesce(total_minor, total_cents::bigint)` during expansion. Cut over the writer and retire every dependency on the old column before the final destructive migration. The script simulates that coordination by controlling all clients inside a disposable database.

### Fixture contract

Tenant 1 sale 7 contains two units at 120 and one at 40. Tenant 2 sale 7 is a different order worth 80. The old application inserts a zero-value sale after expansion. The final application inserts 3,000,000,000 minor units, which exceed a signed 32-bit integer. The cast to bigint occurs before multiplication in reconciliation to avoid overflowing the intermediate product.

The script creates tables, functions, a trigger, partitions and views, then removes obsolete objects and the old column. Use only the disposable runner. It is a demonstration of the data transitions, not a production deployment script or a proof of zero downtime.

### Run the isolated PostgreSQL lab

From the repository root use Python 3.10 or later and a local Docker engine with the postgres:17-bookworm image already available.

```shell
python tools/run_postgres.py examples/F04-data-modeling-and-scaling/lab.sql
```

The [local runner](../../tools/run_postgres.py) starts a disposable PostgreSQL process without a network or published ports. It uses a private Unix socket inside the container, passes the script to psql and stops on SQL errors. Its temporary trust configuration belongs only to this isolated container. It accepts trusted handbook scripts. No existing database URL, host data directory or application credentials are used. The image tag tracks the PostgreSQL 17 patch family. Record the printed version when comparing runs.

### Complete lab and checks

```sql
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
```

## 6. Alternatives and trade-offs

| Approach | Choose when | Cost or failure mode |
|---|---|---|
| Normalized transactional tables | Shared facts change often and integrity matters | Read paths may need joins |
| Historical snapshot on a business record | The original fact must survive later changes | Retention and correction rules must be explicit |
| Materialized read model | Repeated expensive queries tolerate a defined refresh lag | Staleness and rebuild cost |
| Read replicas | Reads dominate and freshness requirements vary by operation | Lag, routing, failover and operational expense |
| Time partitioning | Queries and retention align with periods | Future partition creation, late data and key constraints |
| Hash sharding | Many balanced keys with largely local operations | Cross-key transactions and range scans |
| Directory-based ownership | Tenants need flexible placement and controlled moves | Highly available routing metadata and cache invalidation |
| Vertical scaling | The working set and write rate still fit one database | Hardware ceiling and failure domain remain |

An analytics workload can justify a separate reporting store before OLTP sharding is necessary. Measure CPU, I/O, lock contention, working set size and query plans. Splitting an inefficient unbounded query across ten databases can create ten expensive queries plus a merge operation.

## 7. Production considerations

### Size pools for peak topology

Suppose each primary permits 200 sessions. Reserve 40 for operations, replication-related clients, migrations and other workloads, leaving an application allocation of 160. With 16 peak application instances, a per-instance pool of 10 consumes the entire allocation if every pool targets that primary. Four surge instances reduce an equal share to 8. These are illustrative upper bounds. The useful concurrency may be lower.

A service that owns a separate pool for each of 12 shards can multiply connection counts even at low traffic. Calculate per-database and per-process budgets. Include worker pools, read replica connections, minimum idle settings and nested transactions. Keep acquisition timeout inside the operation deadline. Avoid holding a connection during unrelated remote calls. Monitor active, idle, pending, timeout and long-transaction metrics together.

A transaction pooler can reduce backend connection pressure but changes assumptions about session state. Verify temporary tables, session settings, prepared statements and notification behavior for the chosen pooling mode and version.

### A safe expand, migrate, contract sequence

| Phase | Reader | Writer | Gate before advancing |
|---|---|---|---|
| Baseline | Old total | Old total | Known-good rollback artifact and tested migration |
| Expand | Old or fallback | Old, mirrored to new | Old binaries still operate and new rows populate both |
| Backfill | Fallback | Same as expand | No missing or mismatched values after reconciling in-flight changes |
| Cutover | New total | Coordinated new authority | All old writers fenced, new writers verified |
| Contract | New total only | New total only | No old readers, jobs, views, exports or rollback versions remain |

Keep new values inside the old range through any period when rollback to the old binary must work. A three-billion-unit value makes that rollback impossible without additional handling. A production rollout often keeps the obsolete column longer than the lab and switches the direction of compatibility writes under explicit coordination.

For PostgreSQL a CHECK added NOT VALID can avoid the initial historical scan while still checking subsequent changes. VALIDATE CONSTRAINT verifies existing data with a different lock profile. Setting NOT NULL and dropping columns still require planning for table locks. A valid compatible check can allow PostgreSQL to avoid a redundant scan. Keep DDL transactions short, bound lock waits and monitor blocked requests.

An empty SKIP LOCKED batch may mean remaining rows were locked. Perform an independent completeness check and repeat until converged. Monitor rows left, write amplification, WAL growth, replica lag, lock wait and error rate. Dynamically throttle the backfill or pause it while ordinary traffic remains correct.

## 8. Interview questions and answers

### 1. Is storing the price on an order line denormalization?

The price agreed at purchase and today's catalog price are separate business facts. Replacing the agreed price with a current product lookup can change an old invoice. A stored order total computed from those lines is a derived value and requires an explicit maintenance strategy.

### 2. Why use a composite foreign key when a sale already has an ID?

In this model the same ID can occur in two tenants. Including tenant identity in the reference prevents a child in one tenant from attaching to a parent in another. This enforces relationship integrity. Caller authorization is still required.

### 3. Does partitioning distribute writes across database servers?

Native range partitioning here divides one logical table into local relations. It can help lifecycle management and pruning. Independent routing across write owners introduces sharding concerns such as placement, cross-shard atomicity and failover.

### 4. Why might a partitioned query still be slow?

The predicate may omit the partition key or wrap it in an expression that prevents pruning. The remaining partition can also lack a suitable index. I inspect which partitions participated, actual row counts and the plan inside each child.

### 5. How would you prevent a user from seeing an old order after creating it?

Return the committed representation or route the immediate confirmation through the primary. For replica reads requiring freshness, use a suitable replay position with a deadline and fallback. A fixed delay cannot guarantee read-your-writes during lag spikes.

### 6. Why might synchronous replication still return a stale read?

The commit setting can wait for WAL receipt or flush without waiting for query-visible replay. The read router may also select another replica. I verify both the acknowledgement level and the exact replica serving the read.

### 7. How would you choose a shard key?

Start from the operations that must remain atomic and the largest expected keys. Tenant routing keeps tenant-local operations simple until a single tenant outgrows a shard. I compare locality, skew, growth, stable mapping and resharding before choosing hash or directory placement.

### 8. How do you change a column used by running old versions?

Add a compatible representation, ensure every new write populates it, backfill bounded batches and compare old and new data. Switch readers and writers in a controlled sequence. Remove the old representation only after its last reader and rollback dependency disappear.

### 9. Why prefer a migration history over automatic schema mutation?

A reviewed history makes ordering, applied versions and checksums visible. It can express data transitions, preconditions and operational phases that automatic type inference cannot determine. I test fresh creation and upgrade from actual prior state.

### 10. Why does a larger application fleet overload an otherwise healthy database?

Each new instance can create more connections, transaction concurrency and background jobs. I calculate the maximum across replicas and surge deployments, then compare connection occupancy and useful database throughput. An admission limit can protect the database better than unbounded pools.

## 9. Production scenarios

### A. A historical invoice changes when a catalog price changes

Locate reports joining the current catalog for historical arithmetic. Reconstruct original prices from trustworthy historical records where available. Store immutable charged amounts with explicit adjustments for later corrections. For history that cannot be reconstructed, flag uncertainty instead of fabricating prices. Verify the next catalog update leaves existing invoices unchanged.

### B. A new month starts and inserts fail

Check the exact partition bounds and time zone. Create the missing partition through the reviewed migration path and replay rejected work by stable event ID. If using a default partition, verify whether rows already there must be moved before attaching a new range. Schedule future partition creation with alerts for remaining coverage.

### C. A single tenant dominates one shard

Determine whether the bottleneck is volume, lock contention or an expensive query. A dedicated shard can remove noisy-neighbor effects. If the tenant itself exceeds one shard, choose a finer ownership key and redesign the few transactions that cross it. Rehearse movement with writes in flight and verify stale clients cannot keep writing to the old owner.

### D. A backfill saturates replication

Pause or reduce the worker rate while keeping compatibility writes in place. Observe WAL retention, replay delay and storage headroom. Resume with smaller transactions and measured pauses. Do not declare the new column authoritative simply because one worker returned zero. Reconcile independently and validate that old and new paths still produce the same result.

## 10. Solved problems

### Problem 1 — Preserve history and isolate tenants

**Input.** SKU A costs 120 for tenant 1 and 80 for tenant 2. Only tenant 1 owns B. Both tenants have sale ID 7. Tenant 1 changes its current price for A to 170.

**Solution.** The item key is tenant, sale ID and line number. Each item carries its historical unit price. The reconciliation view joins sale and item on both tenant and ID, then sums quantity times that price. Tenant 1 remains at 280. Using the new catalog price would yield 380. Tenant 2 remains at 80. An attempt to attach B to tenant 2 fails the composite product foreign key.

The fixture checks mismatch absence, the known total and a failing cross-tenant insert. A production service still needs to validate which prices the caller may apply and who is authorized to amend a sale.

### Problem 2 — Route the exact partition boundary

**Input.** One event at January 31 23:59:59 UTC and two February events including exactly midnight on February 1.

**Solution.** January contains one row. February contains two. EXPLAIN for the tenant 1 February range selected an index scan on event_feb only. March 1 at 00:00 UTC is outside both ranges and the insert raises check_violation. This expected failure is caught inside the test fixture. Without a matching partition or deliberately designed default, the live application must handle the rejection.

### Problem 3 — Make a resumable backfill

**Input.** Two old rows have no new value. An old-style writer inserts a third row after expansion.

**Solution.** The trigger mirrors the new write immediately. The first fill_batch call claims one old row and updates it. The next updates the other. A third changes zero. The fixture checks for null-safe equality across both representations and invokes another batch to confirm replay causes no changes.

The fixture's one-row batches make the transition visible. For a large table use measured batch sizes, a suitable access path for remaining work and a key-range strategy to avoid scanning completed rows repeatedly. A worker must preserve commits at meaningful boundaries for restartability.

### Problem 4 — Demonstrate the compatibility cliff

**Input.** After cutover, insert an order of 20,000,000 units at 150 minor units each. Expected total is 3,000,000,000.

**Solution.** The old signed integer cannot represent this result. Change the target type and cast one multiplication operand to bigint before the arithmetic. Casting the result after multiplying two integers can be too late. The final view returns these values.

| Tenant | Sale | Stored total | Recomputed |
|---:|---:|---:|---:|
| 1 | 7 | 280 | 280 |
| 1 | 8 | 0 | 0 |
| 1 | 9 | 3,000,000,000 | 3,000,000,000 |
| 2 | 7 | 80 | 80 |

A zero-line sale is retained through a left join and a zero fallback. For a real ledger, decide whether an empty sale can be finalized. Check downstream Java field types, JSON number precision and report schemas as well as the database type.

## 11. Quick revision

| Decision | Critical question |
|---|---|
| Normalize | What key determines this fact? |
| Denormalize | Who updates it and repairs drift? |
| Replicate | What staleness and failover loss are acceptable? |
| Partition | Which predicate prunes and what happens at the next boundary? |
| Shard | Where does the transaction stop being local? |
| Pool | How many sessions can every live replica open at peak? |
| Migrate | Which old reader or writer still depends on this column? |

**Interview takeaway.** “I model the authoritative fact first. Any copy needs a freshness and repair policy. During migration I keep one owner for each value and define when rollback stops being safe.”

## 12. References

- PostgreSQL 17 [partitioning](https://www.postgresql.org/docs/17/ddl-partitioning.html), [ALTER TABLE](https://www.postgresql.org/docs/17/sql-altertable.html), [constraints](https://www.postgresql.org/docs/17/ddl-constraints.html), [locking](https://www.postgresql.org/docs/17/explicit-locking.html) and [index creation](https://www.postgresql.org/docs/17/sql-createindex.html) document the schema choices.
- [Standby replication](https://www.postgresql.org/docs/17/warm-standby.html), [logical replication](https://www.postgresql.org/docs/17/logical-replication.html) and [connection settings](https://www.postgresql.org/docs/17/runtime-config-connection.html) cover operational limits.
- [Flyway versioned migrations](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/versioned-migrations), [Liquibase changesets](https://docs.liquibase.com/concepts/changelogs/changeset.html) and [Spring Boot database initialization](https://docs.spring.io/spring-boot/3.5/how-to/data-initialization.html) describe migration ownership and history.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · F03 — Transactions and database concurrency](F03-transactions-and-database-concurrency.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**F04 generated.** Next is **F05 — Caching and NoSQL choices** (P1). Manual continuation uses `NEXT`.

**Verification.** PostgreSQL 17.10 ran the isolated schema, failure checks, partition plan, backfill, contract step and final reconciliation. The SQL executed sequentially. No concurrent rollout, replica cluster, sharded service, Flyway or Liquibase execution was performed.
