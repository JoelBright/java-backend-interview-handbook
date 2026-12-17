# E05 — Spring Data JPA and Hibernate

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Background** · E03 on proxies, E04 on DTOs and pagination, basic SQL joins, keys and transactions.
- **Verified stack** · Boot 3.5.16, Spring Data JPA 3.5.13, Hibernate ORM 6.6.53.Final, PostgreSQL 17.10, pgJDBC 42.7.11 and Testcontainers 1.21.4.
- **Goals** · Predict when SQL runs, keep relationships consistent, choose a fetch plan from a response contract, measure batched writes and reproduce two different concurrent-write failures.
- **Lab** · [Runnable Maven project](../../examples/E05-spring-data-jpa-and-hibernate/) with nine PostgreSQL integration tests. Requires JDK 25, Maven and a running Docker-compatible engine accessible to Testcontainers.

[Lifecycle](#3-fundamentals) · [SQL and locking](#4-internal-mechanics) · [Run the lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A dashboard lists three sales with two, one and zero lines. It needs the destination and line count for each sale. The team loads entities and calls `lineCount()` on each. The JSON looks correct. Why does the database see four statements?

| Read path measured in this lab | Prepared statements | What the application receives |
|---|---:|---|
| Load roots, then traverse lazy collections | 4 | Three sales and their lines, initialized in separate steps |
| Left join fetch | 1 | The same graph hydrated from joined rows |
| Aggregate DTO projection | 1 | Three summaries, zero managed entities loaded by the query |

The last two approaches tie on statement count. Only one asks the database to count the lines. If each sale contained ten thousand lines, the difference in transferred rows, allocation and managed state would matter. For editing individual lines, the graph may be exactly what the operation needs.

**Interview strategy.** Start with the use case, draw the object graph and transaction boundary, predict SQL, then choose a measurement that could disprove your prediction. A correct response body alone cannot expose a wasteful query plan.

## 3. Fundamentals

### Separate the layers

| Layer | Responsibility in the lab |
|---|---|
| Spring Data JPA | Creates the `Sales` repository proxy, implements common operations and binds declared queries |
| Jakarta Persistence (JPA) | Defines entity states, `EntityManager`, JPQL, mappings, version checks and lock modes |
| Hibernate ORM | Implements persistence, tracks state, initializes collections, schedules SQL and exposes statistics |
| JDBC and pgJDBC | Bind values and execute statements or batches over a connection |
| PostgreSQL | Enforces constraints, isolates transactions, takes locks and persists committed changes |

A repository proxy is a Spring object. A lazy entity proxy or persistent collection is a Hibernate mechanism for deferred loading. The former can work perfectly while the latter fails after the persistence context closes.

### Entity state is relative to a persistence context

A persistence context tracks managed objects by persistent identity. Within one context, repeated finds of the same entity type and primary key resolve to the same managed instance. Separate contexts can represent that row with different Java objects and different observed versions.

```mermaid
flowchart LR
    N[New object] -->|persist| M[Managed instance]
    DB[Database row] -->|find or query| M
    M -->|detach or clear or close| D[Detached instance]
    M -->|remove| R[Removed instance]
    R -->|flush| X[DELETE issued]
    D -.->|merge copies state| M
```

The dotted edge represents copying. A detached argument remains detached. `merge` returns the managed destination. Depending on state and context, Hibernate may load a managed instance before copying. A removed entity is scheduled for deletion. Issuing SQL still leaves room for rollback.

| Operation | Consequence | Common mistake |
|---|---|---|
| `persist(newSale)` | Makes that instance managed, cascades where configured | Assuming the insert must execute immediately |
| `find(Sale.class, id)` | Returns managed instance or null | Expecting a fresh database read each time |
| `getReference(...)` | Can supply a reference without loading full state | Treating it as proof that the row exists |
| `merge(detached)` | Copies eligible state into a managed object and returns it | Editing the old argument after merge |
| `flush()` | Synchronizes pending changes with the database in the transaction | Assuming the change is durable |
| `clear()` | Detaches all managed objects | Losing changes that were never flushed |
| `refresh(managed)` | Reloads state visible to the transaction | Overwriting pending in-memory edits |

The first-level cache belongs to the persistence context. A JPQL predicate query can still issue SQL to discover matching IDs even when some objects are already managed. The identity map then resolves those identities. Optional second-level caching spans contexts and requires an explicit consistency and invalidation strategy. Caching arbitrary query results is a separate concern.

### What does save actually do?

Spring Data JPA's default repository implementation checks whether the entity is new. A nullable, nonprimitive version is consulted first when present. Otherwise the usual fallback is a null ID. Implementing `Persistable` allows custom newness detection, useful for assigned IDs. A primitive version cannot use null as the unsaved marker.

- A new `Sale` has null `Long version`. The repository calls `persist`.
- A loaded, detached sale has a version. The repository calls `merge`. Use the returned reference for further managed changes.
- A managed sale in a normal writable transaction can change through a domain method. Hibernate detects the change without an additional `save`.
- `saveAndFlush` requests synchronization of the persistence context. It can expose an unrelated pending constraint failure too.

A non-null ID alone cannot distinguish a new assigned-ID object from a detached one. Avoid reconstructing an entire entity from a partial request and merging it. Load the authorized aggregate, check its expected version and apply the permitted change.

### Relationships, ownership and lifecycle

```text
sale                                  sale_line
id          primary key  <----------  sale_id   non-null foreign key
version                               id        primary key
destination                           sku
```

In this model, the many-to-one field `SaleLine.sale` owns the foreign key. `Sale.lines` is the inverse side. Its `mappedBy = "sale"` refers to the Java field. A helper that adds a child must set the owner and update the collection. The two assignments serve different purposes, one for the database relationship and one for a coherent in-memory graph.

| Mapping | Default fetch in Jakarta Persistence | Practical consideration |
|---|---|---|
| Many-to-one | EAGER | Use an explicit lazy mapping where appropriate and fetch according to use case |
| One-to-one | EAGER | Optional inverse associations may need extra work to determine whether a row exists |
| One-to-many | LAZY | Join fetching a collection multiplies rows |
| Many-to-many | LAZY | Model the join as an entity when it owns quantity, dates or permissions |

EAGER requires availability and can use secondary selects. LAZY is a provider hint. Neither setting prescribes one particular SQL join. Hibernate can use proxies and collection wrappers. Keep entity classes proxy-friendly, supply a protected or public no-argument constructor and avoid lazy associations in generated `toString`, `equals` and `hashCode`. A generated ID that changes after insertion can break hash collection membership. Java 25 records make useful DTOs here. Their final shape is unsuitable for portable JPA entities.

**Cascades propagate operations.** PERSIST includes children on creation, MERGE copies associated state, REMOVE propagates parent deletion, REFRESH reloads and DETACH detaches. ALL combines them. The lab's line has no independent lifecycle, so the parent owns all five. Orphan removal also deletes an existing privately owned line removed from the relationship at flush. Never propagate removal from an order line to a shared product merely because the association is convenient. Database foreign-key cascades are a separate mechanism.

## 4. Internal mechanics

### Dirty checking, flush and commit

The following timeline models one normal transaction with an existing row. SQL is schematic.

```mermaid
sequenceDiagram
    participant S as Service
    participant H as Persistence context
    participant P as PostgreSQL
    S->>H: find sale 7
    H->>P: SELECT sale
    P-->>H: Pune, version 3
    S->>H: redirect to Mumbai
    S->>H: flush
    H->>H: identify dirty state
    H->>P: UPDATE where id 7 and version 3
    P-->>H: 1 row updated
    S->>P: transaction commits or rolls back
```

Hibernate normally retains loaded state for dirty checking. It compares current state at flush, with bytecode-enhanced tracking available in some configurations. Collection changes are tracked separately. The action queue organizes inserts, updates and deletes according to provider rules. Java method call order alone cannot predict SQL order.

```sql
UPDATE sale
SET destination = ?, version = ?
WHERE id = ? AND version = ?;
```

With an old version of 3 the new version here is 4. If another transaction already committed version 4, the stale predicate matches no row. Hibernate can detect the conflict from the affected row count.

In AUTO flush mode, pending changes can be synchronized before a relevant query so that the query sees them. A transaction commit normally triggers synchronization. An explicit flush can surface a constraint violation earlier. Some constraints are deferred until commit. Sequence allocation can obtain identifiers before insertion. Identity generation often requires an early insert to retrieve the key.

**Rollback experiment.** `rollbackAfterFlush` changes the destination, calls flush and then throws. Reading in a new transaction still returns Pune. A Java object already mutated in memory is a poor rollback oracle. Discard failed context state and verify through a fresh transaction.

### Why the extra selects appear

Simplified SQL for the lab's first path, with a fresh context, no collection batch fetching and no warm cache.

```sql
SELECT id, destination, version FROM sale ORDER BY id;
SELECT id, sale_id, sku FROM sale_line WHERE sale_id = ?;
```

The second shape runs once per uninitialized collection, including the empty one. Hibernate has to discover that the last sale has no lines. The effective N depends on distinct uninitialized associations, not just the number of loop iterations.

A plain JPQL `join` can restrict which roots qualify without initializing their collections. A `join fetch` requests initialization. A left fetch join keeps roots with no children. Hibernate 6 removes duplicate root references from entity fetch-join results in memory. SQL still transfers a parent row per matching child, plus a null-extended row for an empty parent.

For a summary, `count(l.id)` ignores that null-extended row. `count(*)` would report one for an empty sale. A constructor projection creates DTOs directly from the selected values. Spring Data also supports interface projections. Nested property paths can introduce joins and additional materialization. Inspect the actual projection query.

### Three different meanings of batching

| Mechanism | Unit | Purpose |
|---|---|---|
| Association batch fetching | Several uninitialized proxy or collection keys per select | Reduce lazy read round trips |
| JDBC write batching | Compatible statements submitted through a JDBC batch | Reduce per-execution overhead |
| Application chunking | Work accumulated before flush and clear, or before a separate commit | Bound managed state or transaction size |

Hibernate's `@BatchSize` or `hibernate.default_batch_fetch_size` can group eligible loads. With ideal groups of B, a root query plus N collection loads might take roughly `1 + ceil(N/B)` statements. Traversal order, cache hits and available keys affect actual batches. The lab leaves read batching off to expose the baseline.

For inserts, `hibernate.jdbc.batch_size=16` sets a maximum and `hibernate.order_inserts=true` helps group compatible statements. Sequence IDs allow inserts to be queued. Hibernate disables ordinary insert batching for identity-generated entities. `saveAll` alone provides no guarantee about a single SQL statement, batch or network exchange.

### Optimistic and pessimistic concurrency

| Step | Optimistic schedule | Pessimistic schedule |
|---|---|---|
| T1 | Load version v | Select the sale using PESSIMISTIC_WRITE |
| T2 | Modify and commit v + 1 | Request a conflicting row lock using NOWAIT |
| Outcome | T1's stale flush fails | T2 gets PostgreSQL SQLSTATE `55P03` |
| Recovery | Roll back, reload and reconsider the command | End failed transaction, retry later if safe |

An ordinary PostgreSQL snapshot read can still see a committed row during a conflicting write lock. A row lock does not serialize every reader, every child row or an absent row. Two writers can also modify different rows while violating one shared invariant. Use an appropriate constraint, conditional update, locked coordination row or stronger isolation with retries.

The tests use two overlapping physical transactions on one thread. The helper suspends the outer transaction and acquires a separate connection for the inner one. The first still owns its locks. NOWAIT makes the conflict deterministic. Without it, waiting for the suspended outer transaction could hang the test. A connection pool needs capacity for both. E06 examines propagation and resource use in detail.

## 5. Implementation

### Minimal managed update

Illustrative service method inside a Spring bean with an injected `Sales sales` and Spring's `@Transactional`. Enter through the service proxy.

```java
@Transactional
public void redirect(long id, String destination) {
    Sale sale = sales.findById(id).orElseThrow();
    sale.redirect(destination);
}
```

The service transaction keeps the result managed through mutation and commit. If the only transaction were inside the repository read, the instance could already be detached by the time `redirect` runs. The lab uses explicit transaction callbacks so each boundary is visible.

### Run the PostgreSQL lab

From the handbook root with Docker running and Maven using JDK 25, run these commands.

```shell
mvn -v
mvn -f examples/E05-spring-data-jpa-and-hibernate/pom.xml clean verify
mvn -f examples/E05-spring-data-jpa-and-hibernate/pom.xml "-Dtest=SalesTest#compareReads" "-Dlogging.level.org.hibernate.SQL=DEBUG" test
mvn -f examples/E05-spring-data-jpa-and-hibernate/pom.xml "-Dtest=SalesTest#chunkedInsert" "-Dlogging.level.org.hibernate.orm.jdbc.batch=TRACE" test
```

The first build can download dependencies and container images. This test-only project uses a Testcontainers JDBC URL to start a disposable PostgreSQL database. **Keep the test datasource isolated.** The fixture uses schema creation and deletion plus TRUNCATE before each case. Never override this URL with a shared database. Do not run these tests in parallel, since they share rows and factory-wide statistics.

The full build runs nine tests. The SQL logging command includes fixture writes and sequence allocation. The read assertions clear statistics after seeding and use independent transactions. The insert trace should show batches of 16, 16 and 3. Actual table IDs need not start at one. The tests use generated values.

### Complete build, mappings and repository

The repository uses JPQL entity names and Java attribute names. The tests also use native SQL table names under Boot's naming conventions. Hibernate generates the lab schema. For a deployed service use reviewed migrations and schema validation.
