# I05 — Booking and reservation platform

## 1. Metadata and learning objectives

Volume I · System design · P1 · Java 25 LTS · PostgreSQL 17 range types and Testcontainers.

Review I02 payment and I04 inventory. Design time-range availability search, hold expiry, concurrent booking, confirm/payment coordination and cache behavior. Demonstrate a database-enforced overlap invariant under independent competing requests.

## 2. Executive overview

An event opens reservations for scarce rooms. The availability cache says a room is free, two clients request overlapping times, and an old hold expires while its payment callback arrives. The product needs a fast browse experience and exclusive confirmation. These paths can share an identity without sharing the same consistency guarantee.

Make search explicitly advisory and put the overlap invariant in the booking authority. Serialize the transition from held to confirmed or expired. Coordinate payment through durable operation identity and compensate an authority mismatch.

## 3. Fundamentals

| Concept | Contract |
|---|---|
| Availability | Proposed interval free according to a search snapshot |
| Hold | Exclusive claim for a bounded time on one asset and booking attempt |
| Confirmation | Durable transition satisfying current hold and payment requirements |
| Expiry | Authoritative transition after the hold deadline |
| Reassignment | A different booking attempt on a now-free interval |

Assume a bookable item can accept one customer during a given time interval, including unexpired holds. Use half-open intervals [start,end) so 12:00–14:00 and 14:00–15:00 can coexist. Define turnaround or cleaning time explicitly in the reserved interval when required. Normalize time to instants for comparison. When customers book civil dates or local opening hours, resolve timezone rules and ambiguous or skipped times at the product boundary. For hotels it may be better to store lodging nights as date ranges instead of hours.

Define service objectives for search, acceptance and stale listing behavior. A hold can block search until the owner transitions it, even if its deadline passed. This is conservatively unavailable. Reporting expired capacity as guaranteed free while the authority may reject it is misleading.

## 4. Internal mechanics

### API, data and workflow

| Operation | Input and result | Consistency |
|---|---|---|
| GET /availability | Region, product, half-open interval and filters | Bounded or labeled staleness and paged candidate list |
| POST /holds | Asset, interval, quote reference and customer-scoped attempt key | Durable hold ID, generation and expiry, or conflict |
| POST /holds/{id}/confirm | Caller authority, hold generation and payment operation | Confirm only if still eligible at the decision boundary |
| GET /bookings/{id} | Resource authorization | Durable pending, held, confirmed, expired or canceled status |

Store asset ID, zone and display attributes separately from `(hold_id, asset_id, occupancy_range, customer_id, expiry, state, generation)`. The owner also persists idempotency and outgoing state. Index availability by searchable location and parameters and maintain a query-optimized calendar view. For selected asset and interval, the authority must check and insert atomically. An exclusion constraint can prevent equal asset and overlapping range among held/confirmed rows. A unique index suffices when discrete slots are each unique and every occupied slot is reserved atomically. Variable ranges need the overlap rule.

```text
browse -> search cache + read projection -> candidate room
                   |
client -> reserve API -> DB exclusion constraint -> hold and expiry
                              |
                     payment intent -> provider event
                              |
                   conditional decision on active hold
                     |                           |
             confirmed, outbox             expired -> recover payment
```

Once the hold exists, create a payment intent with a stable hold generation and effect key. After verified provider evidence, attempt confirm under the authoritative state and deadline. Record state, payment link and outbox in a local booking transaction. A callback after expiry does not revive the hold. Resolve the charge by void or refund according to the authorized workflow. If a financial operation remains uncertain, show pending status and reconcile using its provider reference. Include the payment authority in end-to-end tests.

### Concurrency and expiry

A naive overlap query followed by insert allows two transactions to see no row, then both write. An exclusion constraint prevents the impossible committed state when every active claim uses the same database rule. PostgreSQL can reject an conflicting insert with SQLSTATE 23P01. For discrete slots a unique key on asset and slot plus transactional multi-slot claim is another approach. Row locking the asset serializes decisions even when there are no existing bookings. Locking only currently matched intervals does not necessarily lock the empty gap.

Confirmation and expiry are conditional transitions. Compare authoritative time at the intended decision point and ensure holding a database lock does not make a stale application timestamp look eligible. PostgreSQL transaction-start time is useful for some consistent computations and unsafe if your contract requires a later actual decision time. Design the precise cutoff under contention, using a short lock-then-check transaction and an appropriate database time function if required. The lab holds SELECT FOR UPDATE through the conditional update and commit. A separate statement samples [clock_timestamp()](https://www.postgresql.org/docs/17/functions-datetime.html) after the lock returns. That sample defines eligibility even if commit finishes later. A timestamp bound before waiting could admit an expired hold. A single UPDATE can also evaluate its predicate before blocking. Keep the clock under service control and reconcile by hold ID after a lost commit reply.

A sweeper claims overdue holds in bounded batches and changes state only while held. Index eligible state and expiry. After a worker outage recover old holds quickly but cap write load. Keep terminal evidence and generations so late callbacks cannot advance a new attempt. A read model cannot delete holds just because its clock says they expired.

### Search, caching and peaks

Use cached candidate sets for common filters or materialized availability by asset and calendar range. Bucket dates with consistent timezone handling. Invalidate or refresh on hold creation, expiry and cancellation. Version views or bound TTL to avoid indefinite stale results. A stale positive still terminates at the authoritative conflict path. Stale negatives can hide capacity, so recheck with a lower TTL or repair a hot region when expiration is delayed. Keep authorization and quota checks outside untrusted caches.

Assume 60,000 search queries/min at launch and 3,000 hold requests/min. That's 1,000 reads/s and 50 holds/s on average in the minute. A hot asset can receive much of the hold traffic in seconds despite balanced reads. Add waiting-room admission, per-customer quotas and bounded retries. Place assets under a stable authority. Geographic or time partitioning requires a strategy for spans crossing boundaries. Keep a range's entire conflict key in one authoritative lock or constraint domain, with an explicit migration or transfer rule. Fence the prior writer when transferring ownership.

## 5. Implementation

### Minimal temporal invariant

```text
asset room1, existing [12:00,14:00) -> [13:00,14:00) conflicts
asset room1, existing [12:00,14:00) -> [14:00,15:00) fits
asset room2, existing room1 booking -> same time fits
```

PostgreSQL btree_gist supplies GiST operator classes for equality on supported scalar types such as text. A partial exclusion constraint combines equality on room with overlap on tstzrange for held or confirmed rows. Existing overdue holds remain blocking until their conditional expiry mutation commits. The lab restricts explicit bounded nonempty intervals and injects a fixed clock only for exact boundary tests. Production also validates maximum interval, allowed booking horizon, canonical timezone and identity and assigns the deadline itself.

### Run the race and expiry tests

Use Maven on Java 25 with local Testcontainers. The test creates the extension and booking table only inside disposable PostgreSQL databases. No application service is started.

```shell
mvn -f examples/I05-booking-and-reservation-platform/pom.xml clean verify
```

Expect three tests. One races competing inserts on separate JDBC connections and also checks adjacency, unrelated rooms and empty-range rejection. The second covers exact expiry, refusal before durable expiry, reclaim and confirmed-state protection. The third observes a blocked confirmation before expiry, releases the lock after the cutoff and requires false. Only the replacement can then confirm after reclaim. The lab models no payment dispatch and assumes unique input IDs rather than implementing a full request-deduplication API.

#### [pom.xml](../../examples/I05-booking-and-reservation-platform/pom.xml)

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
    <artifactId>i05-booking</artifactId>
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

#### [src/main/java/handbook/booking/Booking.java](../../examples/I05-booking-and-reservation-platform/src/main/java/handbook/booking/Booking.java)

```java
package handbook.booking;

import java.sql.*;
import java.time.OffsetDateTime;

final class Booking {
    private final String url;
    interface DecisionClock {
        OffsetDateTime now(Connection c) throws SQLException;
    }

    private final DecisionClock clock;

    Booking(String url) {
        this(url, c -> {
            try (var s = c.createStatement(); var rows = s.executeQuery("select clock_timestamp()")) {
                rows.next();
                return rows.getObject(1, OffsetDateTime.class);
            }
        });
    }

    Booking(String url, DecisionClock clock) {
        this.url = url;
        this.clock = clock;
    }

    boolean hold(String id, String room, OffsetDateTime from, OffsetDateTime until,
                 OffsetDateTime expires) throws SQLException {
        try (var c = DriverManager.getConnection(url);
             var insert = c.prepareStatement("""
                insert into booking(id, room, stay, expires, state)
                values (?, ?, tstzrange(?, ?, '[)'), ?, 'held')
                """)) {
            insert.setString(1, id);
            insert.setString(2, room);
            insert.setObject(3, from);
            insert.setObject(4, until);
            insert.setObject(5, expires);
            return insert.executeUpdate() == 1;
        } catch (SQLException conflict) {
            if ("23P01".equals(conflict.getSQLState())) return false;
            throw conflict;
        }
    }

    boolean confirm(String id) throws SQLException {
        return change(id, "update booking set state='confirmed' where id=? and state='held' and expires>?");
    }

    boolean expire(String id) throws SQLException {
        return change(id, "update booking set state='expired' where id=? and state='held' and expires<=?");
    }

    private boolean change(String id, String sql) throws SQLException {
        try (var c = DriverManager.getConnection(url)) {
            c.setAutoCommit(false);
            try (var lock = c.prepareStatement("select id from booking where id=? for update");
                 var update = c.prepareStatement(sql)) {
                lock.setQueryTimeout(10);
                lock.setString(1, id);
                try (var rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        c.rollback();
                        return false;
                    }
                }
                update.setString(1, id);
                update.setObject(2, clock.now(c));
                boolean changed = update.executeUpdate() == 1;
                c.commit();
                return changed;
            } catch (SQLException | RuntimeException failure) {
                try {
                    c.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Fit | Trade-off |
|---|---|---|
| Unique slot rows | Fixed seat/session or time slots | Many rows for long time spans and atomic multi-slot requirements |
| GiST exclusion constraint | Flexible ranges in PostgreSQL | Database-specific design and index overhead |
| Lock asset then test overlap | Same-owner transaction with moderate contention | All intervals of one asset serialize |
| Conditional key/value update | Discrete slot or compact bitmap owner | Range spillover and write conflicts need design |
| Cache for candidate search | Read-heavy browsing | Invalidations, stale positives and stale negatives |
| Query authority directly on each browse | Tight availability accuracy at lookup | Does not guarantee success later and may overload writes |

Choose the simplest model that fits temporal semantics. A fixed ticketed event seat can use a uniqueness constraint on seat and event instead of a range index. On a scarce rare resource, queueing or a lottery may give better fairness than racing every user at once.

## 7. Production considerations

Track availability conflict rate, active hold count, sweep age, payment late-success rate, unknown outcome age, cache age and invalidation failures. Segment by asset type and sales event. Account for presigned or delegated lookups and verify ownership again at confirm. Avoid collecting personal data in search-cache keys and diagnostic logs.

Test customer and server clocks across daylight saving changes and true checkout deadlines under database contention. Test a callback racing expiry and then reclaim. State how you handle confirmation that starts before expiry but commits after the deadline. That depends on the serialized decision point, not a web server's timestamp. Include uncertain charge recovery and authorization cancellation in drills.

Review disaster recovery for double ownership of the calendar. After restore, reconcile current booking and provider records before accepting new holds. Fence old owners, recover accepted reservation identities and invalidate stale regional availability hints. Record compensation when a lost or corrupted command caused inconsistent payment state.

## 8. Interview questions and answers

1. **Why use half-open ranges?** Adjacent bookings share an endpoint without overlapping. Cleaning or setup time belongs in the reserved range if the business requires it.
2. **Can availability search be exact?** It can reflect its read snapshot, but another request can still reserve the asset before the user acts. The hold transaction makes the exclusive decision.
3. **Why isn’t checking then inserting enough?** Two transactions can both observe no row. Use locking at the resource authority, a unique slot key or an exclusion constraint.
4. **How do you reserve arbitrary time intervals?** Normalize boundaries and enforce equal resource plus overlapping interval exclusion on active states, or serialize interval checks through an asset lock.
5. **Should a booking disappear when the wall clock hits expiry?** Release eligibility must be a conditional durable decision. A delayed sweeper may block capacity conservatively.
6. **What decides between expiry and late payment?** The serialized booking transition and verified payment status. When expiry wins, a late charge needs its own recovery action.
7. **How do you cache availability without overselling?** Treat the cache as search advice. Validate against the authoritative write path and bound freshness.
8. **How do you handle a popular event launch?** Admission queues, per-customer holds and bounded retries protect the write authority. Fairness may be a product policy.
9. **How should a repeated hold request behave?** Return the stable result for the same authorized identity and inputs. A different attempt or changed range needs distinct authorization and key.
10. **What happens when the booking shard loses leadership?** Fence old writers and open new claims only after the new authority has verified committed bookings and outstanding operations.

## 9. Production scenarios

### Search shows availability but checkout receives conflicts

Measure cache age and actual hold contention by event. Update the view TTL and invalidation and clearly label proposals. Avoid turning a conflict into a blind retry against the same room. Display eligible alternatives or ask for a new selection.

### Expiry jobs stall

Overdue held rows remain exclusive, so users see reduced capacity while correctness is preserved. Restore the sweeper under bounded batching, inspect lock waits, recheck outstanding provider operations and verify age decreases. Cache invalidation should follow released state.

### Payment succeeds shortly after expiration

Retrieve provider evidence with the original operation key. If the hold already expired and another user owns the interval, do not revive it. Void or refund through an auditable separate operation. Tell the customer the booking outcome and payment remediation status.

### A calendar partition crosses a time boundary

A booking spanning Friday to Saturday crosses daily partitions. If each day independently claims its own range without coordination, one larger booking may be partially held. Assign one authority for the range conflict domain or commit all discrete required slots atomically. Test boundary crossing and rollback after a partial attempt.

## 10. Solved problems

### 1. Determine which intervals fit

Input room 1 has [12:00,14:00). A [13:00,15:00) claim conflicts because max(start times) is less than min(end times). A [14:00,15:00) claim does not. Room 2 can accept either range if it has no conflicting rows. A zero-length interval is invalid in this model. The comparison of two intervals takes O(1). A GiST exclusion index avoids a linear manual scan in normal workloads, but query cost and contention need measurement with actual range distributions.

The fixture uses two threads and independent database connections. One overlapping claim succeeds and one reports false. It verifies adjacency without relying on which thread won, and the zero-length case throws a constraint violation.

### 2. Decide at the precise expiry boundary

A hold expires at T. At T minus one second, it is eligible to confirm if payment evidence and authority are ready. At T exactly it cannot confirm under the exclusive cutoff. An expiry at T changes held to expired, and the next valid attempt can take the slot. A repeated expiry updates no row. If confirm succeeds before the boundary, later expiry cannot free the confirmed booking.

The fixed clock exercises equality. The contention test checks pg_locks and pg_blocking_pids on a disposable database, then waits for its clock to reach T. Retrying the original callback after reclaim still fails. A successful late charge needs a separate corrective operation, outside this lab.

### 3. Size launch admission and cache hits

At 1,000 searches/s, 90% safe cache hits leave 100/s against the search origin. If cache hit rate slips to 60%, origin receives 400/s. With tested origin capacity 250/s, queue growth starts at 150 searches/s in the simplified model. Cap origin concurrency, collapse same-key misses and reduce optional facets or admission. Preserve at least 50 hold requests/s of planned authority capacity and independent limits for the hottest room.

Check whether read and write paths actually share a connection pool and DB. Recalculate with hit rates per tenant and verify decline or latency behavior when the cache is unavailable. This capacity estimate is constant arithmetic per workload segment.

#### [src/test/java/handbook/booking/BookingTest.java](../../examples/I05-booking-and-reservation-platform/src/test/java/handbook/booking/BookingTest.java)

```java
package handbook.booking;

import java.sql.*;
import java.time.OffsetDateTime;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BookingTest {
    static void schema(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("create extension btree_gist");
            s.execute("""
                create table booking (
                  id text primary key,
                  room text not null,
                  stay tstzrange not null check (not isempty(stay) and not lower_inf(stay) and not upper_inf(stay)),
                  expires timestamptz not null,
                  state text not null check (state in ('held','confirmed','expired')),
                  exclude using gist (room with =, stay with &&) where (state in ('held','confirmed'))
                )
                """);
        }
    }

    final OffsetDateTime start = OffsetDateTime.parse("2030-01-02T12:00:00Z");
    final OffsetDateTime end = start.plusHours(2);
    final OffsetDateTime expiry = start.minusDays(1);

    @Test void overlappingHoldsCompeteButAdjacentOrOtherRoomFits() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-race";
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var booking = new Booking(url);
            var barrier = new CyclicBarrier(2);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var a = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS);
                    return booking.hold("A","room1",start,end,expiry); });
                var b = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS);
                    return booking.hold("B","room1",start.plusMinutes(30),end,expiry); });
                assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            }
            assertTrue(booking.hold("C","room1",end,end.plusHours(1),expiry));
            assertTrue(booking.hold("D","room2",start,end,expiry));
            assertThrows(SQLException.class, () -> booking.hold("E","room2",start,start,expiry));
        }
    }

    @Test void lockWaitCrossesExpiry() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-wait";
        try (var holder = DriverManager.getConnection(url);
             var s = holder.createStatement()) {
            schema(holder);
            var booking = new Booking(url);
            OffsetDateTime arrival;
            try (var rows = s.executeQuery("select clock_timestamp()")) {
                assertTrue(rows.next());
                arrival = rows.getObject(1, OffsetDateTime.class);
            }
            var deadline = arrival.plusSeconds(3);
            assertTrue(booking.hold("A","room1",start,end,deadline));
            holder.setAutoCommit(false);
            s.execute("select id from booking where id='A' for update");
            try (var pool = Executors.newSingleThreadExecutor()) {
                var pending = pool.submit(() -> booking.confirm("A"));
                try {
                    boolean blocked = false;
                    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                    while (true) {
                        assertTrue(System.nanoTime() < limit, "deadline observation timed out");
                        try (var rows = s.executeQuery("""
                            select clock_timestamp() >= expires, exists (
                              select from pg_locks a
                              where not a.granted and pg_backend_pid() = any(pg_blocking_pids(a.pid))
                            ) from booking where id='A'
                            """)) {
                            assertTrue(rows.next());
                            if (rows.getBoolean(1)) break;
                            blocked |= rows.getBoolean(2);
                        }
                        Thread.sleep(25);
                    }
                    assertTrue(blocked, "confirmation must wait before expiry");
                } finally {
                    holder.rollback();
                }
                assertFalse(pending.get(5, TimeUnit.SECONDS));
            }
            assertTrue(booking.expire("A"));
            assertTrue(booking.hold("B","room1",start,end,deadline.plusHours(1)));
            assertFalse(booking.confirm("A"));
            assertTrue(booking.confirm("B"));
        }
    }

    @Test void exactExpiryAndConfirmedHoldRules() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-expiry";
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var booking = new Booking(url, c -> expiry);
            var before = new Booking(url, c -> expiry.minusSeconds(1));
            var later = new Booking(url, c -> expiry.plusHours(1));
            assertTrue(booking.hold("A","room1",start,end,expiry));
            assertFalse(booking.confirm("A"));
            assertFalse(before.expire("A"));
            assertFalse(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertTrue(booking.expire("A"));
            assertFalse(booking.expire("A"));
            assertTrue(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertFalse(booking.confirm("A"));
            assertTrue(booking.confirm("B"));
            assertFalse(later.expire("B"));
            assertFalse(booking.hold("C","room1",start,end,expiry.plusHours(2)));
        }
    }
}
```



## 11. Quick revision

- Separate search availability from exclusive hold authority.
- Model time range boundaries, timezone and transition cutoff explicitly.
- Prevent overlapping commits with a durable concurrency rule.
- Apply expiry and confirmation conditionally under the same authority.
- Resolve payment after late or uncertain evidence without reviving a stale hold.
- Reserve write-path capacity during read spikes.

## 12. References

- [PostgreSQL 17 range types and exclusion constraints](https://www.postgresql.org/docs/17/rangetypes.html)
- [PostgreSQL 17 btree_gist](https://www.postgresql.org/docs/17/btree-gist.html)
- [PostgreSQL 17 transaction isolation](https://www.postgresql.org/docs/17/transaction-iso.html)
- [PostgreSQL 17 explicit locking](https://www.postgresql.org/docs/17/explicit-locking.html)
- [Stripe idempotent request example](https://docs.stripe.com/api/idempotent_requests)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I04 — E-commerce order and inventory system](I04-e-commerce-order-and-inventory-system.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I05 generated.** Next is [I06 — Modernization and technical leadership](I06-modernization-and-technical-leadership.md) (P1).

**Original verification.** Java 25 Maven clean verify passed two disposable PostgreSQL 17 tests with zero failures, errors or skips. The suite exercised overlapping concurrent inserts, adjacency, empty range, exact expiry, reclaim and confirmed-state protection. The original run used caller time.

**Remediation verification.** Java 25 clean verify passed all three PostgreSQL 17 tests with zero skips, including the lock wait. Payment and cache behavior remain design material.
