# G01 — Architecture evolution and service boundaries

## 1. Metadata and learning objectives

**Volume G · Microservices and distributed systems · P0 · Java 25 LTS**

- **Background** · D04 on architectural organization, E06 on local transactions, F03 on concurrency and F04 on ownership transfer.
- **Goals** · Compare a monolith, modular monolith, service-oriented architecture and microservices. Identify a bounded context from language and invariants. Design an incremental extraction with a safe retry and reversal path.
- **Lab** · A Java simulation moves seat inventory and its decision history through three ownership epochs. It tests retry semantics and stale routes without assuming a network can perform an atomic handoff.

[Boundaries](#3-fundamentals) · [Migration sequence](#4-internal-mechanics) · [Java lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems)

## 2. Executive overview

A travel company wants to release seat allocation more frequently than checkout. Its reservation logic currently runs inside a monolith. A proposed design exposes three services for checking availability, decrementing seats and recording a receipt. A network timeout can now separate a successful decrement from the record needed to recognize a retry.

A safer starting point is one inventory capability that owns both the remaining count and the decision for a command key. Checkout requests a reservation and handles the outcome. The capability can initially live inside a modular monolith. Move it across a network only when independent release, isolation or scaling justifies operating another service.

Interviewers are looking for the **unit of change and consistency**. Name what changes together, which guarantees must hold in one transaction, who owns the decision and what happens if a call times out after the effect commits.

## 3. Fundamentals

### Deployment boundaries and business boundaries

| Architecture | Structural idea | Advantage | Typical cost |
|---|---|---|---|
| Monolith | One main deployment unit | Simple local calls and transactions | Whole-application release and failure domain |
| Modular monolith | One deployment with enforced internal module APIs and ownership | Local transactions with explicit capability boundaries | Discipline and tooling required to prevent bypasses |
| Service-oriented architecture | Interoperable services expose business capabilities under agreed contracts | Enterprise integration and reuse across systems | Shared governance or central orchestration can slow individual changes |
| Microservices | Independently deployable services organized around capabilities | Separate release, ownership and runtime scaling where justified | Partial failure, observability, contract evolution and distributed data management |

SOA covers several styles. An enterprise service bus is a possible implementation choice. Microservices and SOA share service-oriented principles. Compare deployment independence, data authority, governance and failure boundaries rather than inferring an architecture from SOAP, REST or the number of repositories.

A modular monolith can have many teams, logical schemas and internal events. A distributed monolith can have dozens of processes that still require synchronized deployments and shared table edits. Count the coordination required for an ordinary change and the blast radius of a failure.

### Bounded contexts and language

A bounded context defines where a model and its terms have consistent meaning. Consider the same travel product across four contexts.

| Context | Meaning of reservation | Owned facts and decisions |
|---|---|---|
| Inventory | A claim on finite capacity | Available seats, hold expiry and allocation decision |
| Checkout | A step in the buyer's workflow | Cart, accepted quote, pending and completed workflow state |
| Payments | A possible reason for a charge | Authorization, capture, refund and provider reference |
| Customer communications | A reason to deliver a message | Template, recipient preferences and delivery attempts |

A booking ID can connect these models without forcing them to share the same mutable object graph. A payment authorization can expire without automatically releasing a seat. A workflow owner decides which action to take and records the outcome.

A bounded context is a modeling boundary. One context can contain multiple aggregates and modules. It may share a deployment with other contexts. Avoid turning each noun or database table into a service. A good boundary groups behaviors constrained by the same business rule and keeps most changes inside one owner.

### How to discover boundaries

1. Trace a successful command and several failures. Mark each write, read dependency and externally visible result.
2. Identify invariants. In this case, available seats cannot become negative, and replay of an accepted reservation cannot consume seats again.
3. Inspect change history. If a small policy change repeatedly modifies three proposed services, investigate the proposed split.
4. Locate existing ownership. Include stored procedures, support scripts, batch jobs and analytics consumers. A hidden writer is a migration risk.
5. Compare operating requirements. Different scaling curves, data classification, regional placement or release cadence can justify a separate runtime.
6. Prototype the interface inside the existing application. If the callers cannot work through a stable API locally, a network usually makes the coupling more expensive.

## 4. Internal mechanics

### A reservation boundary

**Requirements.** A flight has finite capacity. Callers can repeat a request after losing the response. Reusing a key with a different quantity is a conflict. The example records both acceptance and rejection for a request key. A new business attempt after a rejection uses a new key.

**Data model.** An inventory owner stores the inventory identity, capacity, remaining count and ownership epoch. Each command receipt stores the scoped key, relevant request fields or fingerprint and immutable decision. A production key would include tenant and inventory scope. The lab models a single inventory bucket.

**Contract.** A conceptual POST to `/inventories/{inventoryId}/reservations` carries a stable idempotency key and quantity. The service returns a reservation identifier and decision. Repeat the response for an equivalent replay. Reject inconsistent reuse. Provide a status lookup by a caller-authorized operation ID. A timeout means the outcome is unknown until reconciled.

```mermaid
sequenceDiagram
    participant C as Checkout
    participant R as Capability router
    participant I as Current inventory owner
    participant D as Owner database
    C->>R: reserve key K for three seats
    R->>I: command with ownership epoch
    I->>D: validate owner and look up K
    alt recorded result
        D-->>I: prior decision
    else new command
        I->>D: guarded decrement and durable receipt in one transaction
        D-->>I: committed result
    end
    I-->>C: decision
```

The router can direct requests, but the write destination must enforce ownership. A stale client can bypass a routing update by using an old connection, retry queue or cached endpoint. Validate the epoch at the storage boundary within the write protocol. An in-memory flag shared by one Java object cannot fence independent production replicas.

### Database per service

The goal is private database ownership. The implementation could be private tables with enforced permissions, separate schemas and roles, or separate database servers. A dedicated server gives stronger operational isolation but adds administration. Shared infrastructure can be a migration step if access is actually restricted.

Only Inventory writes its seat and receipt facts. A checkout UI can compose responses through an API or use a denormalized projection fed by events. Reports can read a dedicated copy. Giving other services ad hoc write access to the inventory tables reintroduces hidden dependencies. A critical decision should never depend solely on yesterday's report or a stale availability projection.

Moving a table behind a service replaces local joins, foreign keys and multi-table transactions across the boundary with new protocols. Decide what can be eventually consistent. For a payment failure after booking, a compensating release may be needed. Releasing a seat must be idempotent and must not undo another customer's later allocation.

### Strangler migration with a single writer

```text
Phase 1   Legacy callers -> internal Inventory interface -> old tables
Phase 2   Legacy callers -> router -> old owner, new reader compares a copy
Phase 3   Fence old writes -> catch up and validate data -> publish new ownership
Phase 4   All callers -> router -> new owner, old interface remains an adapter
Phase 5   Retire bypasses, legacy writes and obsolete storage after reconciliation
```

Introduce a seam around one capability and migrate incrementally. A compatibility adapter can translate a legacy concept such as a seat count into a reservation command. Keep translation at the edge instead of making the new domain model depend on the old schema.

Shadow only safe reads or side-effect-free evaluations. Compare results at equivalent versions, separating replication lag from a real semantic disagreement. Running two active charge or reservation writers for comparison creates the failure the migration is intended to avoid.

A conservative cutover can pause writes for one inventory partition, drain commands, copy final state, verify it and then activate the successor. For a large system, pre-copy data and capture deltas to shorten that pause. A request arriving while no owner is active needs bounded retry or durable admission. Acknowledgement before durable acceptance is unsafe.

### Scale and failure assumptions

If one event has exceptionally high demand, sharding by flight spreads unrelated flights but leaves that flight hot. A single owner can protect the invariant while becoming a contention point. Alternatives include a serialized command queue per flight or preallocated capacity buckets whose sum never exceeds the original inventory. Buckets can strand capacity until rebalanced. Splitting a hot counter without an allocation rule can oversell.

Consider an illustrative 500 reservation commands per second and a mean 40 ms response time. Little's Law suggests about 20 in-flight requests in a stable system. This is a concurrency estimate only. Writes to one row, lock wait, retry rate and burstiness can make the actual sustainable rate lower. Measure successful, rejected and replayed decisions separately.

## 5. Implementation

### Minimal local seam

```java
interface Inventory {
    Receipt reserve(long epoch, Command command);
}
```

The caller supplies a command and expected routing generation. A local implementation can be replaced by an adapter that serializes the same intent. Do not make a remote proxy promise the same failure behavior as a local method. Define deadlines, unknown outcomes and retry identity explicitly. G02 develops that transport contract.

### Runnable Java 25 example

Run the [complete program](../../examples/G01-architecture-evolution-and-service-boundaries/ReservationCutover.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/G01-architecture-evolution-and-service-boundaries/target examples/G01-architecture-evolution-and-service-boundaries/ReservationCutover.java
java -ea -cp examples/G01-architecture-evolution-and-service-boundaries/target ReservationCutover
```

The program models a stop-and-copy transition within one JVM. A synchronized method serializes commands and freeze operations for one owner. The snapshot copies immutable receipts. A rejected command is also recorded. The reverse migration uses the successor's current snapshot and a new epoch. No database, network, process crash or distributed election is simulated. Expect the final line `migration, retry, stale routes and reverse migration verified`.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class ReservationCutover {
    record Command(String key, int seats) {
        Command {
            if (key == null || key.isBlank() || seats <= 0) throw new IllegalArgumentException();
        }
    }

    record Receipt(int requested, boolean accepted, int remainingAtDecision) {}

    record Snapshot(int initial, int remaining, Map<String, Receipt> receipts) {
        Snapshot {
            receipts = Map.copyOf(receipts);
            if (remaining < 0 || remaining > initial) {
                throw new IllegalArgumentException("inventory mismatch");
            }
            var accepted = new HashMap<Integer, Integer>();
            for (var entry : receipts.entrySet()) {
                Receipt r = entry.getValue();
                new Command(entry.getKey(), r.requested());
                int after = r.remainingAtDecision();
                if (after < remaining || after > initial) {
                    throw new IllegalArgumentException("impossible balance");
                }
                if (r.accepted() && accepted.put(after, r.requested()) != null) {
                    throw new IllegalArgumentException("duplicate balance");
                }
            }
            // Positive reservations strictly decrease stock. Walk the chain backwards.
            int balance = remaining;
            int visited = 0;
            while (balance < initial) {
                Integer amount = accepted.get(balance);
                if (amount == null || amount > initial - balance) {
                    throw new IllegalArgumentException("broken reservation history");
                }
                balance += amount;
                visited++;
            }
            if (visited != accepted.size()) throw new IllegalArgumentException("orphan receipt");
            for (Receipt r : receipts.values()) {
                int after = r.remainingAtDecision();
                if (!r.accepted() && (r.requested() <= after
                        || (after != initial && !accepted.containsKey(after)))) {
                    throw new IllegalArgumentException("impossible rejection");
                }
            }
        }
    }

    interface Inventory {
        Receipt reserve(long epoch, Command command);
    }

    static final class Owner implements Inventory {
        private final int initial;
        private int remaining;
        private final Map<String, Receipt> receipts;
        private final long epoch;
        private boolean active = true;

        Owner(long epoch, Snapshot snapshot) {
            this.epoch = epoch;
            initial = snapshot.initial();
            remaining = snapshot.remaining();
            receipts = new HashMap<>(snapshot.receipts());
        }

        @Override
        public synchronized Receipt reserve(long expected, Command command) {
            if (!active || expected != epoch) throw new IllegalStateException("stale route");
            Receipt prior = receipts.get(command.key());
            if (prior != null) {
                if (prior.requested() != command.seats()) {
                    throw new IllegalArgumentException("key reused with changed payload");
                }
                return prior;
            }
            boolean accepted = remaining >= command.seats();
            if (accepted) remaining -= command.seats();
            var receipt = new Receipt(command.seats(), accepted, remaining);
            receipts.put(command.key(), receipt);
            return receipt;
        }

        synchronized Snapshot freeze(long expected) {
            if (!active || expected != epoch) throw new IllegalStateException("stale route");
            active = false;
            return new Snapshot(initial, remaining, receipts);
        }
    }

    record Route(long epoch, Inventory destination) {
        Receipt submit(Command command) { return destination.reserve(epoch, command); }
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("missing " + type.getSimpleName());
    }

    public static void main(String[] args) {
        if (!ReservationCutover.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var old = new Owner(1, new Snapshot(5, 5, Map.of()));
        var cached = new Route(1, old);
        var request = new Command("trip-1", 3);
        var original = cached.submit(request);
        assert original.equals(new Receipt(3, true, 2));
        var rejected = cached.submit(new Command("trip-2", 4));
        assert !rejected.accepted();

        Snapshot state = old.freeze(1);
        assert state.receipts().size() == 2;
        expect(IllegalStateException.class, () -> cached.submit(new Command("late", 1)));
        expect(IllegalArgumentException.class, () -> new Snapshot(5, 2, Map.of()));

        expect(IllegalArgumentException.class, () -> new Snapshot(1, 2,
                Map.of("x", new Receipt(-1, true, 2))));
        expect(IllegalArgumentException.class, () -> new Snapshot(1, 1,
                Map.of("x", new Receipt(0, false, 1))));
        expect(IllegalArgumentException.class, () -> new Snapshot(1, 0,
                Map.of(" ", new Receipt(1, true, 0))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 0,
                Map.of("x", new Receipt(1, true, 0), "y", new Receipt(1, true, 0))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 0,
                Map.of("x", new Receipt(2, true, 0), "y", new Receipt(2, false, 1))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 2,
                Map.of("x", new Receipt(2, false, 2))));
        new Snapshot(Integer.MAX_VALUE, 0,
                Map.of("max", new Receipt(Integer.MAX_VALUE, true, 0)));

        var replacement = new Owner(2, state);
        var current = new Route(2, replacement);
        expect(IllegalStateException.class, () -> replacement.reserve(1, request));
        assert Objects.equals(current.submit(request), original);
        assert current.submit(new Command("trip-2", 4)).equals(rejected);
        expect(IllegalArgumentException.class, () -> current.submit(new Command("trip-1", 1)));
        assert current.submit(new Command("trip-3", 2)).equals(new Receipt(2, true, 0));
        assert !current.submit(new Command("trip-4", 1)).accepted();

        // A reverse migration must include writes accepted at the replacement.
        var back = new Route(3, new Owner(3, replacement.freeze(2)));
        expect(IllegalStateException.class, () -> current.submit(request));
        assert back.submit(request).equals(original);
        assert !back.submit(new Command("trip-5", 1)).accepted();
        expect(IllegalArgumentException.class, () -> new Command("invalid", 0));
        System.out.println("migration, retry, stale routes and reverse migration verified");
    }
}
```

## 6. Alternatives and trade-offs

| Decision | Prefer when | Risk to manage |
|---|---|---|
| Keep one deployable | Small team, changing boundaries and strongly coupled invariants | Long build times and accidental coupling |
| Enforce modules first | The business model is clear enough for interfaces but runtime isolation is unnecessary | Unrestricted repository or table access can bypass the seam |
| Extract one capability | Independent releases, ownership or scaling solve a measured problem | New network and recovery costs |
| Adopt shared integration services | Several systems need a stable common contract | Central backlog and dependencies on a shared release schedule |
| Rewrite the entire application | Existing behavior is understood and an incremental transition is genuinely infeasible | Long parallel maintenance, missed edge cases and concentrated cutover risk |

Spring Modulith can help inspect dependencies, validate module boundaries and test slices of a Spring monolith. Java package visibility, explicit public APIs, build modules and dependency rules can enforce parts of the same design. No tool decides the business ownership boundary automatically.

## 7. Production considerations

### Verify independence before moving traffic

- Map all writers, readers, scheduled jobs, stored procedures and integration feeds. Use distinct roles to enforce ownership. Do not retire the old API while a batch writer can still alter migrated rows.
- Contract-test normal outcomes, duplicate requests, changed payloads, cancellations, stale epochs and authorization. Keep a compatibility window for clients upgraded at different times.
- Measure per-capability lead time, deployment coordination, error budgets and operational load. Service count is a weak measure of progress.
- Test failure after the inventory decision commits and before checkout receives the result. Recovery should query or replay the existing command. Count every external effect, including downstream notifications.
- Plan authentication and authorization for internal calls. Validate the caller's right to operate on the inventory and protect retries from disclosing another tenant's receipt.

### Prepare for a partial cutover

A migration manifest should identify the source, target, partition, epoch, copy position, validation results and activation state. A durable coordinator or an equivalent controlled procedure must make recovery after a crash unambiguous. In a partially copied state, neither an incomplete target nor an unfenced stale source may accept conflicting writes.

For reversal, determine which owner has accepted writes since cutover. Freeze that owner, transfer the latest state including negative decisions and reopen under a fresh epoch. If you cannot safely synchronize backwards, repair forward. Switching a gateway rule alone can reactivate already spent capacity.

### Observe the user journey

Carry correlation information across checkout, reservation and payment. Use stable command IDs for deduplication and separate request identifiers for individual attempts. Track unknown outcomes, inventory mismatches, replay rates, fenced requests and migration lag. Alert on business invariants even if HTTP success rates look healthy.

Keep operational responsibility explicit. A service team needs a deployment path, on-call ownership, dependency budgets, recovery procedures and a supported client contract. A small team may get a better result by reinforcing module boundaries and removing one problematic coupling.

## 8. Interview questions and answers

### 1. Is a monolith necessarily tightly coupled?

No. Deployment topology and code dependencies are separate. A modular monolith can enforce capability interfaces and private data access while retaining local calls. A group of services that share mandatory deployments and write each other's tables can be tightly coupled despite separate processes.

### 2. What is the difference between a bounded context and a microservice?

A bounded context describes where language and model rules apply. A microservice is an independently operated deployment boundary. I use context boundaries to propose service candidates and then consider consistency, scale, change rate and operational cost before deciding on deployment.

### 3. Why keep the reservation receipt with stock?

A successful decrement and the decision needed to recognize a retry must agree. If a timeout occurs after stock changes but before another service records the receipt, a retry could consume more seats. Keeping them under one owner permits one atomic database transaction.

### 4. What evidence would justify extraction?

Examples include repeated release coordination for unrelated changes, a measured scaling bottleneck specific to one capability, an unacceptable failure domain or a clear ownership requirement. I compare those benefits with the added service's deployment, monitoring and distributed consistency costs.

### 5. Does database per service require a database server per service?

No. The essential property is exclusive control of private data and schema evolution through an enforced boundary. Private schemas on one database can be an intermediate step. Physical separation also addresses resource and failure isolation but costs more to operate.

### 6. How do you replace a cross-service SQL join?

For a small synchronous view I can compose a few bounded API calls under a deadline. For a high-volume dashboard I would consider an event-fed projection with a known freshness window and rebuild path. For a write invariant I reconsider whether the boundary split the wrong data.

### 7. How do you avoid a distributed monolith?

Track synchronous call chains, shared data access and coordinated release requirements. Prefer cohesive operations over chatty field-level calls. Make contracts backward compatible, keep local decisions local and test degraded behavior when a dependency is unavailable.

### 8. What does a strangler migration protect against?

It lets the team replace a capability incrementally while preserving a working path. It limits exposure and creates opportunities to compare behavior. It does not solve conflicting writes automatically. A data ownership and reconciliation strategy is part of the migration.

### 9. Why can a rollback be harder after a successful deployment?

Once the new owner accepts writes, the old database is stale. Rolling back application code can expose unprocessed commands or old capacity. I distinguish routing rollback from data recovery and require a fresh ownership transfer or a compatible forward fix.

### 10. How would you communicate the decision to a technical lead?

I would show the current dependency graph, measured pain, proposed boundary, invariant ownership, migration steps and how to reverse them. I would also identify what stays inside the monolith and the evidence that would make us cancel the extraction.

## 9. Production scenarios

### A. A shared pricing library forces every service to release together

Separate stable value types from changing policy. If pricing owns a decision used across products, expose a versioned quote contract with validity and audit fields. If each context has different rules, preserve separate models and translate at the boundary. Avoid introducing a synchronous pricing dependency for every read without considering cached quotes and fallback behavior.

### B. A legacy job keeps allocating seats after migration

Treat this as an ownership breach. Stop conflicting admission for the affected inventory, preserve decision logs and reconcile receipts against capacity. Restrict legacy write privileges, redirect the job through the new contract and test a stale client. Reopen after resolving any oversold inventory through an explicit business procedure.

### C. A shadow comparison reports frequent price mismatches

Align the compared requests by product version, effective time and currency. Split stale-copy differences from policy differences. Feed synthetic commands through both pure decision functions without charging customers. Set a release gate based on explained differences, then deploy to a small bounded segment.

### D. A team has eight engineers and a weekly monolith release

Assume the primary complaint is unclear ownership and long tests. Start with package boundaries, dependency checks, focused module tests and an accountable owner. Measure release lead time and incidents. If one capability later needs independent scaling or a separate compliance boundary, extract it behind the established interface. The decision can change as constraints change.

## 10. Solved problems

### Problem 1 — Choose a boundary around a scarce resource

**Input.** Five seats, request trip-1 for three and trip-2 for four. The client can lose a response.

**Solution.** Place remaining inventory and command receipts behind Inventory.reserve. Compute a decision and record the accepted or rejected quantity under the same critical section. The first receipt reports acceptance and two remaining. The second reports rejection and two remaining. The program checks both outcomes and verifies that the snapshot carries two receipts.

An API composed of readAvailability and setAvailability leaves room for intervening decisions. In production, a guarded update and unique scoped command key within one transaction are needed. A process-local Java monitor alone cannot arbitrate two instances.

### Problem 2 — Move live state without double counting

**Input.** After trip-1 and trip-2, a worker retains route generation 1 while the router prepares generation 2.

**Solution.** Freeze owner 1 under the same monitor used for reservations. Copy the remaining count and immutable decision history. Check that the sum of accepted quantities plus remaining equals initial capacity. A deliberately inconsistent snapshot with only two remaining and no accepted receipts fails validation. Activate the new owner at epoch 2. The old target rejects late writes and the new target rejects epoch 1.

An aggregate alone allowed a receipt for −1 to offset two remaining seats against initial stock of one. Validate each key and positive request like a live command. With no replenishment, every acceptance reaches a unique smaller balance. Starting at the final count, add back one accepted request per step, checking available headroom before addition. Reach initial stock and consume every acceptance. A rejection must name a visited balance below its request. This proves a feasible ordering even though a map has no event order.

Copying and validating n receipts costs expected O(n) time and O(n) additional space. The sample pauses admissions for the copy. An online large-scale migration can copy most data early, then close the delta while fenced. The arithmetic invariant alone cannot detect swapping two equally sized reservations. Reconcile IDs and payloads too.

### Problem 3 — Preserve retry behavior after a lost response

**Input.** The original trip-1 caller repeats the same request after cutover. Another request reuses trip-1 with one seat.

**Solution.** The new owner returns the original receipt for the identical request and rejects the changed payload. Replaying trip-2 returns the original rejection. Trip-3 consumes the remaining two seats and trip-4 is rejected. A receipt records remainingAtDecision, which may differ from today's availability. Avoid treating an old receipt as a fresh inventory read.

Expected hash lookup is O(1) for a well-distributed key set in this in-memory model. Receipt retention grows with distinct requests. The durable implementation needs an explicit replay horizon and a policy for reuse after expiry.

### Problem 4 — Reverse after the target has changed state

**Input.** Owner 2 has zero seats left. The original frozen snapshot still had two. The team wants to return traffic to the old implementation.

**Solution.** Freeze owner 2, take its latest snapshot and install that state under generation 3. The program checks rejection of owner 2's cached route, preservation of trip-1's receipt and rejection of trip-5 because no seats remain. Restoring the original snapshot would incorrectly make two seats available again.

The example creates a fresh owner object to represent the old implementation with current state. It cannot prove distributed fencing, schema conversion or recovery after a real partial copy. Those are separate cutover tests in a deployed architecture.

## 11. Quick revision

| Question | Decision |
|---|---|
| What belongs together? | Facts changed under one invariant and decisions needed for replay |
| What can stay local? | Capabilities without a demonstrated need for runtime separation |
| Who may write a service's private tables? | Its owning capability through governed paths |
| How do we migrate? | Stable seam, copy, compare, fence, transfer and retire |
| How do we prevent stale writes? | Validate the current ownership generation where changes commit |
| How do we reverse? | Transfer the latest state under a new generation |

**Interview takeaway.** “I choose the boundary that lets the owner make its most important decision atomically. I can enforce that boundary inside a modular monolith first and extract it when independent operation provides measurable value.”

## 12. References

- Martin Fowler's [Monolith First](https://martinfowler.com/bliki/MonolithFirst.html) and [Bounded Context](https://martinfowler.com/bliki/BoundedContext.html) cover evolutionary design and domain language. Lewis and Fowler's [Microservices](https://martinfowler.com/articles/microservices.html) discusses service characteristics.
- [IBM's SOA overview](https://www.ibm.com/think/topics/soa) and [Spring Modulith fundamentals](https://docs.spring.io/spring-modulith/reference/fundamentals.html) cover service orientation and modular applications.
- [Database per service](https://microservices.io/patterns/data/database-per-service.html) and [Strangler Fig migration](https://learn.microsoft.com/en-us/azure/architecture/patterns/strangler-fig) describe data ownership and incremental replacement.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · F05 — Caching and NoSQL choices](../F-databases/F05-caching-and-nosql-choices.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G01 generated.** Next is [G02 — Service communication and API design](G02-service-communication-and-api-design.md) (P0).

**Verification.** The remediation run rejected inflated stock, zero amounts, blank keys, duplicate balances and impossible rejections, and accepted a full Integer.MAX_VALUE allocation. Temurin 25.0.5.1+2 compiled ReservationCutover with release 25, strict lint and warnings treated as errors. The assertion-enabled run verified ownership changes, rejected stale routes, receipt replay, conflicting requests and reverse migration. Distributed deployment, persistence and production capacity remain design examples.
