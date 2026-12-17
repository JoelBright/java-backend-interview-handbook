# F03 — Transactions and database concurrency

## 1. Metadata and learning objectives

**Volume F · Databases and persistence · P0 · PostgreSQL 17 with MySQL 8.4 comparisons · Java 25 LTS handbook**

- **Background** · E05 on versioned entities, E06 on Spring transaction boundaries and F02 on indexes.
- **Goals** · Draw an interleaving, locate the protected invariant, separate snapshot visibility from locking, reproduce a deadlock and decide which failures permit a complete retry.
- **Lab** · [Two PostgreSQL sessions](../../examples/F03-transactions-and-database-concurrency/lab.sql) under controlled schedules. No Java framework participates, so application caches and transaction proxies cannot conceal database behavior.

[MVCC and locks](#4-internal-mechanics) · [Run the interleavings](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

Two doctors are on duty. Each transaction verifies that two doctors are present before allowing its own doctor to leave. The transactions read the same snapshot and change different rows. Both commit. The roster is empty.

Each operation was atomic. Each saw stable data. Each changed the row it intended to change. The failure lies in the **relationship between the decisions**. No serial ordering of the two guarded operations permits both to succeed. This is write skew.

The lab first reproduces the failure under PostgreSQL REPEATABLE READ. It then repeats the decision under SERIALIZABLE and observes SQLSTATE 40001. One doctor remains. The business rule still requires the application to re-evaluate the request when it retries.

## 3. Fundamentals

### State the invariant before choosing isolation

| Rule | Candidate mechanism | Where it can fail |
|---|---|---|
| Stock never becomes negative | Atomic conditional update plus CHECK and NOT NULL | An unconditional client overwrite can still lose a legitimate reservation |
| A request ID creates at most one receipt | Unique or primary key | Reusing the key with a different payload requires a separate policy |
| One editor cannot silently overwrite another | Version comparison and increment in the same UPDATE | A writer bypasses the version protocol |
| At least one doctor remains | Shared coordination row or serializable read-check-write transactions | Per-doctor versions cannot coordinate different rows |
| A transfer either completes both legs or neither | One local transaction with verified row counts | External side effects require their own recovery protocol |

**Atomicity** groups database changes into one outcome. **Consistency** requires valid transitions, constraints and application rules. **Isolation** restricts the interactions allowed between concurrent transactions. **Durability** describes survival of an acknowledged commit under the configured recovery guarantees. Atomicity neither chooses the correct predicate nor makes a series of decisions serializable by itself.

### Common anomalies

| Anomaly | Minimal schedule |
|---|---|
| Dirty read | A writes an uncommitted value, B reads it, A rolls back |
| Nonrepeatable read | A reads a row, B commits a change, A reads a different value |
| Phantom | A repeats a predicate and sees a changed matching row set after B commits |
| Lost update | Both read ten, one writes seven and the other writes six using an old calculation |
| Write skew | Both read the same invariant and update distinct rows, jointly violating it |
| Serialization anomaly | Committed results cannot be explained by any serial order of the participating transactions |

A lock wait is different from a deadlock. If A waits for B and B can finish, progress remains possible. If A needs B's resource while B needs A's, a cycle exists. Deadlocks can involve several transactions and can arise from implicit work, such as foreign-key checks.

### Optimistic and pessimistic coordination

Optimistic concurrency carries evidence of the observed state into the write. A version predicate detects an intervening change and gives the caller a chance to reconsider. Pessimistic coordination acquires a lock before the protected decision and holds it until transaction completion. Both require a clear definition of the protected resource.

If the invariant concerns quantity alone, a conditional decrement can be simpler than reading a version first. If the caller must approve a change to exactly the version displayed, include both the expected version and the quantity guard. A zero-row result can mean an absent item, stale version or insufficient stock. Choose a disclosure policy and re-read for a fresh decision when needed.

## 4. Internal mechanics

### MVCC and snapshots

PostgreSQL uses multiversion concurrency control. An update normally creates another heap tuple version. Visibility depends on transaction information and the reader's snapshot. A snapshot describes which changes a reader can observe. It is not a private copy of every table.

```text
T1 reads stock 7    ----------- reads 7 again in the same repeatable snapshot
                   T2 changes stock 7 -> 5 and commits
T3 starts afterwards ---------- reads 5
```

A consistent reader can observe an older version while an ordinary writer proceeds. A writer may still have to wait on another writer. Old versions remain necessary while snapshots can see them. Vacuum can reclaim obsolete versions once safe. Long transactions can impede cleanup and contribute to bloat even when their application threads are idle.

PostgreSQL READ COMMITTED ordinarily takes a new snapshot for each statement. A conditional update encountering a row changed by another transaction can wait, then re-evaluate the condition against the newer version. A separate SELECT and an unconditional assignment calculated in Java lack that protection against stale arithmetic.

Under PostgreSQL REPEATABLE READ, a snapshot is normally established by the first non-transaction-control statement. Subsequent plain reads keep the view. An attempt to update a row modified by a concurrent transaction after that snapshot can fail with 40001. PostgreSQL prevents ordinary phantom reads here, but the duty example shows that snapshot consistency still permits write skew.

### Serializable snapshot isolation

PostgreSQL SERIALIZABLE detects dangerous dependencies among concurrent transactions. Predicate read tracking helps detect writes that would have changed a previous decision. These predicate locks serve conflict detection and do not behave like ordinary blocking row locks. The database can reject a transaction to ensure serializable committed results.

```text
T1 read that doctor 2 was active -> T2 turns doctor 2 off
T2 read that doctor 1 was active -> T1 attempts to turn doctor 1 off
```

Each reader relied on a fact invalidated by the other writer. Under the lab's ordering, T2 commits before T1 attempts its write. T1 gets a serialization failure. In general, the abort can occur at a statement or at commit. Applications must tolerate either and avoid exposing speculative results before commit.

All relevant writers must participate in the invariant's protocol. SERIALIZABLE cannot supply a business check that the transaction never performs. A blind unconditional update can still violate a rule in a perfectly serial execution.

### Row locks and deadlocks

PostgreSQL offers several row lock strengths. FOR UPDATE is a strong choice when subsequent work must prevent other writers from changing a row. FOR NO KEY UPDATE, FOR SHARE and FOR KEY SHARE provide narrower conflict sets. Select the weakest lock that protects the operation and verify interactions with foreign keys.

NOWAIT fails promptly when the row lock cannot be acquired. SKIP LOCKED skips unavailable rows. This can be appropriate for independent queue claims, where another worker owns the skipped item. It can yield an incomplete answer for a balance calculation. Locking a missing row cannot protect a future insert into that gap on PostgreSQL. Use a unique constraint or a suitable coordination protocol.

A wait-for graph has an edge from the waiting transaction to the blocker.

```text
A owns stock 1 and requests stock 2     A -> B
B owns stock 2 and requests stock 1     B -> A
```

Acquire multiple resources in a consistent order. Keep remote calls outside the locked interval. A query's physical access order, indexes, triggers and foreign-key checks can introduce additional waits even if application calls look consistent.

### PostgreSQL 17 and MySQL 8.4 InnoDB

| Topic | PostgreSQL | MySQL InnoDB |
|---|---|---|
| Usual default isolation | READ COMMITTED | REPEATABLE READ |
| READ UNCOMMITTED | Behaves as READ COMMITTED | Dirty reads are possible |
| Repeatable plain reads | Stable snapshot with own changes visible | Consistent nonlocking reads normally use the snapshot established by the first such read |
| Range protection | Row locks on found rows, plus serializable dependency tracking when selected | Under REPEATABLE READ, locking range scans can take gap or next-key locks |
| Unique equality search | No ordinary row lock on an absent row | A matching full unique-key lookup normally needs only the matching record lock. Missing keys require separate analysis. |
| Conflict handling | Check SQLSTATE such as 40001 and 40P01 | Inspect driver SQLSTATE and vendor error. Deadlock victim and lock wait timeout can have different rollback scopes. |

InnoDB locking reads and data-changing statements can use a current view different from earlier consistent reads. At READ COMMITTED, gap locking is generally reduced, with exceptions such as foreign-key and duplicate-key checks. The index chosen can change which ranges are locked. Reproduce on the target engine and configuration before translating a locking strategy. The runnable examples here are PostgreSQL-specific.

## 5. Implementation

### Minimal guarded write

Illustrative statement for a client that observed version 2, wants one unit and expects exactly one affected row.

```sql
update stock
set available = available - 1, version = version + 1
where id = 1 and version = 2 and available >= 1;
```

Bind the ID, version and quantity in application code. Validate that quantity is positive and representable. A negative decrement can otherwise increase stock. If a command affects several records, verify all row counts before committing.

### How the fixture controls concurrency

The SQL uses PostgreSQL's dblink extension to open a second session through the disposable container's internal socket. The peer can commit independently while the main session still has an open snapshot. The script is intentionally specific to this isolated instance. It creates ordinary tables shared between those two sessions, enables the extension and adjusts session settings. Do not point it at an existing database.

The deadlock case coordinates on observed blocking through pg_blocking_pids. A short polling interval yields between observations. A deadline bounds the wait. Different test-only detection intervals bias which backend detects the cycle. The exception block is a PostgreSQL subtransaction used to observe the error. A real application should roll back the failed business transaction and reconsider its complete operation.

The two stock sessions begin with 10 and version zero. The two roster entries begin active. One receipt key is submitted twice. Observe the final SELECT and the notices. If any expected conflict fails to appear, the script raises an error.

### Run the isolated PostgreSQL lab

From the repository root use Python 3.10 or later and a local Docker engine with the postgres:17-bookworm image already available.

```shell
python tools/run_postgres.py examples/F03-transactions-and-database-concurrency/lab.sql
```

The [local runner](../../tools/run_postgres.py) starts a disposable PostgreSQL process without a network or published ports. It uses a private Unix socket inside the container, passes the script to psql and stops on SQL errors. Its temporary trust configuration belongs only to this isolated container. It accepts trusted handbook scripts. No existing database URL, host data directory or application credentials are used. The image tag tracks the PostgreSQL 17 patch family. Record the printed version when comparing runs.

### Complete lab and checks

```sql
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
```

## 6. Alternatives and trade-offs

| Strategy | Suitable case | Cost or limit |
|---|---|---|
| Conditional UPDATE | Single-row stock or balance check | Cannot directly protect an invariant over unrelated rows |
| Version token | Human edit or snapshot-dependent command | Conflicts require re-evaluation and a clear user experience |
| Row lock | Short decision involving a known existing record | Blocking, lock order and throughput limits |
| Unique or exclusion constraint | A rule expressible over keys or disallowed overlaps | Requires a schema-level model of the invariant |
| Shared guard row | Multiple rows form one consistency unit | Hot guard row serializes work in that unit |
| Serializable transactions | Complex predicate dependencies | Transaction retries, tracking overhead and possible false-positive aborts |
| Queue by business key | Work can be serialized per key | Partition hotspots, duplicates and ownership recovery |

A guard-row solution for the roster could lock one row per team before reading the current duty rows. In PostgreSQL READ COMMITTED make the protected decision in a subsequent statement after obtaining the lock so it sees committed changes made by a previous owner. At stronger snapshot levels an already established snapshot can remain stale. Use a deliberate modification of the coordination row with conflict handling or a tested serializable protocol. Do not assume that waiting on an unrelated lock refreshes a prior snapshot.

## 7. Production considerations

### Retry a business operation, not a fragment

Illustrative control flow for the transaction owner. The command identity remains stable across attempts. The retry policy uses a bounded deadline and a separate transaction for each attempt.

```text
for each allowed attempt within deadline
    begin a fresh transaction
    read current state and any durable command result
    if a matching completed command exists, return its result after closing the transaction
    evaluate the business rule again
    apply the changes and store the result plus any outbox intent
    commit and return the result
on known serialization failure or deadlock victim
    rollback, release resources and wait with bounded jitter before another attempt
on uncertain commit
    reconcile using the command identity before deciding whether to retry
on any other failure
    close the failed transaction and propagate the classified outcome
```

In Spring put the retry outside the transaction-owning boundary. One option is an outer coordinator using TransactionTemplate for each attempt, ensuring that no surrounding transaction absorbs all retries. E06 explains why catching an error inside one REQUIRED transaction is insufficient. Ensure rollback also happens when the retry budget is exhausted.

A PostgreSQL unique violation, 23505, may represent a duplicate request, a business conflict or an application bug. A check violation, 23514, usually calls for correcting inputs or logic. A lock-unavailable error, 55P03, can be an intentional NOWAIT signal. Classify by operation and violated constraint. A stale version is often a zero-row update without an exception. Avoid treating every failure as transient.

### Diagnose a wait safely

Capture transaction age, wait event, application operation and blocker IDs. This PostgreSQL diagnostic is illustrative and requires appropriate monitoring access.

```sql
select pid, state, xact_start, wait_event_type, wait_event,
       pg_blocking_pids(pid) as blockers
from pg_stat_activity
where datname = current_database()
  and wait_event_type = 'Lock';
```

Inspect the blocker too. A session can be idle in transaction while it holds locks. A long-running report can retain a snapshot without blocking a row lock directly. Correlate database evidence with connection pool occupancy and application spans. Avoid copying sensitive SQL arguments into incident reports.

Set meaningful statement, lock and idle transaction budgets. Deadlock detection delay is a separate setting. The artificial intervals used in the lab are for a controlled demonstration only. Monitor retry amplification, aborted transactions, lock duration and starvation of frequently skipped queue items.

## 8. Interview questions and answers

### 1. Why can two individually atomic transactions violate a rule?

Atomicity protects each set of writes. It does not guarantee that both decisions were based on a serializable view. In the roster case each transaction observes two active doctors and updates a different row. The invariant spans both, so the coordination must cover both decisions.

### 2. How does MVCC help readers and writers?

It lets a reader use a visible row version while another transaction changes the current state. This reduces many read-write conflicts. Writers still coordinate conflicting changes, schema locks still matter and long-lived snapshots delay reclamation of obsolete versions.

### 3. What is the difference between lost update and write skew?

A lost update typically overwrites another change to the same logical value using stale input. Write skew can occur with disjoint writes that jointly violate a predicate both transactions read. A per-row version can solve the first case while missing the second.

### 4. Why can an UPDATE return zero rows instead of a concurrency exception?

The predicate includes the expected version or available quantity. If current state no longer matches, the database performs no write. The row count communicates a failed precondition. The application must check it before reporting success.

### 5. Does SELECT FOR UPDATE guarantee that nobody can read the row?

In PostgreSQL ordinary snapshot reads can still see a committed version. The lock blocks incompatible writers and locking readers. It does not automatically protect other rows or future inserts satisfying an arbitrary predicate.

### 6. Why can PostgreSQL REPEATABLE READ report 40001?

A transaction can hold a stable snapshot while another transaction updates the same row and commits. Updating the now-changed row under the old snapshot can fail. The isolation level is repeatable read even though the error class is serialization failure.

### 7. How do you prevent a transfer deadlock?

Identify all rows involved, acquire them in a stable global order and verify balances within the protected scope. Keep the scope short. Inspect additional locks from foreign keys and triggers. Still handle deadlock victims because the application may have other competing paths.

### 8. When is SKIP LOCKED useful?

When any available job is acceptable and a job owned by another worker can be left for it. Ensure claims, recovery and starvation monitoring exist. For a complete financial total, silently skipping locked rows would produce a misleading answer.

### 9. Can I retry just the failed SQL statement?

A failed statement may have invalidated the transaction or the earlier decision. For a serialization failure I start a fresh transaction and repeat the reads and business checks. I avoid replaying external side effects by using durable intent and stable identifiers.

### 10. What changes when moving from PostgreSQL to MySQL?

I check the configured isolation level, snapshot timing, locking reads, gap locks, plans, constraint semantics and error translation. I exercise the target version with concurrent connections. Identical Spring annotations can still produce different locking behavior.

## 9. Production scenarios

### A. A flash sale oversells one SKU

Assume two clients read the last unit before either writes. Replace a read followed by an unconditional assignment with a positive guarded decrement and inspect the affected row count. Enforce nonnegative stock in the schema. Store an idempotent reservation result in the same transaction so a lost acknowledgement cannot create a second reservation.

### B. A payment transfer deadlocks only under reverse traffic

Transfers A to B and B to A take locks in opposite orders. Sort the two account IDs before acquiring locks, preserve the original debit and credit roles, and verify both legs. Retry only the victim's complete transaction using the same operation ID. Inspect transaction logs to confirm the observed cycle and verify the total balance after replay.

### C. A reporting job slows updates over several hours

Check whether a long-running snapshot is retaining obsolete tuples and whether vacuum is making progress. Also check direct lock waits, I/O and CPU. If the report permits it, process bounded windows with a clear cutoff. If an exact snapshot is essential, materialize a dedicated export and account for the snapshot lifetime and resource impact.

### D. Deadlock alerts change after a database migration

Capture the exact predicate, chosen index, conflicting statements and isolation levels on both engines. Under InnoDB a range scan can lock records and gaps that differ from the PostgreSQL row set. Create a representative indexed fixture, verify the new schedule and reduce unnecessary range scanning. Lowering isolation globally without checking business assumptions can trade a visible lock problem for silent anomalies.

## 10. Solved problems

### Problem 1 — Distinguish a failed version predicate from a stale snapshot

**Input.** Stock 1 starts at 10, version 0. The peer removes three units and increments the version. The main session tries to remove four using its earlier version.

**Solution.** The predicate requires version 0 and sufficient stock. Seven units remain, so stock alone would permit the debit. The version is now 1, so zero rows change. The script asserts the affected count and balance. This tests the conflict branch without throwing a SQL exception.

Now start a repeatable-read transaction at seven. The peer removes two more. The original reader still sees seven but an attempted update gets 40001. Roll back and start a fresh transaction. It sees five, removes one and commits. Expected final state is four units and version 3. Replaying an absolute value computed from seven would produce a different result.

### Problem 2 — Demonstrate write skew and protect the invariant

**Input.** Both doctors are active. The guard permits a doctor to leave only when both are active.

| Step | Main session | Peer session |
|---|---|---|
| 1 | Read two active | Read two active |
| 2 | Keep original snapshot | Turn doctor 2 off and commit |
| 3 | Attempt to turn doctor 1 off | Already committed |
| 4 | Commit or abort based on isolation | No further changes |

**Solution.** At repeatable read both updates succeed and the active count becomes zero. Reset the fixture and repeat with both transactions serializable. PostgreSQL rejects the main update with 40001. After rollback the active count is one. A new request must read that count, reject the departure and preserve coverage. This experiment relies on the stated decision order and is not a guarantee of which client will be the victim in every deployment.

### Problem 3 — Construct a bounded wait cycle

**Input.** The peer acquires row 2. The main session locks row 1. Each now needs the other's row.

**Solution.** Issue the peer's second request asynchronously through dblink. Wait until PostgreSQL reports the main process as a blocker. Then attempt row 2 in the main session. This closes the cycle. The test expects deadlock_detected, SQLSTATE 40P01. When the outer DO completes, row 1 becomes available. Drain the asynchronous result and its terminal empty result before issuing another peer command.

The polling deadline distinguishes a missing setup state from a deadlock. A statement timeout is a separate failure and must not satisfy this test. The real application should avoid the cycle by coordinating acquisition order. The fixture deliberately creates it to make the evidence visible.

### Problem 4 — Enforce hard limits and recognize repeated commands

**Input.** Attempt a stock value of −1. Submit two receipts with the same request key r1 and amount four.

**Solution.** PostgreSQL rejects the invalid update with check_violation, 23514. The exception block undoes that attempted write. The first receipt inserts one row. The second uses ON CONFLICT DO NOTHING and PL/pgSQL FOUND is false. The final assertions verify a single receipt and unchanged valid stock.

A unique key alone cannot decide whether repeated payloads mean the same request. If r1 arrives with a different amount, compare the stored fingerprint and reject inconsistent reuse. The lab verifies key uniqueness only. Receipt creation and stock changes would belong to one atomic business operation in a production reservation service.

## 11. Quick revision

| Observation | Interpretation |
|---|---|
| Stale version predicate | Zero rows can represent a normal concurrency conflict |
| SQLSTATE 40001 | Retry the complete decision in a fresh transaction if safe |
| SQLSTATE 40P01 | Deadlock victim. Inspect acquisition order and bounded replay. |
| SQLSTATE 55P03 | Lock unavailable, including NOWAIT cases |
| SQLSTATE 23514 | Check constraint violation |
| Stable reads but invalid aggregate state | Investigate write skew and the scope of the invariant |
| More locks after migration | Compare isolation, indexes and engine-specific range behavior |

**Interview takeaway.** “I draw the two transactions, mark which facts each one read and identify the database operation that protects the invariant. Then I explain how the caller recognizes and recovers from a conflict.”

## 12. References

- PostgreSQL 17 [MVCC introduction](https://www.postgresql.org/docs/17/mvcc-intro.html), [transaction isolation](https://www.postgresql.org/docs/17/transaction-iso.html) and [explicit locking](https://www.postgresql.org/docs/17/explicit-locking.html) describe the concurrency model.
- [Serialization failure handling](https://www.postgresql.org/docs/17/mvcc-serialization-failure-handling.html), [constraints](https://www.postgresql.org/docs/17/ddl-constraints.html), [dblink](https://www.postgresql.org/docs/17/contrib-dblink-function.html) and [monitoring](https://www.postgresql.org/docs/17/monitoring-stats.html) support the experiments and diagnostics.
- MySQL 8.4 [InnoDB isolation levels](https://dev.mysql.com/doc/refman/8.4/en/innodb-transaction-isolation-levels.html), [deadlock handling](https://dev.mysql.com/doc/refman/8.4/en/innodb-deadlocks-handling.html) and [InnoDB configuration](https://dev.mysql.com/doc/refman/8.4/en/innodb-parameters.html) cover engine-specific behavior.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · F02 — Indexing and query optimization](F02-indexing-and-query-optimization.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**F03 generated.** Next is **F04 — Data modeling and scaling** (P0). Manual continuation uses `NEXT`.

**Verification.** PostgreSQL 17.10 ran the two-session script in a disposable local container. The final run observed stale-version rejection, stale-snapshot failure, write skew at repeatable read, its prevention at serializable, a detected deadlock and a check violation. Stock 1 ended at four with version three. MySQL behavior is documentation-based and was not executed.
