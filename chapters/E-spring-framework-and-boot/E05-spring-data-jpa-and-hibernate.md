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

#### [pom.xml](../../examples/E05-spring-data-jpa-and-hibernate/pom.xml)

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>
    <groupId>handbook</groupId>
    <artifactId>e05-sales</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-jpa</artifactId>
        </dependency>
        <dependency>
            <groupId>org.postgresql</groupId>
            <artifactId>postgresql</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.testcontainers</groupId>
            <artifactId>postgresql</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
            <exclusions>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-core</artifactId>
                </exclusion>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-junit-jupiter</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
    </dependencies>
</project>
```

#### [src/test/resources/application.properties](../../examples/E05-spring-data-jpa-and-hibernate/src/test/resources/application.properties)

```properties
spring.datasource.url=jdbc:tc:postgresql:17-bookworm:///sales
spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver
spring.jpa.hibernate.ddl-auto=create-drop
spring.jpa.open-in-view=false
spring.jpa.properties.hibernate.generate_statistics=true
spring.jpa.properties.hibernate.jdbc.batch_size=16
spring.jpa.properties.hibernate.order_inserts=true
spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch=true
logging.level.org.hibernate.stat=warn
logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=warn
```

#### [src/main/java/handbook/sales/Sale.java](../../examples/E05-spring-data-jpa-and-hibernate/src/main/java/handbook/sales/Sale.java)

```java
package handbook.sales;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;

@Entity
public class Sale {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;
    @Version
    private Long version;
    @Column(nullable = false)
    private String destination;
    @OneToMany(mappedBy = "sale", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<SaleLine> lines = new ArrayList<>();

    protected Sale() {}

    public Sale(String destination) {
        redirect(destination);
    }

    public void redirect(String destination) {
        if (destination == null || destination.isBlank()) throw new IllegalArgumentException();
        this.destination = destination;
    }

    public void add(String sku) {
        lines.add(new SaleLine(this, sku));
    }

    public void removeFirst() {
        lines.removeFirst().unlink();
    }

    public Long id() { return id; }
    public Long version() { return version; }
    public String destination() { return destination; }
    public int lineCount() { return lines.size(); }
}
```

#### [src/main/java/handbook/sales/SaleLine.java](../../examples/E05-spring-data-jpa-and-hibernate/src/main/java/handbook/sales/SaleLine.java)

```java
package handbook.sales;

import jakarta.persistence.*;

@Entity
public class SaleLine {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sale_id", nullable = false)
    private Sale sale;
    @Column(nullable = false)
    private String sku;

    protected SaleLine() {}

    SaleLine(Sale sale, String sku) {
        if (sku == null || sku.isBlank()) throw new IllegalArgumentException();
        this.sale = sale;
        this.sku = sku;
    }

    void unlink() { sale = null; }
}
```

#### [src/main/java/handbook/sales/Summary.java](../../examples/E05-spring-data-jpa-and-hibernate/src/main/java/handbook/sales/Summary.java)

```java
package handbook.sales;

public record Summary(Long id, String destination, long lineCount) {}
```

#### [src/main/java/handbook/sales/Sales.java](../../examples/E05-spring-data-jpa-and-hibernate/src/main/java/handbook/sales/Sales.java)

```java
package handbook.sales;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface Sales extends JpaRepository<Sale, Long> {
    @Query("select s from Sale s order by s.id")
    List<Sale> roots();

    @Query("select s from Sale s left join fetch s.lines order by s.id")
    List<Sale> details();

    @Query("""
            select new handbook.sales.Summary(s.id, s.destination, count(l.id))
            from Sale s left join s.lines l
            group by s.id, s.destination order by s.id
            """)
    List<Summary> summaries();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Sale s where s.id = :id")
    Optional<Sale> forUpdate(@Param("id") long id);
}
```

## 6. Alternatives and trade-offs

| Choice | Use when | Watch for |
|---|---|---|
| Managed entity and domain methods | Applying a business change that depends on current state | Dirty checking, transaction duration and accidental writes |
| Constructor projection | The response needs a known set of scalars | A DTO with an entity argument can still load an entity |
| Fetch join | A bounded set of parents needs one collection now | Joined row count, ordering and pagination |
| Entity graph | Several repository methods need the same association choices | Provider controls SQL shape. Verify query counts. |
| Batch fetching | Optional navigation makes a single join wasteful | Extra round trips and dependence on available keys |
| JPQL bulk update | A set of rows can change under one predicate | Stale managed objects, lifecycle callbacks and version handling |
| JDBC or native SQL | A report needs database-specific windows, locking or upsert | Explicit mapping, dialect coupling and concurrency tests |

A fetch graph treats attributes outside the graph as lazy under the graph semantics. A load graph retains mapped defaults for unspecified attributes. Providers may fetch additional state. An entity graph describes desired availability. A SQL plan and test establish the actual cost.

For a bulk update, flush pending work first. Apply a predicate including tenant and expected version where relevant, increment the version explicitly if required, inspect the affected count and then clear or refresh stale objects. Clearing also detaches unrelated objects. Isolate bulk work in a narrow transaction where possible.

## 7. Production considerations

### Paginate roots before loading a collection

Suppose the first sale has 200 lines and the client requests 20 sales. Limiting the joined SQL result to 20 rows could leave a single incomplete sale. Hibernate can instead fetch the matching rows and apply pagination in memory. The lab enables `hibernate.query.fail_on_pagination_over_collection_fetch` to surface this mistake.

1. Page root IDs in stable order, with an immutable tie-breaker. Apply authorization and filter predicates before limiting.
2. Fetch the required children for those IDs in a bounded second query. Skip the query for an empty page. Apply tenant scope again.
3. Restore the order of the first query. An IN list does not preserve input order.
4. Decide what to do if rows change between queries. Under PostgreSQL READ COMMITTED the second statement can observe a newer snapshot. Choose stronger consistency or a single projection statement if the contract requires it.

If the endpoint needs only summaries, page the aggregated projection directly. For a `Page` with totals, ensure the count query counts matching parents. A `Slice` avoids a separate total when only continuation matters.

### Bound the persistence context and transaction

Keep the web contract in E04 independent of managed entities. Transform results before leaving the service boundary. Open EntityManager in View can allow additional lazy SQL during serialization, obscuring the read cost and potentially observing newer data. The lab disables it.

A Hibernate session is not thread-safe. The injected EntityManager proxy can direct calls to the current transactional context. Do not hand managed entities or a live context to parallel workers. Pass immutable commands or IDs, establish independent transactions and bound concurrency by the connection pool and database capacity. Virtual threads do not increase available connections.

### Diagnose before tuning

- Correlate a request with normalized SQL, rows returned, entity loads, connection wait time and lock waits. Avoid logging production bind values containing sensitive data.
- Separate prepared statement count, database executions, network trips and elapsed time. The lab's statistics are factory-wide. Concurrent tests or production traffic can invalidate per-call attribution.
- Inspect plans with representative distributions. PostgreSQL does not automatically index a referencing foreign key. Consider an index on `sale_line(sale_id)` for selective lookups. An aggregate over most rows may still favor a scan.
- Keep lock scopes small and acquire multiple rows in a consistent order. Define a time budget. After failure, retry a complete transaction only when business semantics permit replay. Never hold a row lock while waiting for a remote payment provider.
- A list with no ordering annotation has no durable first element. The orphan test asserts remaining row counts. To delete a particular SKU, identify the child by a stable key and verify ownership. For meaningful persisted positions, model order explicitly.

## 8. Interview questions and answers

### 1. How does a repository method become SQL?

Spring Data creates a proxy. A base repository operation delegates to an implementation, while a declared query can be derived from the method or supplied explicitly. Hibernate translates the persistence operation or JPQL into dialect-specific SQL, binds values through JDBC and maps the result. A context hit may avoid a select for a primary-key lookup.

### 2. Why can an update succeed without save?

The object was loaded into a writable persistence context participating in a transaction. Hibernate detects the changed field and schedules an update at flush. If the read returned a detached object or tracking is disabled, changing the Java field alone does not produce the same guarantee.

### 3. When should I use the return value from save?

Always retain it if further work depends on the managed instance. For new objects persist manages the supplied instance. For detached objects merge copies eligible state into another instance. A transaction boundary can detach the returned instance again. A caller must understand both newness and scope.

### 4. Why does a second find return stale data?

The context already manages that identity. A second find can return the existing object without checking for a concurrent commit. Refresh only when discarding local changes is acceptable. Even a fresh query is constrained by the isolation level of the transaction.

### 5. Can EAGER loading cause N+1?

Yes. Availability is the requirement. Hibernate may select parents first and then fetch required associations with secondary queries. I start with a cold context, count SQL while materializing the actual response and choose a projection, fetch join or batch plan based on what the consumer needs.

### 6. Does DISTINCT solve a collection join explosion?

SQL DISTINCT compares complete projected rows. Two children can have different IDs while sharing a parent. Hibernate 6 can collapse repeated root references in memory, but the joined rows still cross the connection. Joining two independent collections can multiply their cardinalities. Split the reads or aggregate separately.

### 7. How does orphan removal differ from cascade remove?

Remove propagation applies when deleting the parent. Orphan removal also handles removal of a privately owned child from the relationship while the parent survives. I use it for lines whose lifecycle belongs to a sale. Shared catalog products have independent lifecycles.

### 8. What does a successful flush establish?

The provider synchronized pending work so far. It may have checked a version and encountered immediate constraints. The transaction can still roll back or fail later. I verify the observable result through a new transaction after completion.

### 9. How do you prove writes were batched?

Check the identifier strategy and batch configuration, then inspect batch execution traces or JDBC instrumentation. Seeing 35 inserts in Hibernate statistics only proves 35 entity inserts. This lab recorded three JDBC batches and separately verified the committed row count.

### 10. Does a parent version protect every child update?

Do not assume so. A change to a child entity's scalar property can leave the parent unchanged. For an invariant spanning all children, ensure every writer coordinates on the same state, for example through a parent version increment, a locked parent or a database constraint. Test two writers modifying different children.

## 9. Production scenarios

### A. A list endpoint gets slower with every extra sale

Assume each serializer traverses lines solely to count them. Capture SQL during response construction, including serialization. If the same child lookup repeats with different keys, replace traversal with the aggregate projection below. Verify empty parents, duplicate SKUs and a representative large page. If consumers later require line details, give that path a separate fetch plan.

### B. Removing an item deletes another customer's catalog entry

Assume cascade REMOVE was added from a line to a shared product. Stop the affected write path, inspect database constraints and reconcile deleted rows from recovery data. Restrict cascade to private children, add a shared-product fixture and prove that deleting one sale preserves the product and the other sale. A foreign key can prevent some invalid deletions but cannot capture every ownership rule.

### C. Two operators redirect the same delivery

Assume each client edited version 7. When the second submission arrives, reloading the current row alone may already show version 8. Compare the client's expected version before applying the command and keep the database version check for a race after that read. Return a conflict or a failed HTTP precondition as appropriate. Show the updated state rather than replaying an operator's stale intent automatically.

### D. The nightly import exhausts heap and holds locks for minutes

Examine heap retention, batch traces, pool use and transaction age. Stream input, periodically flush and clear, and measure changes with the same dataset. If rollback cost remains unacceptable, introduce independently committed chunks with a durable source offset and a uniqueness rule for replay. This changes all-or-nothing semantics. Agree on what readers may see during a partially completed import.

## 10. Solved problems

The repository and entities in section 5 plus the complete test suite below implement the following four solutions. The fixtures create real PostgreSQL rows in a disposable database.

### Problem 1 — Count lines without losing empty sales

**Input.** Pune has A and B, Delhi has C, Goa has none. Return counts in ascending generated ID order. Expected result is 2, 1, 0.

**Solution.** `compareReads` seeds in one committed transaction, clears the statistics and runs each plan in a different context. Lazy traversal performs the root query plus three loads. The left fetch join returns four SQL rows for three parent objects. The aggregate groups by ID and destination, counting only non-null line IDs. It returns three DTOs and loads no entities.

Grouping by destination alone would merge distinct sales in the same city. An inner join would lose Goa. For P parents and L total lines, a full graph retains roughly O(P + L) objects while the summaries occupy O(P) application space. Database work remains plan-dependent. Check counts and values together to prevent a fast but incomplete query passing the test.

### Problem 2 — Diagnose a disappearing update

**Input.** Load Pune, close the context, redirect to Kochi and expect a durable change. A mutation alone leaves the database at Pune.

**Solution.** `mergeReturnsManagedCopy` saves the detached object in a fresh transaction. Check identity and membership for both objects, then read from a third transaction. For a small patch prefer the managed update in `identityAndDirtyChecking` to avoid copying unrelated stale fields. `rollbackAfterFlush` demonstrates that an issued update can disappear after rollback.

**Edge cases.** An uninitialized detached collection cannot be traversed under the lab's configuration. `lazyOutsideContext` asserts the exception. `orphanAndCascade` checks a different lifecycle issue by removing one line, then deleting its parent. Total child rows fall from three to two to one, leaving the unrelated sale intact.

### Problem 3 — Reproduce competing writes without sleeps

**Input.** Two transactions target the same sale. One changes Pune to Chennai while another still holds the old version and wants Surat.

**Solution.** `staleWriter` opens the first transaction, reads and suspends it, commits Chennai in the second, then flushes Surat in the resumed context. Check for the JPA optimistic exception at explicit flush and verify Chennai from a third transaction. Exception translation can differ if the provider failure surfaces through a repository or at commit.

For the locking variant, `conflictingLock` obtains a JPA write lock and deliberately attempts a conflicting native NOWAIT lock through another connection. The inner transaction aborts with SQLSTATE 55P03. The exception is asserted outside the inner transaction. After the outer transaction finishes, a fresh acquisition succeeds. This proves a conflict and release under a controlled schedule. It does not measure contention under load.

### Problem 4 — Import 35 sales with bounded managed state

**Input.** Persist destinations Depot-1 through Depot-35. Batch size is 16. Every row must commit or all must roll back.

**Solution.** `chunkedInsert` uses one transaction. After items 16 and 32, flush before clearing. Flush the last three and clear again. Check 35 entity inserts and 35 rows after commit. The separate TRACE run showed two full batches and one partial batch.

The loop performs O(n) application work and retains O(B) managed sales for batch size B, excluding provider and database overhead. For zero items the final flush is harmless. For exactly 32, there is no partial batch. A failure in the last group still rolls back earlier flushed groups. If independent commits are required, change the recovery contract first.

### Complete integration tests

#### [src/test/java/handbook/sales/SalesTest.java](../../examples/E05-spring-data-jpa-and-hibernate/src/test/java/handbook/sales/SalesTest.java)

```java
package handbook.sales;

import jakarta.persistence.*;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;
import org.hibernate.LazyInitializationException;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = SalesTest.Config.class)
class SalesTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Config {}

    @Autowired Sales sales;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory factory;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    private Statistics stats;

    private <T> T tx(Supplier<T> action) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> action.get());
    }

    @BeforeEach
    void reset() {
        jdbc.execute("truncate table sale_line, sale");
        stats = factory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
    }

    private long seed() {
        return tx(() -> {
            var a = new Sale("Pune");
            a.add("A");
            a.add("B");
            var b = new Sale("Delhi");
            b.add("C");
            sales.saveAll(List.of(a, b, new Sale("Goa")));
            return a.id();
        });
    }

    @Test
    void identityAndDirtyChecking() {
        long id = seed();
        tx(() -> {
            var sale = em.find(Sale.class, id);
            assertThat(em.find(Sale.class, id)).isSameAs(sale);
            long before = sale.version();
            sale.redirect("Mumbai");
            em.flush();
            assertThat(sale.version()).isEqualTo(before + 1);
            em.clear();
            assertThat(em.contains(sale)).isFalse();
            return null;
        });
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Mumbai");
    }

    @Test
    void mergeReturnsManagedCopy() {
        long id = seed();
        Sale detached = tx(() -> em.find(Sale.class, id));
        detached.redirect("Kochi");
        tx(() -> {
            Sale managed = sales.save(detached);
            assertThat(managed).isNotSameAs(detached);
            assertThat(em.contains(managed)).isTrue();
            assertThat(em.contains(detached)).isFalse();
            return null;
        });
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Kochi");
    }

    @Test
    void rollbackAfterFlush() {
        long id = seed();
        assertThatThrownBy(() -> tx(() -> {
            em.find(Sale.class, id).redirect("Mumbai");
            em.flush();
            throw new IllegalStateException("cancel");
        })).isInstanceOf(IllegalStateException.class).hasMessage("cancel");
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Pune");
    }

    @Test
    void orphanAndCascade() {
        long id = seed();
        tx(() -> {
            em.find(Sale.class, id).removeFirst();
            return null;
        });
        assertThat(jdbc.queryForObject("select count(*) from sale_line", Long.class)).isEqualTo(2);
        tx(() -> {
            sales.deleteById(id);
            return null;
        });
        assertThat(jdbc.queryForObject("select count(*) from sale_line", Long.class)).isOne();
    }

    @Test
    void lazyOutsideContext() {
        long id = seed();
        Sale detached = tx(() -> em.find(Sale.class, id));
        assertThatThrownBy(detached::lineCount).isInstanceOf(LazyInitializationException.class);
    }

    private List<Integer> counts(List<Sale> rows) {
        return rows.stream().map(Sale::lineCount).toList();
    }

    @Test
    void compareReads() {
        seed();
        stats.clear();
        assertThat(tx(() -> counts(sales.roots()))).containsExactly(2, 1, 0);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(4);
        stats.clear();
        assertThat(tx(() -> counts(sales.details()))).containsExactly(2, 1, 0);
        assertThat(stats.getPrepareStatementCount()).isOne();
        stats.clear();
        var result = tx(sales::summaries);
        assertThat(result).extracting(Summary::lineCount).containsExactly(2L, 1L, 0L);
        assertThat(stats.getPrepareStatementCount()).isOne();
        assertThat(stats.getEntityLoadCount()).isZero();
    }

    @Test
    void staleWriter() {
        long id = seed();
        assertThatThrownBy(() -> tx(() -> {
            var stale = em.find(Sale.class, id);
            tx(() -> {
                em.find(Sale.class, id).redirect("Chennai");
                return null;
            });
            stale.redirect("Surat");
            em.flush();
            return null;
        })).isInstanceOf(OptimisticLockException.class);
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Chennai");
    }

    @Test
    void conflictingLock() {
        long id = seed();
        String sql = "select id from sale where id = ? for update nowait";
        tx(() -> {
            sales.forUpdate(id).orElseThrow();
            assertThatThrownBy(() -> tx(() -> jdbc.queryForObject(sql, Long.class, id)))
                    .isInstanceOf(DataAccessException.class)
                    .rootCause().isInstanceOfSatisfying(SQLException.class,
                            ex -> assertThat(ex.getSQLState()).isEqualTo("55P03"));
            return null;
        });
        assertThat(tx(() -> jdbc.queryForObject(sql, Long.class, id))).isEqualTo(id);
    }

    @Test
    void chunkedInsert() {
        tx(() -> {
            for (int i = 1; i <= 35; i++) {
                em.persist(new Sale("Depot-" + i));
                if (i % 16 == 0) {
                    em.flush();
                    em.clear();
                }
            }
            em.flush();
            em.clear();
            return null;
        });
        assertThat(stats.getEntityInsertCount()).isEqualTo(35);
        assertThat(sales.count()).isEqualTo(35);
    }
}
```

## 11. Quick revision

| Signal | First question |
|---|---|
| Setter had no database effect | Was the instance managed inside a writable transaction? |
| New object unexpectedly selected | Which ID and version values drove newness detection? |
| Foreign key missing | Did the owning side change? |
| Lazy initialization failure | Was required data materialized before detachment? |
| Correct JSON, excessive SQL | How many distinct associations were traversed? |
| Fetch join, high memory | How many joined rows per root and where was pagination applied? |
| Inserts unbatched | Are IDs available before insert and statements compatible? |
| Stale update or lock failure | Which state did each transaction observe or lock? |

**Interview takeaway.** “I name the owner, the persistence context and the transaction separately. Then I explain when the provider issues SQL, which invariant the database protects and how I would verify the result from a new transaction.”

## 12. References

- [Jakarta Persistence 3.1](https://jakarta.ee/specifications/persistence/3.1/jakarta-persistence-spec-3.1) defines lifecycle, relationships, cascades and lock modes.
- [Hibernate ORM 6.6 User Guide](https://docs.hibernate.org/orm/6.6/userguide/html_single/Hibernate_User_Guide.html) covers flushing, fetch strategies, identifier generation, batching and statistics.
- Spring Data JPA documents [entity persistence](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/entity-persistence.html), [locking](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/locking.html), [query methods](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/query-methods.html) and [projections](https://docs.spring.io/spring-data/jpa/reference/repositories/projections.html).
- [PostgreSQL 17 explicit locking](https://www.postgresql.org/docs/17/explicit-locking.html) explains conflicting row locks. [Testcontainers JDBC](https://java.testcontainers.org/modules/databases/jdbc/) describes disposable JDBC databases.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E04 — Spring MVC and REST APIs](E04-spring-mvc-and-rest-apis.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E05 generated.** Next is [E06 — Spring transaction management](E06-spring-transaction-management.md) (P0).

**Verification.** Maven 3.9.9 clean verify ran all nine tests on Temurin 25.0.5.1+2 and disposable PostgreSQL 17.10 without failures, errors or skips. The read plans prepared 4, 1 and 1 statements. The NOWAIT test observed 55P03. A focused batch trace showed 16, 16 and 3 inserts. These tests use an isolated schema and deterministic transaction ordering. The service fragment, pagination design and operational scenarios are illustrative. No production benchmark was run.
