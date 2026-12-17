# I04 — E-commerce order and inventory system

## 1. Metadata and learning objectives

Volume I · System design · P1 · Java 25 LTS · PostgreSQL 17 and Testcontainers.

Review G05 consistency and fencing, G06 Sagas, G12 hot partitions and I02 payment recovery. Design order, inventory and fulfillment ownership. Prove oversell prevention, account for retries and cancellation, and explain a safe path for fulfillment and reconciliation.

## 2. Executive overview

Two buyers try to purchase the last unit. Both catalog pages show it. The first checkout reserves it and then loses its payment response. The second wants a definitive answer. Correctness depends on the inventory authority and the meaning of the reservation, not the freshness of the page.

Record a hold before promising stock. Store order progress and compensation as durable transitions. Keep fulfillment from shipping twice and make timeout recovery explicit. Any fast read may be stale as long as confirmation depends on the authoritative claim.

## 3. Fundamentals

| Concept | Contract |
|---|---|
| Free inventory | Units eligible for new holds at one authority |
| Reservation | An order-owned hold with quantity, generation and deadline |
| Allocation | Held stock converted to a firm order commitment |
| Fulfillment | Physical pick, pack and ship with stable external task identities |
| Compensation | Business reversal such as release, authorization void or return |
| Projection | Read-oriented availability estimate separate from stock authority |

Assume one inventory owner per SKU/warehouse pair and immutable reservation identity per attempt. Use explicit oversell policy. Back-order is distinct from confirmed in-stock fulfillment. Decide whether an order can split across warehouses, whether payment comes before allocation and what stock guarantees apply before payment. In the worked design, incoming on-hand inventory is reconciled by warehouse and a checkout can fail or accept partial fulfillment only with explicit user policy.

If cumulative accepted stock units are S, then free + held + allocated + consumed equals S within the simplified ledger without reclassification, adjusting for transfers, returns and replenishment as recorded. Some real systems track on-hand separately from consumed/fulfilled stock. The important rule is that reservations change only under recognized conditional transitions and cannot drive free units below zero.

## 4. Internal mechanics

### API, data and component path

| API | Role | Result |
|---|---|---|
| POST /orders | Accept cart, authoritative quote, address reference and idempotency key | Stable operation ID with pending state |
| GET /orders/{id} | Authorized customer status | Hold, payment, fulfillment and cancellation progress |
| POST /orders/{id}/cancel | Scoped cancellation commitment | Pending compensation, accepted cancellation or conflict |
| Internal reserve and release commands | Target exact reservation generation and warehouse allocation | Durable held, declined or released result |

Order stores immutable line snapshots with price/currency, Saga state and expected revision. Inventory stores SKU, warehouse, free count and claims with quantity and deadline. Fulfillment stores allocation references, warehouse work ID and carrier tracking records. Each store has a clear owner. A unique key on request identity binds merchant/customer and order intent. Commands use separate immutable effect keys and a scoped envelope.

```text
accept order -> durable Saga -> Reserve (inventory)
                         <----- Held or Declined
                    -> authorize/capture (payment)
                         <----- success / declined / unresolved
                    -> allocate -> fulfill -> ship
                    -> on failure release or void/refund under state rules
```

Accept order and outbox together. Inventory performs a short local mutation, writes the claim and records result intent in the same transaction. A conditional update such as `UPDATE stock SET free=free-:qty WHERE sku=:sku AND free>=:qty` is atomic under the inventory database's concurrency semantics. Check affected rows. A read then unconditional update can oversell. In PostgreSQL READ COMMITTED, a concurrent updater examines the current row once the earlier update finishes and re-evaluates its predicate. Multi-line same-database requests can lock resources in stable order and commit all-or-none. When shards differ, use individual reservations and compensate incomplete allocations. Do not expose success until required lines are secured.

Order logic persists step and next command atomically. On payment timeout keep unresolved and check the provider. If a hold expires before delayed authorization resolves, transition at inventory under expected state/version and release only still-held stock. If payment later succeeds, void or refund under a bounded business recovery policy. Choose retry order identities carefully. Expiry or release before reserve can require a durable terminal marker against that generation, as in G06.

### Fulfillment and scaling

Inventory converts hold to allocated under a version check and records warehouse identity. A handoff cannot authorize a carrier pickup twice. Fulfillment stores stable pick, label and ship IDs. Provider status updates may arrive late. Cancel depends on irreversible milestones. Cancel before allocation can release stock. After shipping, start a return workflow rather than updating free stock automatically. Confirm receipt and quality before restocking.

At 1,200 orders/s peak and three lines per order, consider 3,600 reservation writes/s before retries, plus state and outbox updates. Most SKUs can partition by warehouse and product. A popular SKU remains a serialization hotspot. Keep its stock update transaction short, isolate capacity, queue fair admissions or preallocate bounded rights by location. Ensure rights transfers preserve the global stock limit. A projection can give product pages a rapid availability hint while reserving stays authoritative.

For recovery reconcile orphaned holds, unknown payments, missing fulfillment and late events across owner boundaries. Measure oldest pending steps, duplicate commands, release failure, expiry cadence, lock wait and prevented oversell conditions. Keep archived rights and reservation identity over expected replay horizons. Authenticate warehouse and fulfillment integrations and restrict access to address and order metadata.

## 5. Implementation

### Minimal concurrent invariant

```text
free=1
A reserves with guarded decrement -> one attempt can succeed
B concurrently reserves the same SKU -> other sees no free stock
release the winner while held -> free=1
release the same reservation again -> no change
```

Use a claim keyed by an attempt ID. Replaying that ID returns its persisted current state. Denied attempts do not automatically become approved if stock changes. A new authorized attempt uses a new key. The SQL statement for release uses a data-modifying CTE so stock increases only for a row that moved from held to released in that statement. Fulfillment consumes the hold and makes release ineligible.

### Executable PostgreSQL race

Run on Java 25 and a local Testcontainers-compatible Docker context from the repository root. The fixture keeps its disposable database alive while independent JDBC connections execute the competing operations. Each reservation commits its claim and stock decision together. This lab models one unit per reservation and omits order, outbox and warehouse records, whose boundaries are described above.

```shell
mvn -f examples/I04-e-commerce-order-and-inventory-system/pom.xml clean verify
```

Expect two tests. The race verifies the final outcomes, not a prescribed winning thread. The second test shows a fulfilled claim cannot be credited back by replaying a release.

#### [pom.xml](../../examples/I04-e-commerce-order-and-inventory-system/pom.xml)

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
    <artifactId>i04-reservations</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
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

#### [src/main/java/handbook/stock/Inventory.java](../../examples/I04-e-commerce-order-and-inventory-system/src/main/java/handbook/stock/Inventory.java)

```java
package handbook.stock;

import java.sql.*;

final class Inventory {
    private final String url;
    Inventory(String url) { this.url = url; }

    private Connection connection() throws SQLException { return DriverManager.getConnection(url); }

    String reserve(String id, String sku) throws SQLException {
        try (var c = connection()) {
            c.setAutoCommit(false);
            try {
                int inserted = update(c, "insert into claim values (?,?, 'creating') on conflict (id) do nothing",
                    id, sku);
                if (inserted == 0) {
                    try (var query = c.prepareStatement("select sku,state from claim where id=?")) {
                        query.setString(1, id);
                        try (var row = query.executeQuery()) {
                            if (!row.next() || !sku.equals(row.getString(1)))
                                throw new IllegalArgumentException("conflicting reservation identity");
                            String state = row.getString(2);
                            c.commit();
                            return state;
                        }
                    }
                }
                int changed = update(c, "update sku_stock set free=free-1 where sku=? and free>0", sku);
                String state = changed == 1 ? "held" : "declined";
                update(c, "update claim set state=? where id=?", state, id);
                c.commit();
                return state;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    boolean release(String id) throws SQLException {
        try (var c = connection()) {
            try (var update = c.prepareStatement("""
                with released as (
                  update claim set state='released' where id=? and state='held' returning sku
                )
                update sku_stock set free=free+1 from released where sku_stock.sku=released.sku
                """)) {
                update.setString(1, id);
                return update.executeUpdate() == 1;
            }
        }
    }

    boolean fulfill(String id) throws SQLException {
        try (var c = connection()) {
            return update(c, "update claim set state='fulfilled' where id=? and state='held'", id) == 1;
        }
    }

    private static int update(Connection c, String sql, String... parameters) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setString(i + 1, parameters[i]);
            return statement.executeUpdate();
        }
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Strength | Trade-off |
|---|---|---|
| Guarded SQL update | Simple atomic stock decrement | Hot rows serialize and cross-shard carts need coordination |
| Pessimistic lock for several lines | Can decide all-or-none within one database | Lock ordering and prolonged contention |
| Versioned optimistic write | Low contention path with explicit conflicts | High retry pressure on a hot key |
| Warehouse-specific rights | Local stock authority and isolation | Rights can be stranded and require safe transfers |
| Reservation before payment | Protects inventory while payment runs | Slow provider or abandoned carts hold scarce stock |
| Payment authorization before reserve | Avoids holding stock before capability checks | Failed stock may require voiding an authorization |
| Back-order | Satisfies demand when future stock is expected | Must communicate delay and avoid in-stock promises |

Prefer reversible holds and explicit acceptance according to customer expectations. When the inventory system is one database and one owning team, do not split a simple atomic invariant across services without a clear reason.

## 7. Production considerations

Keep reservations short enough to limit abandonment but long enough for legitimate customer flows. Base expiry on authoritative state and deadlines rather than timers alone. Run idempotent sweepers that resolve expired claims with bounded scans. Race confirmation, expiry and release under version checks. Monitor expired holds with unresolved payment. A rollback of order code should still interpret generations and outbox messages produced by the candidate.

Define partition assignment by resource owner, not simply client geography. On promotion fence the old writer and verify the committed claim prefix. For a hot warehouse, measure lock wait and release throughput before adding API replicas. Keep queue admission and provider concurrency bounded. Limit abuse from repeated abandoned reservations by rate and eligibility.

Build reconciliation views for free-stock discrepancy, held units past expiry and allocated/fulfilled mismatches. Compare captured orders with allocation and warehouse records. Audit manual stock adjustments and use an event or ledger entry rather than a naked overwrite. Ensure reference checks apply to refund, status lookup and warehouse tasks.

## 8. Interview questions and answers

1. **Why is the page allowed to show stale stock?** The read projection is informational. The reservation transaction makes the exclusive decision and can decline.
2. **How do two buyers avoid overselling one unit?** Both use the same inventory authority. A conditional decrement guards free stock under atomic transaction semantics.
3. **Why store declined claims?** Replay returns the same outcome for the same attempt. A deliberate later retry uses a new business identity.
4. **Should the Saga release stock upon payment timeout?** Timeout alone leaves payment unresolved. Combine claim expiry and provider reconciliation under a defined policy.
5. **What if reserve arrives after cancel?** Enforce the generation's terminal state at inventory or retain a cancellation marker. A stale reserve must not create a new hold.
6. **When is locking several SKUs appropriate?** When one database owns them and all-or-none reservation is required. Acquire locks in stable order and keep the transaction short.
7. **How do you prevent duplicate shipment?** Use an authorized allocation state and stable warehouse/carrier operation IDs. Resolve uncertain provider effects before sending another operation.
8. **How would you handle a warehouse lost during failover?** Stop accepting against unverified stock, recover or switch rights under fencing and verify remaining inventory and accepted reservations.
9. **Why does a stock Saga need compensation after financial failure?** Inventory committed its own hold. A rolled-back caller cannot undo it remotely.
10. **Can a refund be issued by incrementing inventory?** Refund and physical return are separate effects with independent evidence and ownership.

## 9. Production scenarios

### A sale permanently reserves inventory that never ships

Inspect expired hold age, allocation transition failures and worker lag. Compare order, payment and warehouse references. Release only claims validly still held under the correct generation. For ambiguous payments reconcile before making financial decisions. Reprocess fulfillment using existing operation references.

### A buyer cancels as the warehouse scans a pick

Use a state transition at the owner of the fulfillment decision. If cancellation wins before allocation or irreversible handoff, compensate the hold/payment. If the order has shipped, offer the applicable return path and avoid crediting free stock prematurely. Retain both operation timestamps and validated state outcomes.

### One SKU saturates all order paths

Measure lock wait per SKU/warehouse and isolate high-demand admission. Keep the update statement small and remove remote work from the transaction. Test a fair queue or divide rights into independent pools under applicable business rules. Adding unrelated worker capacity alone does not remove a hot row limit.

### A new producer repeats reservation commands with changed quantities

Compare generation, payload binding and source identity. Quarantine conflicts and preserve the initial accepted quantity. If the customer changed the cart, make release and new reservation explicit operations under a supported transition. Repair source versioning and test both events arriving in reverse order.

## 10. Solved problems

### 1. Prove one success with last stock

Input free P = 1. Transactions A and B insert separate claim IDs and try the same conditional decrement. One updater changes free to 0 while holding the relevant row lock. When it commits, the other re-evaluates the condition and changes zero rows. The winner's claim is held and the other is declined. If the first rolls back, the other can instead win. Both outcomes preserve free ≥ 0.

The runnable integration fixture starts independent connections from concurrent tasks, asserts exactly one held, and verifies free stock. It also verifies the winner can replay without another decrement and a changed SKU is rejected. With a stock index the point lookup is O(log n) over n SKUs excluding lock wait. A hot key can make wait the dominant cost.

### 2. Determine release and fulfillment race behavior

Assume one held claim. Release uses a transition predicate held -> released and increments free based on the returned row. Fulfillment uses held -> fulfilled. The owner uses conditional updates so only one branch can win for that claim. If fulfillment wins, release affects zero and free is unchanged. If release wins, fulfillment affects zero and free returns to one. A duplicate release never sees held after the first committed release.

Test both state orders and unknown claim. The fixture tests completed fulfillment and repeated compensation separately. A separate stress extension could race these transitions directly under the same database, which belongs in the independent audit backlog. Preserve outbox records in the same local transaction in the full design.

### 3. Choose action for multi-warehouse partial hold

Order needs two units of P and one of Q. Warehouse A holds P, warehouse B declines Q. Without a partial-order agreement, keep the customer order pending until held resources unwind or an authorized alternate allocation is secured. On timeout send release to A with the original generation. When A confirms, mark the order declined. If user policy allows partial fulfillment, confirm only the agreed subset, recompute the quote and authorize the corresponding total before confirming.

Test the second warehouse recovering late, release before reserve, one duplicated compensated line and a lost payment response. Store per-line state and cost proportional to line count. A single global transaction across warehouses may reduce visible intermediate states and increase coordination and availability cost.

#### [src/test/java/handbook/stock/InventoryTest.java](../../examples/I04-e-commerce-order-and-inventory-system/src/test/java/handbook/stock/InventoryTest.java)

```java
package handbook.stock;

import java.sql.*;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InventoryTest {
    String isolatedUrl(String database) {
        return "jdbc:tc:postgresql:17-bookworm:///" + database;
    }

    void schema(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("create table sku_stock(sku text primary key, free integer not null check (free>=0))");
            s.execute("create table claim(id text primary key, sku text not null references sku_stock, state text not null)");
            s.execute("insert into sku_stock values ('P',1),('Q',1)");
        }
    }

    int free(Connection c) throws SQLException {
        try (var s = c.createStatement(); var rows = s.executeQuery("select free from sku_stock where sku='P'")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    @Test void competingClaimsAndIdempotentCompensation() throws Exception {
        String url = isolatedUrl("race");
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var store = new Inventory(url);
            var start = new CyclicBarrier(2);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var first = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return store.reserve("A","P"); });
                var second = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return store.reserve("B","P"); });
                String a = first.get(10, TimeUnit.SECONDS);
                String b = second.get(10, TimeUnit.SECONDS);
                assertEquals(Set.of("held","declined"), Set.of(a,b));
                String winner = a.equals("held") ? "A" : "B";
                String loser = a.equals("held") ? "B" : "A";
                assertEquals(0, free(keeper));
                assertEquals("held", store.reserve(winner,"P"));
                assertThrows(IllegalArgumentException.class, () -> store.reserve(winner,"Q"));
                assertFalse(store.release(loser));
                assertTrue(store.release(winner));
                assertFalse(store.release(winner));
                assertEquals(1, free(keeper));
                assertEquals("declined", store.reserve(loser,"P"));
                assertEquals("held", store.reserve("new-attempt","P"));
            }
        }
    }

    @Test void fulfilledReservationCannotBeReleased() throws Exception {
        String url = isolatedUrl("fulfill");
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var store = new Inventory(url);
            assertEquals("held", store.reserve("M","P"));
            assertTrue(store.fulfill("M"));
            assertFalse(store.fulfill("M"));
            assertFalse(store.release("M"));
            assertEquals(0, free(keeper));
        }
    }
}
```



## 11. Quick revision

- Keep inventory authority and availability hints separate.
- Conditional writes protect free stock and claim state.
- Persist reservation generation and effect identity.
- Expiry, cancellation and fulfillment are competing transitions.
- Treat payment uncertainty independently of inventory release.
- Model hotspot limits and reconcile orphaned claims.

## 12. References

- [Saga pattern](https://microservices.io/patterns/data/saga.html)
- [Transactional outbox pattern](https://microservices.io/patterns/data/transactional-outbox.html)
- [PostgreSQL 17 transaction isolation and update behavior](https://www.postgresql.org/docs/17/transaction-iso.html)
- [PostgreSQL 17 explicit locking](https://www.postgresql.org/docs/17/explicit-locking.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I03 — Notification platform design](I03-notification-platform-design.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I04 generated.** Next is [I05 — Booking and reservation platform](I05-booking-and-reservation-platform.md) (P1).

**Verification.** Maven clean verify on Java 25 passed two PostgreSQL 17 Testcontainers tests with zero failures, errors or skips. Tested independent competing claims, exact-one hold, duplicate replay, key conflict, repeated release and consumed-hold protection. Cross-warehouse Saga, provider calls and physical fulfillment are illustrative.
