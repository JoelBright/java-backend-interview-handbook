# E06 — Spring transaction management

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Prerequisites** · E03 on call paths through proxies, E05 on flush and locking, SQL updates and unique keys.
- **Stack** · Boot 3.5.16, Framework 6.2.19, Spring JDBC, Testcontainers and PostgreSQL 17. This chapter uses imperative transactions with one local JDBC datasource.
- **Goals** · Predict durable state after exceptions, distinguish logical scopes from physical transactions, reproduce a snapshot change and design a handoff to an external consumer that survives process failures.

[Transaction mechanics](#4-internal-mechanics) · [Wallet lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A wallet starts at 100 minor units. A debit of 10 succeeds. Receipt creation throws an IOException. The caller sees a failure, retries, and the balance becomes 80. How could two failed calls spend money?

Spring's transaction interceptor sees the exception, applies the configured rollback rule and completes the transaction. With the usual defaults a checked IOException permits commit. Failure from the caller's perspective and database rollback are separate observations. The first two tests below reproduce both possible database outcomes.

Start an interview answer with three boundaries.

1. **Business invariant.** Which changes must become visible together? Here a successful payment must reduce the balance and leave a durable event to deliver.
2. **Resource boundary.** Which changes share a physical transaction? A database row and another row on the same connection can. An ordinary HTTP request to a receipt service cannot.
3. **Failure boundary.** Where can the caller lose evidence of success? A response can be lost after commit. A relay can fail after the consumer accepted a message.

## 3. Fundamentals

### ACID through the wallet example

| Property | What it means here | What still needs design |
|---|---|---|
| Atomicity | A failed outbox insert rolls back the paired debit | Both writes must participate in one transaction |
| Consistency | Constraints and correct application transitions preserve invariants | The database cannot infer that every debit needs an event unless the design enforces it |
| Isolation | Concurrent activity is observed according to the database isolation level | A sequence of individually valid decisions can still violate a cross-row rule |
| Durability | A successful commit persists under the database's configured durability guarantees | Replication, failover and acknowledgement settings determine what survives a particular disaster |

Use an integer number of minor units for a single currency in this example. A multi-currency ledger needs currency, scale, reconciliation and balanced postings. The example models a debit and an event only.

### Transaction vocabulary

A **logical scope** is a transaction boundary requested by a method or template. A **physical transaction** is the actual unit of commit or rollback at a resource. Two methods annotated with REQUIRED can share one physical transaction. Each logical scope still makes a rollback decision.

A **savepoint** marks a point within a physical transaction. Rolling back to it reverses later work in that transaction. Releasing it cannot make those writes durable independently of the outer commit.

A **rollback-only** marker means the transaction cannot successfully commit. Catching an exception changes Java control flow. It does not remove this marker or heal a PostgreSQL transaction aborted by a statement error.

### Default annotation behavior

For the ordinary Spring configuration used here, `@Transactional` requests REQUIRED propagation, the transaction manager's default isolation and timeout, and a writable transaction. Unhandled RuntimeException and Error trigger rollback by default. Checked exceptions ordinarily do not. Spring 6.2 also supports changing the global rollback default. Inspect application configuration and specific rules before diagnosing a real system.

- Use `rollbackFor = IOException.class` for a typed rollback rule. Prefer type-safe attributes to class-name patterns that can match unintended exceptions.
- A more specific `noRollbackFor` can allow a known business exception to leave work committed. It cannot reverse an earlier resource failure.
- If the method catches a failure internally and returns normally, its interceptor cannot infer the original exception. Explicitly mark rollback-only when a normal result must accompany rollback, or use a template with a deliberate result type.
- `readOnly = true` conveys intent to the manager, provider and driver. Enforcement varies. It is unsuitable as an authorization rule.
- A timeout applies to a newly created transaction as supported by the manager. It cannot guarantee cancellation of an arbitrary remote call. Budget database, connection acquisition and network time separately.

## 4. Internal mechanics

### Follow the proxy to the connection

```mermaid
sequenceDiagram
    participant C as Caller
    participant P as Ledger proxy
    participant M as Transaction manager
    participant L as Ledger target
    participant D as PostgreSQL
    C->>P: pay(eventId, 20)
    P->>M: obtain REQUIRED transaction
    M->>D: obtain connection and begin work
    P->>L: invoke pay
    L->>D: conditional debit
    L->>D: insert outbox event
    L-->>P: return
    P->>M: complete transaction
    M->>D: commit
    M-->>P: release resources
    P-->>C: return
```

This conceptual sequence assumes no ambient transaction. With a participating scope, physical completion is deferred to its owner. If an exception crosses the target boundary, the interceptor chooses completion behavior using the rollback rules. A commit can itself fail after the target returned.

For JDBC the manager associates a connection with the current transaction on the executing thread. `JdbcTemplate` obtains a transaction-aware connection through Spring. Manually opening another independent connection can escape the transaction. Connection pooling does not make unrelated connections share a transaction.

Boot supplies the infrastructure in this lab. In an application with multiple managers, choose the intended manager explicitly. Two independent local managers do not acquire atomic commit merely because a method touches both. A coordinated global transaction requires participating resources and additional infrastructure.

### Propagation decision table

| Propagation | No existing transaction | Existing compatible transaction |
|---|---|---|
| REQUIRED | Start one | Join |
| REQUIRES_NEW | Start one | Suspend outer and start independent transaction |
| NESTED | Start one | Use a savepoint when supported |
| SUPPORTS | Run without a physical transaction | Join |
| MANDATORY | Fail | Join |
| NOT_SUPPORTED | Run without one | Suspend and run without one |
| NEVER | Run without one | Fail |

Suspension and nested support depend on the manager. The lab uses Spring JDBC savepoints. A JPA persistence context is not automatically rewound when JDBC rolls back to a savepoint. Do not transfer the nested result to arbitrary managed entity graphs without checking provider support and state.

When a REQUIRED method joins, its requested isolation generally cannot change the existing physical transaction. A manager can be configured to reject incompatible participation. Set isolation on the actual owner. To use independent isolation, decide whether separate commit semantics are acceptable before choosing REQUIRES_NEW.

### Why an unexpected rollback is useful

```text
outer REQUIRED begins T1
  debit succeeds in T1
  inner REQUIRED joins T1
    audit row inserted
    unchecked failure crosses inner proxy
  inner transaction advice marks T1 rollback-only
  outer catches exception and returns normally
outer interceptor attempts completion
  T1 rolls back and the caller sees UnexpectedRollbackException
```

Without the final exception, the caller might report a successful debit even though the transaction rolled back. If the inner call is an ordinary private helper with no interceptor, the same Java catch can produce a different outcome. A database error can still abort the transaction independently.

### Isolation on PostgreSQL 17

| Requested level | Repeat a plain SELECT after a concurrent commit | Relevant guarantee or risk |
|---|---|---|
| READ UNCOMMITTED | Same behavior as READ COMMITTED in PostgreSQL | Dirty reads are not available here |
| READ COMMITTED | A later statement can see the new committed value | Each statement gets a fresh view for ordinary reads |
| REPEATABLE READ | A later read sees the same transaction snapshot plus its own writes | PostgreSQL prevents phantom reads at this level but permits some serialization anomalies |
| SERIALIZABLE | Committed transactions must be consistent with some serial order | PostgreSQL can abort work to preserve that guarantee. Retry the entire transaction when safe. |

The first ordinary read in the test establishes the reader's snapshot before the writer commits. A snapshot does not lock the row against every writer. For example, two doctors can each see two people on call and independently mark themselves off duty. Updating different rows avoids a simple row-version collision. Protect the shared invariant with a coordination row, an enforceable constraint or serializable transactions with replay logic.

### Thread boundaries

Imperative Spring transaction state is normally thread-bound. A Java 25 virtual thread executes its own task with its own thread-local state. Starting another thread or submitting an asynchronous task inside a transaction does not transfer its JDBC transaction. Pass an immutable command or a durable event. Reactive transactions use a reactive manager and Reactor context, so a JDBC thread-local explanation is insufficient for a reactive chain.

## 5. Implementation

### Minimal declarative boundary

Illustrative public method on a managed bean with an injected `JdbcTemplate db`. The amount is in minor units and the wallet ID comes from an authorized command.

```java
@Transactional
public void debit(int id, long amount) {
    if (amount <= 0) throw new IllegalArgumentException();
    int updated = db.update("""
            update wallet set balance = balance - ?
            where id = ? and balance >= ?
            """, amount, id, amount);
    if (updated != 1) throw new IllegalStateException("debit rejected");
}
```

The conditional update avoids a separate check followed by a blind write. On PostgreSQL READ COMMITTED, a writer waiting on another update can re-evaluate the condition against the updated row. This protects the single-row balance condition. A transfer to another wallet still requires correct treatment of both rows.

### Run the lab

The [Maven project](../../examples/E06-spring-transaction-management/) runs against a disposable Testcontainers database. Use JDK 25 and local Docker. The configuration initializes schema and the fixture truncates tables before each test. Keep it isolated, with no datasource or profile overrides pointing to an existing database. Run tests sequentially.

```shell
mvn -v
mvn -f examples/E06-spring-transaction-management/pom.xml clean verify
mvn -f examples/E06-spring-transaction-management/pom.xml "-Dtest=LedgerTest#joinedFailure" test
```

The complete run includes eleven tests. Each starts with wallet 1 at 100 and no events or audits. There is no test-wide transaction. Assertions after service calls therefore inspect committed results. The intentionally failing methods expose alternative transaction semantics. Use `pay` as the starting point for a payment command.

### Complete build, fixtures and application code

#### [pom.xml](../../examples/E06-spring-transaction-management/pom.xml)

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
    <artifactId>e06-ledger</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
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

#### [src/test/resources/application.properties](../../examples/E06-spring-transaction-management/src/test/resources/application.properties)

```properties
spring.datasource.url=jdbc:tc:postgresql:17-bookworm:///ledger
spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver
spring.datasource.hikari.maximum-pool-size=4
spring.datasource.hikari.connection-timeout=5000
spring.sql.init.mode=always
```

#### [src/test/resources/schema.sql](../../examples/E06-spring-transaction-management/src/test/resources/schema.sql)

```sql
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
```

#### [src/main/java/handbook/ledger/Audit.java](../../examples/E06-spring-transaction-management/src/main/java/handbook/ledger/Audit.java)

```java
package handbook.ledger;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class Audit {
    private final JdbcTemplate db;

    public Audit(JdbcTemplate db) { this.db = db; }

    @Transactional
    public void required() {
        writeThenFail();
    }

    @Transactional(propagation = Propagation.NESTED)
    public void nested() {
        writeThenFail();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void independent() {
        db.update("insert into audit_log values ('attempt')");
    }

    private void writeThenFail() {
        db.update("insert into audit_log values ('discard')");
        throw new IllegalStateException("audit rejected");
    }
}
```

#### [src/main/java/handbook/ledger/Ledger.java](../../examples/E06-spring-transaction-management/src/main/java/handbook/ledger/Ledger.java)

```java
package handbook.ledger;

import java.io.IOException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class Ledger {
    private final JdbcTemplate db;
    private final Audit audit;

    public Ledger(JdbcTemplate db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    private void debit(long amount) {
        if (amount <= 0) throw new IllegalArgumentException("positive amount required");
        int rows = db.update("""
                update wallet set balance = balance - ?
                where id = 1 and balance >= ?
                """, amount, amount);
        if (rows != 1) throw new IllegalStateException("debit rejected");
    }

    @Transactional
    public void pay(UUID eventId, long amount) {
        debit(amount);
        db.update("insert into outbox(event_id, wallet_id, amount) values (?, 1, ?)",
                eventId, amount);
    }

    @Transactional
    public void checked() throws IOException {
        debit(10);
        throw new IOException("receipt failed");
    }

    @Transactional(rollbackFor = IOException.class)
    public void strict() throws IOException {
        debit(10);
        throw new IOException("receipt failed");
    }

    @Transactional
    public void optionalAudit(boolean savepoint) {
        debit(10);
        try {
            if (savepoint) audit.nested();
            else audit.required();
        } catch (IllegalStateException rejected) {
            // Intentionally let the outer method return normally.
        }
    }

    @Transactional
    public void cancel(boolean selfCall) {
        debit(10);
        if (selfCall) localAttempt();
        else audit.independent();
        throw new IllegalStateException("cancelled");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void localAttempt() {
        db.update("insert into audit_log values ('attempt')");
    }
}
```

#### [src/main/java/handbook/ledger/Relay.java](../../examples/E06-spring-transaction-management/src/main/java/handbook/ledger/Relay.java)

```java
package handbook.ledger;

import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;

public class Relay {
    public record Event(UUID id, int wallet, long amount) {}
    private final JdbcTemplate db;

    public Relay(JdbcTemplate db) { this.db = db; }

    public void deliver(UUID id, Consumer<Event> send) {
        var rows = db.query("""
                select event_id, wallet_id, amount from outbox
                where event_id = ? and not sent
                """, (rs, row) -> new Event(rs.getObject(1, UUID.class),
                        rs.getInt(2), rs.getLong(3)), id);
        if (rows.isEmpty()) return;
        send.accept(rows.getFirst());
        db.update("update outbox set sent = true where event_id = ?", id);
    }
}
```

## 6. Alternatives and trade-offs

| Tool | Choose when | Cost or failure mode |
|---|---|---|
| Declarative service transaction | One method owns a cohesive operation | Requires proxy-aware boundaries and explicit exception semantics |
| TransactionTemplate | An algorithm needs several small transactional blocks | Application code depends on Spring and must choose the right propagation |
| JDBC savepoint | Optional local work can be discarded while earlier work survives | Same connection, manager support required, no independent durability |
| Independent transaction | An audit of an attempt must survive the main rollback | Additional connection and potential waits on the suspended transaction |
| After-commit callback | A best-effort local action should run only after success | Process failure can lose the callback |
| Transactional outbox | A committed change needs a recoverable delivery obligation | Relay, lag, ordering, deduplication and cleanup |
| XA with compatible resources | A coordinated decision across enlisted resources is required | Coordinator, recovery and operational complexity. Arbitrary HTTP endpoints cannot be enlisted this way. |

A transaction template is useful when the business method also does remote work. Fetch immutable inputs, leave the transaction, call the external system under a deadline, then use a short guarded transaction to record the result. If a remote effect must survive a crash between those steps, persist the work request and use reconciliation with a stable operation identifier.

## 7. Production considerations

### Outbox delivery has two separate commits

```text
Writer transaction        debit + insert pending event -> commit
Relay                      read pending -> send -> mark sent
Consumer transaction      insert unique event ID + apply local effect -> commit
```

An outbox closes the gap between committing business state and recording intent. It cannot force the broker and consumer to finish. If the relay dies after sending and before marking sent, the same event can arrive again. Marking first creates a loss window instead. The lab deliberately chooses the duplicate window.

A production relay can claim a bounded batch under a short lease, release the database transaction, publish and then mark delivered using the current lease token. Recover expired claims. Monitor oldest pending age, retry count and poison events. Define per-wallet sequencing if order matters. Multiple workers and retries can reorder events even with unique IDs.

The lab's callback models acceptance and lost acknowledgement. The set in the test demonstrates duplicate recognition only for the lifetime of that process. A durable consumer uses a unique key such as `(consumer_name, event_id)` and records it atomically with its local effect. For an external side effect, use the provider's idempotency facility or reconcile uncertain outcomes. Retain deduplication state for the replay horizon.

### Bound resource use

If each of N workers holds one outer connection and then requests another, a pool of N can leave every worker waiting. One additional connection can allow progress under ideal conditions with one level of nesting and no conflicting locks. It does not guarantee good throughput or eliminate a lock cycle. A suspended transaction keeps its locks. An inner transaction that references an uncommitted outer record can wait for the very caller that is waiting on it.

Measure connection acquisition, active transaction duration, lock waits, aborted transactions and relay lag. Use transaction and statement timeouts appropriate to the operation. Record a correlation ID and safe event identifiers. Avoid exposing account balances, credentials or full payloads in diagnostic logs.

### Retry safely

Retry PostgreSQL serialization failures or deadlock victims from outside the failed transaction, with a fresh read, bounded attempts and jitter. Verify the specific failure classification and operation deadline. A unique violation can indicate a replay or a real conflict. A network disconnect during commit can leave the outcome unknown. Resolve the command ID in a fresh transaction before considering another debit.

The lab's event ID protects one insert while the outbox row exists. A production command receipt should store caller scope, key, request fingerprint and outcome. Removing sent outbox rows must not silently remove the only defense against client replays.

## 8. Interview questions and answers

### 1. Where would you place a payment transaction?

On the application service operation that must preserve the balance and record delivery intent together. Repositories execute inside that scope. Keep remote publication outside it. A database transaction does not automatically include the remote receipt service, and holding a connection during network waits increases contention.

### 2. Why did a failed call leave a committed row?

Check the exception type, whether it crossed a transaction interceptor and which rollback rules applied. A checked exception can permit commit under the default rules. The database might also have committed before response serialization failed. I query durable state by command ID before retrying.

### 3. Why does catching the exception sometimes fail to save the transaction?

If an inner REQUIRED method threw through its proxy, Spring may already have marked the shared transaction rollback-only. Suppressing the exception cannot undo the decision. PostgreSQL can also enter an aborted transaction state after a statement error. Use an appropriate savepoint or separate transaction when partial recovery is actually required.

### 4. How do NESTED and REQUIRES_NEW differ when the outer work fails?

Successful nested work remains inside the outer physical transaction and rolls back with it. A successfully committed independent transaction survives. That makes independent writes suitable for recording attempts, but unsuitable for unconditionally recording that the outer work succeeded.

### 5. Does the annotation on a helper always start a new transaction?

No. In proxy mode the call must enter a transaction interceptor. A direct self-call executes on the target and can continue inside the caller's transaction. A separate bean or explicitly configured template makes the intended boundary testable.

### 6. Can a read-only method raise isolation inside an existing transaction?

A participating scope normally inherits the active transaction's characteristics. Isolation must be selected at the physical boundary. A stricter validation setting may reject conflicting declarations. Starting an independent transaction changes the snapshot and commit semantics and should be a deliberate decision.

### 7. How would you distinguish READ COMMITTED from REPEATABLE READ?

Read a value, commit a modification on a second connection, then read again through the original transaction. On PostgreSQL the first level can show the change and the second retains the earlier snapshot. Use JDBC or account for JPA's identity map so the experiment measures database isolation.

### 8. Is an after-commit listener sufficient for financial notifications?

It can prevent notifications for rolled-back transactions, but a crash can prevent publication after commit. A delivery obligation that must survive a crash belongs in durable state. If an after-commit listener itself writes to the database, give that work an appropriate new transaction. The original commit has already occurred.

### 9. Why can transaction tests pass while production fails?

A test-wide rollback can hide commit-time exceptions and after-commit behavior. A direct call to an object constructed with new bypasses Spring advice. I obtain the proxied service from the real context and inspect state after it returns or throws, using the target database dialect.

### 10. Does the outbox guarantee exactly one debit and one notification?

Atomic writes ensure the debit and event record commit together in this design. A client could still use a new identifier for the same intent. Publication may be repeated after lost acknowledgement. I distinguish command idempotency, relay delivery and consumer deduplication and test each boundary independently.

## 9. Production scenarios

### A. The checkout API returns a timeout after charging

Assume a provider accepted the request but its response was lost. Start by locating the durable operation and querying the provider with the original key. Keep the payment pending until confirmed. Retry only if the provider supports safe replay. A database rollback cannot refund an external charge. If the operation must be undone, create and track an explicit compensating refund.

### B. A new audit requirement exhausts the connection pool

Assume a single new transaction was added to each existing order transaction. Correlate active outer connections with pending inner requests, thread stacks and lock waits. Cap concurrent work and shorten the outer scope. If the audit describes only committed events, an outbox in the original transaction may remove the second acquisition. For independent attempts, separate the audit payload from uncommitted foreign keys.

### C. A report disagrees with its own detail rows

A report reads totals and line items in two statements while invoices are posted. Under READ COMMITTED each statement can be correct at a different instant. Combine the calculation in one query or run both reads in one appropriately scoped repeatable-read transaction. Avoid keeping an old snapshot open across a long download. For a large export consider materializing an immutable report first.

### D. A poison event blocks one wallet's outgoing messages

Assume strict order per wallet. Persist the failure, attempts and next retry time. Quarantine that wallet's sequence if skipping the event would corrupt downstream state. Allow unrelated wallets to proceed. Repair or compensate the event, replay with its original identity and verify the consumer's effects. Alert on age and blocked keys, including when global success rates look healthy.

## 10. Solved problems

The service and schema in section 5 plus the test suite below form four reproducible solutions.

### Problem 1 — Predict the balance after an IOException

**Input.** Each run starts at 100. Debit 10 and throw the same checked exception. One method uses defaults, the other a typed rollback rule.

**Solution.** `checkedDefault` sees the exception and reads 90 after completion. `explicitRule` sees the exception and reads 100. The rule changes completion without changing what the caller catches. Testing only the thrown class would miss the defect. With a global all-exceptions policy the first expectation must be revisited.

### Problem 2 — Pick a propagation policy from a failure matrix

**Input.** Debit 10 and attempt one audit. Compare a failure inside the audit with a later failure in the caller.

| Test | Failure site | Result at caller | Balance | Audit rows |
|---|---|---|---:|---:|
| `joinedFailure` | Inner REQUIRED | UnexpectedRollbackException | 100 | 0 |
| `savepoint` | Inner NESTED | Normal return | 90 | 0 |
| `independent` | Outer after independent commit | Cancelled | 100 | 1 |
| `selfCall` | Outer after direct helper call | Cancelled | 100 | 0 |

**Solution.** Compare the first two paths to isolate savepoint behavior. Compare the last two to isolate the proxy crossing. In both last paths a method declares REQUIRES_NEW. Only `audit.independent()` enters a second proxy. The direct helper call inherits the outer transaction. The attempt log has no foreign key to the outer write, avoiding a dependency on a transaction that cannot complete yet.

### Problem 3 — Prove the snapshot boundary

**Input.** Start at 100. Execute read, concurrent committed debit of 10, second read, then a final read after the first transaction ends.

**Solution.** `readTwice` uses a reader template and a REQUIRES_NEW writer. The two transactions overlap on separate connections. The writer joins the proxied payment method to its transaction. The first two readings are 100 and 90 for READ COMMITTED, 100 and 100 for REPEATABLE READ. The final value is 90 in both cases.

The ordering needs no sleeps. Changing the first query to a conflicting locking read could block the writer. A one-connection pool would test acquisition timeout instead of isolation.

### Problem 4 — Recover from duplicate writes and lost acknowledgement

**Input.** Submit the same event ID twice for 20. In a separate case pay the entire 100, accept the event and lose the acknowledgement.

**Solution.** In `atomicOutbox`, the second debit is provisionally accepted but the duplicate key on the event causes rollback. The balance is 80 with one pending event. The method surfaces a conflict rather than returning a stored success response. `invalidAmounts` verifies rejection of zero and insufficient funds without publishing.

In `lostAcknowledgement`, the consumer records the first delivery and throws. The relay has no success indication, so it leaves the event pending. The retry sends the identical ID and marks it sent on success. A third invocation observes no pending work. Two delivery attempts yield one distinct applied ID. This is a single-worker demonstration. A concurrent relay needs the coordination and durable deduplication described earlier.

### Complete integration tests

#### [src/test/java/handbook/ledger/LedgerTest.java](../../examples/E06-spring-transaction-management/src/test/java/handbook/ledger/LedgerTest.java)

```java
package handbook.ledger;

import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = LedgerTest.Config.class)
class LedgerTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({Ledger.class, Audit.class, Relay.class})
    static class Config {}

    @Autowired Ledger ledger;
    @Autowired Relay relay;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;

    @BeforeEach
    void seed() {
        db.execute("truncate outbox, audit_log, wallet");
        db.update("insert into wallet values (1, 100)");
    }

    private long balance() {
        return db.queryForObject("select balance from wallet where id=1", Long.class);
    }

    private long audits() {
        return db.queryForObject("select count(*) from audit_log", Long.class);
    }

    private long pending() {
        return db.queryForObject("select count(*) from outbox where not sent", Long.class);
    }

    @Test
    void checkedDefault() {
        assertThatThrownBy(ledger::checked).isInstanceOf(IOException.class);
        assertThat(balance()).isEqualTo(90);
    }

    @Test
    void explicitRule() {
        assertThatThrownBy(ledger::strict).isInstanceOf(IOException.class);
        assertThat(balance()).isEqualTo(100);
    }

    @Test
    void joinedFailure() {
        assertThatThrownBy(() -> ledger.optionalAudit(false))
                .isInstanceOf(UnexpectedRollbackException.class);
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isZero();
    }

    @Test
    void savepoint() {
        ledger.optionalAudit(true);
        assertThat(balance()).isEqualTo(90);
        assertThat(audits()).isZero();
    }

    @Test
    void independent() {
        assertThatThrownBy(() -> ledger.cancel(false)).hasMessage("cancelled");
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isOne();
    }

    @Test
    void selfCall() {
        assertThatThrownBy(() -> ledger.cancel(true)).hasMessage("cancelled");
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isZero();
    }

    @Test
    void atomicOutbox() {
        UUID id = UUID.randomUUID();
        ledger.pay(id, 20);
        assertThat(balance()).isEqualTo(80);
        assertThat(pending()).isOne();
        assertThatThrownBy(() -> ledger.pay(id, 20)).isInstanceOf(DuplicateKeyException.class);
        assertThat(balance()).isEqualTo(80);
        assertThat(pending()).isOne();
    }

    @Test
    void invalidAmounts() {
        assertThatThrownBy(() -> ledger.pay(UUID.randomUUID(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.pay(UUID.randomUUID(), 101))
                .hasMessage("debit rejected");
        assertThat(balance()).isEqualTo(100);
        assertThat(pending()).isZero();
    }

    @Test
    void lostAcknowledgement() {
        UUID id = UUID.randomUUID();
        ledger.pay(id, 100);
        var attempts = new ArrayList<UUID>();
        var applied = new HashSet<UUID>();
        assertThatThrownBy(() -> relay.deliver(id, event -> {
            attempts.add(event.id());
            applied.add(event.id());
            throw new IllegalStateException("ack lost");
        })).hasMessage("ack lost");
        assertThat(pending()).isOne();
        relay.deliver(id, event -> {
            assertThat(event).isEqualTo(new Relay.Event(id, 1, 100));
            attempts.add(event.id());
            applied.add(event.id());
        });
        relay.deliver(id, event -> fail("already marked sent"));
        assertThat(attempts).containsExactly(id, id);
        assertThat(applied).containsExactly(id);
        assertThat(pending()).isZero();
        assertThat(balance()).isZero();
    }

    private void readTwice(int level, long expectedSecond) {
        var reader = new TransactionTemplate(manager);
        reader.setIsolationLevel(level);
        var writer = new TransactionTemplate(manager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reader.executeWithoutResult(outer -> {
            assertThat(balance()).isEqualTo(100);
            writer.executeWithoutResult(inner -> ledger.pay(UUID.randomUUID(), 10));
            assertThat(balance()).isEqualTo(expectedSecond);
        });
        assertThat(balance()).isEqualTo(90);
    }

    @Test
    void readCommitted() {
        readTwice(TransactionDefinition.ISOLATION_READ_COMMITTED, 90);
    }

    @Test
    void repeatableRead() {
        readTwice(TransactionDefinition.ISOLATION_REPEATABLE_READ, 100);
    }
}
```


## 11. Quick revision

| Question | Short answer |
|---|---|
| Who commits? | The owner of the physical transaction |
| What does a caught exception prove? | Java control flow recovered. Check rollback-only state separately. |
| Which work survives outer rollback? | Independently committed work and external effects can survive |
| What protects an optional JDBC step? | A supported savepoint with failure handled outside the nested scope |
| What determines read visibility? | Database isolation, snapshot timing and any application cache |
| What survives a crash after commit? | Durable business records and outbox intent, subject to database guarantees |
| Where should a serialization retry begin? | Outside the failed transaction with a new snapshot |

**Interview takeaway.** “I label every operation with its physical transaction. I check where exceptions cross proxies, what commits independently and what evidence remains if the process stops immediately after commit.”

## 12. References

- Spring Framework documents [transaction annotations](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html), [propagation semantics](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html) and [rollback rules](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/rolling-back.html).
- [DataSourceTransactionManager 6.2](https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/jdbc/datasource/DataSourceTransactionManager.html) describes thread-associated resources and JDBC savepoints. [Transaction-bound events](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html) describes callback phases.
- [PostgreSQL 17 transaction isolation](https://www.postgresql.org/docs/17/transaction-iso.html) explains statement snapshots, repeatable reads and serialization failures.
- [Transactional outbox guidance](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html) discusses dual writes, ordering and duplicate messages.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E05 — Spring Data JPA and Hibernate](E05-spring-data-jpa-and-hibernate.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E06 generated.** Next is **E07 — Spring Security** (P0). Manual continuation uses `NEXT`.

**Verification.** Maven 3.9.9 clean verify passed all 11 tests with Temurin 25.0.5.1+2 and a disposable PostgreSQL 17 container. Tests executed real commits, rollbacks, savepoints and two-connection reads. A local callback simulated delivery and acknowledgement loss. No broker, payment provider, concurrent relay workers or distributed transaction coordinator were used.
