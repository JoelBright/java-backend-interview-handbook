# F02 — Indexing and query optimization

## 1. Metadata and learning objectives

**Volume F · Databases and persistence · P0 · PostgreSQL 17 · Java 25 LTS handbook**

- **Background** · F01 on joins, query shape, ordering and time intervals. E04 on HTTP pagination and E05 on generated SQL.
- **Goals** · Design a B-tree from a workload, distinguish key and included columns, read an execution plan, rewrite a non-sargable predicate and compare offset with keyset pagination.
- **Lab** · [100,000-row order feed](../../examples/F02-indexing-and-query-optimization/lab.sql) with six measured plans and eight assertions.

[Plan reading](#4-internal-mechanics) · [Run the lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked comparisons](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A tenant requests its 20 most recent paid orders. After an index change, the first page is cheap. Page 301 still takes more work. Both requests return 20 rows and both use the same index. What changed?

In this lab the scan below the LIMIT node produces 20 rows for the first page and 6,020 for a deep offset. Supplying the last seen timestamp and ID lets the next query start at the boundary. Its scan produces 20 rows again. A useful plan review compares work at each node, not merely the number of results at the API.

An index is an additional data structure that trades storage and write work for access paths. It can support search, ordering, uniqueness or a narrower source of projected values. Whether the planner chooses it depends on expected cost and available alternatives.

## 3. Fundamentals

### B-tree mental model

```text
root                    key ranges and child pointers
  internal pages        narrower boundaries
    leaf entries        ordered keys and table tuple references
      heap pages        row versions and visibility information
```

PostgreSQL B-tree indexes are balanced and maintain ordered keys. High fan-out keeps the number of navigation levels relatively small. After seeking a lower or upper boundary, a range scan can walk adjacent entries. A rough comparison model for finding k nearby entries among n is O(log n + k). This excludes heap fetches, dead versions, cache behavior, predicate evaluation and output transmission.

Each extra index consumes space and increases maintenance during writes. Wide keys can reduce entries per page. Updating an indexed column can add write amplification and prevent an otherwise possible heap-only tuple update. A rarely used index may still enforce a unique business constraint. Check its purpose before considering removal.

### Selectivity, cardinality and skew

For this discussion, selectivity is the fraction of rows satisfying a predicate. A small fraction often favors selective access. Cardinality refers to row counts or, when explicitly stated, the number of distinct values.

The fixture has ten tenants and two states. Tenant 7 owns 10,000 of 100,000 rows. Of those, 8,000 are paid. A state-only filter for PAID matches 80% of the table. A selective tenant predicate plus a useful order and LIMIT can still make a composite index attractive. A blanket rule that low-cardinality keys are useless misses the surrounding query.

Skew matters. One enterprise tenant could own most of the table. A histogram or most-common-value list may help distinguish frequent values. Correlated columns can defeat estimates based on independence. PostgreSQL extended statistics on appropriate column groups can improve selected estimate types after ANALYZE. Compare estimates to actual rows before deciding that statistics are the cause.

### Design a composite index by walking the requested order

```sql
create index orders_feed on orders
    (tenant, state, created_at desc, id desc) include (amount);
```

1. Equality on tenant identifies the tenant's key range.
2. Equality on state narrows that to its paid orders.
3. created_at descending supplies newest-first ordering.
4. id descending resolves timestamp ties and permits a strict continuation boundary.
5. amount is payload. It can be returned without being a search or ordering key.

For PostgreSQL 17 B-trees, leading equality constraints followed by a range on the first non-equality column typically bound the scanned segment. Predicates on later keys can still help check entries without equally narrowing navigation. An index beginning with tenant and state groups different states separately. With no state predicate, it does not directly provide one globally time-ordered stream for that tenant.

A backward scan can reverse all ordering directions together. An all-ascending two-key index can supply all-descending order by scanning backwards. Mixed order requirements and null placement need a closer match. A query requiring amount as a range boundary cannot use an INCLUDE column as a normal navigation key.

### Index-only scans

An index must support returning the required values and cover everything the query needs from that relation. Even then PostgreSQL may need heap visits to check tuple visibility. The visibility map can show that all tuples on a heap page are visible to all relevant transactions. If the bit is clear, a plan labelled Index Only Scan can still report heap fetches.

The lab performs VACUUM ANALYZE after loading the temporary table. Its measured index-only plans showed zero heap fetches. A write-heavy production table can behave differently. Wide payload columns make the index larger and can impose tuple-size limits. Include a field only after verifying its benefit.

## 4. Internal mechanics

### Read EXPLAIN by asking what each node contributes

`EXPLAIN` provides a planned strategy. `EXPLAIN ANALYZE` executes the statement and records actual work. Use the latter only when execution is safe. Even an enclosing rollback may leave sequence changes or external effects. Prefer a disposable fixture for modifying queries and expensive experiments.

| Plan field | Interpretation |
|---|---|
| Startup and total cost | Planner estimates in relative cost units, not elapsed milliseconds |
| Estimated rows | Rows expected from the node for one invocation |
| Actual rows and loops | Reported rows are per-loop averages. Multiply by loops to approximate total emitted work. |
| Index Cond | Conditions handled by the index access method |
| Filter | Residual condition applied to candidate rows |
| Rows Removed by Filter | Candidates discarded at that node, reported per loop |
| Heap Fetches | Heap checks made by an index-only scan |
| Buffers | Page activity. Parent counts can include children. Avoid summing the entire tree. |
| Sort Method | Sort algorithm and whether memory or temporary disk was used |

Start at the result contract and work down to the source. Then follow rows back up. A parent LIMIT can stop a child early, so a small actual row count under LIMIT does not by itself prove a planner estimate was wrong. Compare nodes that ran to completion when diagnosing estimates.

The lab suppresses estimated costs and per-node timing to emphasize row counts. Remove COSTS OFF for estimated rows and widths. TIMING OFF avoids repeated node timing calls while retaining actual counts. Total wall-clock times depend on instrumentation, cache state, contention and storage.

### Common plan shapes

- **Sequential scan.** Read table pages and apply predicates. Often appropriate for broad reads or small tables.
- **Index scan.** Navigate index entries and fetch matching heap tuples. Good for selective retrieval and useful ordering.
- **Bitmap index and heap scan.** Collect candidate locations, then visit heap pages in a more locality-friendly order. This generally loses index ordering and may need a separate sort.
- **Nested loop.** Run an inner lookup for each outer row. Cheap with few outer rows and efficient lookups. An underestimated outer input can multiply work dramatically.
- **Hash join.** Build a hash structure for one side and probe it with the other. Check batches and temporary activity if it exceeds memory.
- **Merge join.** Consume suitably ordered inputs. Include the cost of obtaining that order when comparing alternatives.

### Sargability

A predicate is often called sargable when it can be used to search the chosen index directly. Applying date_trunc to a timestamp can force evaluation after locating the tenant and state. A half-open range exposes the timestamp bounds directly. Preserve the same business time zone and precision when rewriting.

Expression indexes can help when the application genuinely needs the same expression repeatedly. PostgreSQL requires immutable functions in index expressions. A time-zone-sensitive expression needs special care. A partial index contains rows satisfying a predicate. The planner must be able to prove the query implies that predicate. A generic parameterized plan may be unable to make the proof.

## 5. Implementation

### Minimal query

```sql
select created_at, id, amount
from orders
where tenant = 7 and state = 'PAID'
order by created_at desc, id desc
limit 20;
```

The fixture uses one minute for many order IDs, forcing real ties. Integer division in PostgreSQL groups successive generated IDs. Each full block of 100 contributes ten orders per tenant, including eight paid. For tenant 7 that gives 8,000 paid orders. Neither ordering key accepts null. This simplifies tuple comparison and avoids silent exclusion through UNKNOWN.

The script uses psql variables to capture a page boundary. In an application take that boundary from the previous page, validate the cursor and bind the tuple values as typed parameters. An offset lookup to recover the cursor on every page would throw away the benefit. The plan for that fixture setup step is excluded from the keyset query comparison.

### Run the isolated PostgreSQL lab

From the repository root use Python 3.10 or later and a local Docker engine with the postgres:17-bookworm image already available.

```shell
python tools/run_postgres.py examples/F02-indexing-and-query-optimization/lab.sql
```

The [local runner](../../tools/run_postgres.py) starts a disposable PostgreSQL process without a network or published ports. It uses a private Unix socket inside the container, passes the script to psql and stops on SQL errors. Its temporary trust configuration belongs only to this isolated container. It accepts trusted handbook scripts. No existing database URL, host data directory or application credentials are used. The image tag tracks the PostgreSQL 17 patch family. Record the printed version when comparing runs.

### Complete lab and checks

```sql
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
```

## 6. Alternatives and trade-offs

| Choice | Appropriate workload | Main cost |
|---|---|---|
| Full composite B-tree | Several states queried by tenant and time | Every matching table write can maintain the index |
| Partial B-tree for a rare active state | Small, stable hot subset with a provable predicate | Other states need another access path |
| Covering index | Frequently read narrow projection on relatively stable pages | Extra payload, maintenance and possible heap checks |
| Expression index | Frequent filtering on an immutable normalized expression | Query must match the indexed expression |
| Bitmap combination | Several useful independent filters | Sorting may still be needed |
| BRIN | Large physically correlated ranges, such as append-ordered history | Lossy summaries and rechecks |
| GIN | Supported multivalued, document or text search operators | Additional write cost and operator-class choices |
| Keyset pagination | Sequential traversal of a stable sort | No cheap arbitrary jump to page 301 |
| Offset pagination | Small result sets or direct page selection | Discarded rows and moving page boundaries |

For this fixture a partial index covering PAID would still include 80% of rows. It might remove a redundant state key for a fixed query, but the space advantage requires measurement. If the operational queue targets a much rarer OPEN state, test a partial index against that separate workload.

## 7. Production considerations

### A disciplined tuning loop

1. Capture the slow operation, relevant parameter distributions, normalized query, row count and latency profile. Check wait events and lock contention before blaming the plan.
2. Establish correctness with a small fixture. Record the result shape, order, duplicate policy and boundary handling.
3. Examine a representative plan. Compare estimates, loops, residual filtering, sorting and buffers. A single fast run on cached data is weak evidence.
4. Change one variable. Test representative large and small tenants, recent and old ranges and common versus rare statuses. Check whether generic prepared plans differ from plans specialized for a value.
5. Measure the new read and write costs, index size, maintenance and rollout impact. Preserve before and after plans with the tested version and data distribution.
6. Deploy under a reviewed change plan. PostgreSQL CREATE INDEX CONCURRENTLY can reduce write blocking but has restrictions, additional work and failure cleanup requirements. Inspect validity if interrupted. The temporary lab uses a normal index build only.

### Cursor contract

Return the exact last delivered sort tuple, query version and relevant filter identity. Bind the cursor to the authenticated tenant and requested sort. If clients must not alter cursor contents, protect integrity with a trusted server-side representation or authenticated token. Encoding alone does not protect integrity. Never treat a cursor as authorization.

For descending non-null keys use a strict less-than tuple comparison. A mixed-direction ordering requires the matching lexicographic predicate. Preserve timestamp precision during serialization. With ties present, truncating microseconds or losing the secondary ID can cause omissions. Use one extra result to decide continuation, as in E04.

Keyset pagination resists inserts ahead of the cursor when keys stay immutable. Updates that move a row across the boundary can still create omissions or repeats. For a reproducible audit export, use a suitable snapshot or materialized result. A long-lived transaction can delay cleanup of old tuple versions, so consider the operational cost.

### Distinguish page activity from hardware I/O

Temporary tables in this lab report local buffer counters. Shared tables generally report shared buffers. A PostgreSQL buffer read can be served by the operating-system cache. A hit is still work. Parent buffer totals include child activity. Production interpretation requires the actual storage environment, concurrency and cache state. The measurements below deliberately report rows and access paths without claiming a universal speedup.

## 8. Interview questions and answers

### 1. How would you choose index column order?

Start with the actual equality predicates, range boundary, requested ordering and projection. Then check other important queries that can reuse a leading prefix. For a tenant and state feed, those equalities precede time and ID. I do not mechanically put the most selective column first when the workload needs a different order.

### 2. Why does the planner choose a sequential scan despite an index?

A large fraction of the table may match. Heap fetches and random access can cost more than a scan. Other explanations include stale statistics, a mismatched expression, an incompatible ordering or a type conversion. I compare estimates and actual data before proposing another index.

### 3. Can a low-cardinality column be useful?

Yes. A rare state can identify a small subset even with only two possible values. State can also narrow a tenant range or serve a partial index predicate. The number of possible values alone is insufficient without frequency and query context.

### 4. Does an index-only scan guarantee zero table reads?

No. PostgreSQL can consult the heap to establish visibility. The plan includes a heap-fetch count. On frequently updated pages, a covering index can still require many visits. Check the visibility and maintenance pattern as well as selected columns.

### 5. Why is OFFSET expensive on an ordered index?

The database still has to identify and discard the preceding qualifying rows. In our plan the index supplied 6,020 rows to return 20. A known key boundary lets the index seek closer to the desired page.

### 6. What does a large loops value mean?

The plan node was invoked repeatedly. For a nested loop, a one-row inner lookup may run once per outer row. Multiply average rows by loops and examine per-probe buffer cost. A cheap inner node can dominate a plan through repetition.

### 7. How would you make a date predicate sargable?

Define the intended calendar interval and bind its start and exclusive end as timestamps. Compare the stored column directly. If the application genuinely filters on a normalized expression, inspect the possibility and maintenance cost of a matching expression index.

### 8. How does a covering index differ from a composite index?

Composite describes multiple navigation keys. Covering describes the relationship between an index and a particular query. A multi-key index may still lack a selected payload column. PostgreSQL INCLUDE can provide payload without adding a search key.

### 9. When is an apparent row estimate error harmless?

A parent LIMIT or semi-join can stop a child before it runs to completion. Actual emitted rows can be far below the estimate for the whole input. I inspect whether the node exhausted its source before treating the gap as evidence of stale statistics.

### 10. How do you prove that a faster query is correct?

Compare outputs including duplicates, ordered keys, ties and boundary rows on a stable snapshot. Then exercise concurrent changes against the documented pagination guarantee. Only after equivalence do I compare resource use and representative latency.

## 9. Production scenarios

### A. One large tenant times out while others are fast

Compare actual row counts with estimates for both tenant sizes. Check skew, correlation between tenant and state and whether the application reuses a generic plan. Refresh statistics when appropriate and investigate extended statistics. Test a query or index change against both groups. Optimizing only the largest tenant can regress common small lookups.

### B. A new summary field makes an endpoint slower

Inspect the projection before and after. A wide column can remove an index-only opportunity or increase serialization cost. If the field is rarely needed, split detail retrieval from the list. For a small stable field, evaluate INCLUDE with write overhead and heap fetches measured. Avoid copying a large payload into every index entry.

### C. The second page repeats an order after a new purchase arrives

Reproduce with stable IDs and a known first page. Offset positions shift when a newer order is inserted. Use the previous page's exact last timestamp and ID as an exclusive boundary. Verify ordering keys are immutable and the client cannot reuse another tenant's filter context. If users demand an unchanged export, choose a snapshot.

### D. A report spills sorts after a schema release

Compare row width, join multiplicity, estimated rows, sort method and temporary activity. Reduce unnecessary columns and avoid fan-out before sorting. Evaluate an ordered access path or early aggregation. Increasing memory globally can multiply consumption across plan nodes, parallel workers and simultaneous requests. Test a scoped change under load before accepting it.

## 10. Solved problems

All six plans below were executed on the same temporary PostgreSQL table. SQL and data generation are in section 5. The assertions focus on results because a valid optimizer can choose another plan.

### Problem 1 — Remove the top-N sort

**Input.** Latest 20 paid orders for tenant 7 among 100,000 orders.

**Solution.** The baseline primary key cannot provide the required time order. The observed sequential scan emitted 8,000 candidates and discarded 92,000 rows by filter. A top-N heapsort selected 20. After the composite covering index, the plan used an index-only scan that emitted 20 rows with zero heap fetches. The separate sort disappeared.

The baseline sort node also emitted only 20 rows. Reading its child reveals how many candidates were examined. A top-N heap may retain relatively few values while still consuming the whole input.

### Problem 2 — Retrieve the same deep page with a seek

**Input.** With page size 20 and one-based page 301, skip 6,000 qualifying rows. The fixture retrieves the 6,000th key once using zero-based offset 5,999.

**Solution.** The captured tuple was 2025-01-01 04:10:00+00 and ID 25017. Apply a strict tuple comparison using this key and the identical descending order. Both pages contain the same ordered array of 20 IDs on the stable fixture.

| Plan | Child rows emitted | Limit output |
|---|---:|---:|
| OFFSET 6000 | 6,020 | 20 |
| Seek from captured key | 20 | 20 |

With an appropriate index, a simple model is O(offset + page size) qualifying entries after navigation versus a new seek plus O(page size). Obtaining an arbitrary prior cursor may itself be expensive. The comparison assumes it came from the preceding page.

### Problem 3 — Diagnose two plans both labelled Index Only Scan

**Input.** Count tenant 7's paid rows in the UTC hour beginning at 04:00.

**Solution.** The date_trunc form used tenant and state as index conditions. It emitted 480 matches and filtered out another 7,520 rows. The half-open range placed both time bounds in the index condition and emitted 480 matches. The fixture asserts both counts. The difference is visible in the conditions and discarded rows even though the access-node labels match.

At a different time zone, truncating a timestamptz can use a different local hour. Define the semantics before rewriting. The lab sets UTC at the session level.

### Problem 4 — Show how a page moves under insertion

**Input.** Save the cursor result in a temporary table. Insert a paid order newer than all existing ones and rerun both page queries.

**Solution.** Two EXCEPT ALL checks verify multiset equality between the original page and the new keyset result. A third assertion confirms the new offset page contains a row absent from the original. The inserted order shifts positions even though no earlier order changed. The previous stable-snapshot array assertion checks order independently.

The experiment models two sequential observations with an intervening commit. It does not guarantee stability across deletes or changes to sort keys. A test for mutable ordering must include a row crossing the boundary.

## 11. Quick revision

| Observation | Follow-up |
|---|---|
| Index present but unused | Selectivity, order, expressions and estimated cost |
| Large residual filter | Can the predicate become an index condition? |
| Index-only plan with heap fetches | Visibility map and write churn |
| Deep offset | Compare child rows under LIMIT with an exclusive tuple seek |
| Wrong estimates | Skew, correlation, statistics and early termination |
| Rapid index growth | Width, payload duplication and update frequency |

**Interview takeaway.** “I compare actual work beneath the result node. An index can provide the correct order yet read thousands of discarded entries. I validate the rewritten result and the new write cost before recommending it.”

## 12. References

- PostgreSQL 17 [index types](https://www.postgresql.org/docs/17/indexes-types.html), [multicolumn indexes](https://www.postgresql.org/docs/17/indexes-multicolumn.html), [covering indexes](https://www.postgresql.org/docs/17/indexes-index-only-scans.html) and [index ordering](https://www.postgresql.org/docs/17/indexes-ordering.html) describe access paths.
- [Expression indexes](https://www.postgresql.org/docs/17/indexes-expressional.html) and [partial indexes](https://www.postgresql.org/docs/17/indexes-partial.html) describe specialized predicates.
- [Using EXPLAIN](https://www.postgresql.org/docs/17/using-explain.html), [LIMIT and OFFSET](https://www.postgresql.org/docs/17/queries-limit.html) and [planner statistics](https://www.postgresql.org/docs/17/planner-stats.html) cover diagnosis and pagination.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · F01 — SQL interview problems](F01-sql-interview-problems.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**F02 generated.** Next is [F03 — Transactions and database concurrency](F03-transactions-and-database-concurrency.md) (P0).

**Verification.** PostgreSQL 17.10 executed six EXPLAIN ANALYZE statements and eight assertions on an isolated temporary table. The fixture validated page equivalence, the hourly counts and behavior after an insert. No production workload, plan stability across versions or universal timing improvement is claimed.
