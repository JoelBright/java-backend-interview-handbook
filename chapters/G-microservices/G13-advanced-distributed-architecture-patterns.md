# G13 — Advanced distributed architecture patterns

## 1. Metadata and learning objectives

Volume G · Microservices · P2 · Java 25 LTS.

Review G03 mesh and discovery, G05 consistency, G06 CDC and G08 replay. Distinguish CQRS from event sourcing, derive rebuildable materialized projections, handle change-log boundaries, and justify whether mesh or regional distribution is warranted.

## 2. Executive overview

An order dashboard must explain historical state changes and answer expensive cross-order queries. The team proposes event sourcing, a read database, CDC and a multi-region mesh. Which requirement actually needs each component?

Start with the source of truth and the required read and write guarantees. Separate models can help where workload and correctness needs differ. A stored change history can improve reconstruction. Each extra boundary introduces lag, recovery, versioning and operational ownership.

## 3. Fundamentals

| Pattern | Decision | Possible independent use |
|---|---|---|
| CQRS | Separate write commands and query models | Separate read mapping and write model on one relational database |
| Event sourcing | Store ordered domain facts as authoritative state history | Build aggregate state from its stream in a single application |
| Materialized view | Persist a derived query-friendly representation | Database-managed or application-managed view from current records |
| CDC | Read committed storage changes through a change stream | Maintain a search index from an ordinary relational table |
| Service mesh | Standardize portions of workload-to-workload transport | Identity and traffic policy in one region |
| Multi-region architecture | Place fault boundaries and access paths across regions | Active-passive failover for a conventional database |

An audit log alongside current-state rows does not automatically make the log authoritative. In event sourcing, aggregate state is the fold of a valid ordered event prefix. Commands validate business intent against that state and append facts. Snapshots accelerate rehydration. They need a known source stream revision and can be regenerated.

CQRS does not require eventual consistency if reads and writes use the same transactional store. Separate projection stores commonly introduce delay. Choose where stale results are allowed. Financial and inventory decisions should use a suitable authoritative boundary. A dashboard can include a view's source revision and observation time.

## 4. Internal mechanics

### Command and projection paths

```text
POST /orders/{id}/pay -> validate command at revision 4
                             |
                      append Paid at revision 5
                             |
              durable event stream / committed outbox
                             |
             projector -> view row and applied checkpoint
                             |
             GET /order-summary/{id} -> data at revision 5
```

Assume one lifecycle per aggregate ID and immutable accepted facts. Store stream ID, revision, event ID, type, schema version and payload. Enforce a unique stream revision and expected-version append. Persist command deduplication separately or atomically with the append, depending on the store. On optimistic conflict reread and re-evaluate the command against the new state. Blindly retrying the same proposed transition can violate a business condition.

A projection stores derived data and a progress position. A relational projection can update the row and progress in one local transaction. A search index may instead use idempotent per-document sequence checks and reconcile with a source checkpoint. A one-stream revision maps to that stream only. For several partitions track partition positions and use a documented watermark when exposing global completeness. Do not invent a total order from unrelated offsets or unordered timestamps.

A command response can carry a revision token. An immediately subsequent query can wait briefly for its projection, redirect to an authoritative read, or return explicit pending status. Authorization still applies on the query side. Views sometimes contain denormalized private information that needs stricter query permissions and retention.

### Rebuild and replay

Choose an isolated target with versioned projection logic. Take a consistent source boundary for the rebuild. Replay snapshots and subsequent facts under their documented order, track source coordinates and catch up live changes without holes. Compare counts, per-key revisions and domain totals. Switch the read alias atomically after reaching an agreed watermark and keep a tested rollback window. Coexistence of old and new versions requires both to receive needed input until the decision is final.

Code must distinguish replay of state computation from a command that triggers effects. Do not email, charge or fulfill from a rebuild. Keep projector functions deterministic with respect to event payload and known schema version. Historical facts cannot be reinterpreted casually when business rules change. Use readers that understand old formats, explicit upcasters to a canonical shape or new projection definitions with migration checks. Protect data subject rights through careful data modeling and lawful retention policies. Immutable histories need a deletion and redaction strategy before they store regulated data.

### CDC boundaries

A relational log reports committed changes with a source resume position and database-specific semantics. CDC captures storage mutations, which can differ from domain facts. A CDC projection from several tables must handle transactions, key changes, deletes and snapshots consistently. An outbox collected via CDC records purpose-built event payloads and stable identities. Monitor log retention and connector progress. Plan for connector restarts, duplicates and recovery from lost log positions. A bootstrap snapshot and live tail must meet at a verified source boundary.

### Regional and mesh design

A service mesh may provide mTLS, transport visibility, local load balancing and traffic policy. It cannot resolve which region owns a stock item or replay a missing command. Document mesh and application retry owners together. Treat the mesh control plane, trust roots and cross-region gateways as infrastructure failure domains.

For regional command ownership pick a leader per aggregate, or allocate independent rights for operations that can be merged safely. Expose local read models in each region with a published freshness policy. Failover requires eligible state, routing and fencing. Active-active ingress does not imply concurrent writes to every record. Cross-region log and projection replication need data placement, encryption and recovery controls. Favor a regional architecture until latency, regulatory requirements or disaster objectives justify the coordination cost.

## 5. Implementation

### Minimal event fold

```text
empty -> Placed(1200) at rev 1 -> PENDING, 1200
      -> Paid at rev 2         -> PAID, 1200
      -> Cancelled at rev 3    -> rejected by this order's lifecycle
```

The sample domain allows cancellation only while pending. Refunds after payment would be separate facts and rules, outside the lab.

### Executable single-stream replay

The stream protects conditional append under a monitor, validates transitions before adding facts and hands out an immutable list snapshot. The projection rejects missing revisions and reconciles identical repeats. It retains all applied facts for clear conflict detection. Production projections usually use a bounded or durable digest/identity strategy according to their replay and audit requirements.

### Runnable Java 25 example

Run the [complete program](../../examples/G13-advanced-distributed-architecture-patterns/OrderReplay.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/G13-advanced-distributed-architecture-patterns/target examples/G13-advanced-distributed-architecture-patterns/OrderReplay.java
java -ea -cp examples/G13-advanced-distributed-architecture-patterns/target OrderReplay
```

Expect `revision, duplicate, gap and replay checks passed`. The fixtures are single-process and in-memory. They verify state transitions, stale append rejection, duplicate recognition, conflicting history, gap handling and rebuild equivalence. They do not simulate a database or multi-region coordination.

```java
import java.util.ArrayList;
import java.util.List;

public final class OrderReplay {
    sealed interface Event permits Placed, Paid, Cancelled {}
    record Placed(long cents) implements Event {}
    record Paid() implements Event {}
    record Cancelled() implements Event {}
    record Entry(int revision, Event event) {}
    enum State { ABSENT, PENDING, PAID, CANCELLED }
    record View(int revision, State state, long cents) {
        static View empty() { return new View(0, State.ABSENT, 0); }

        View apply(Entry entry) {
            if (entry.revision() != revision + 1)
                throw new IllegalArgumentException("revision gap");
            return switch (entry.event()) {
                case Placed p when state == State.ABSENT && p.cents() > 0 ->
                    new View(entry.revision(), State.PENDING, p.cents());
                case Paid ignored when state == State.PENDING ->
                    new View(entry.revision(), State.PAID, cents);
                case Cancelled ignored when state == State.PENDING ->
                    new View(entry.revision(), State.CANCELLED, cents);
                default -> throw new IllegalStateException("invalid order transition");
            };
        }
    }

    static final class Stream {
        private final List<Entry> history = new ArrayList<>();
        private View state = View.empty();

        synchronized Entry append(int expectedRevision, Event event) {
            if (expectedRevision != state.revision())
                throw new IllegalStateException("concurrent revision");
            var entry = new Entry(Math.incrementExact(expectedRevision), event);
            View next = state.apply(entry);
            history.add(entry);
            state = next;
            return entry;
        }

        synchronized List<Entry> history() { return List.copyOf(history); }
    }

    static final class Projection {
        private final List<Entry> applied = new ArrayList<>();
        private View view = View.empty();

        void deliver(Entry entry) {
            if (entry.revision() < 1) throw new IllegalArgumentException("invalid revision");
            if (entry.revision() <= view.revision()) {
                if (!applied.get(entry.revision() - 1).equals(entry))
                    throw new IllegalStateException("conflicting replay");
                return;
            }
            View next = view.apply(entry);
            applied.add(entry);
            view = next;
        }
    }

    static void fails(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (RuntimeException failure) {
            if (!type.isInstance(failure)) throw failure;
        }
    }

    public static void main(String[] args) {
        if (!OrderReplay.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var source = new Stream();
        fails(IllegalStateException.class, () -> source.append(0, new Paid()));
        Entry placed = source.append(0, new Placed(1200));
        fails(IllegalStateException.class, () -> source.append(0, new Cancelled()));
        Entry paid = source.append(1, new Paid());
        fails(IllegalStateException.class, () -> source.append(2, new Cancelled()));
        assert source.history().size() == 2;

        var live = new Projection();
        fails(IllegalArgumentException.class, () -> live.deliver(paid));
        assert live.view.equals(View.empty());
        live.deliver(placed);
        live.deliver(placed);
        fails(IllegalStateException.class, () -> live.deliver(new Entry(1, new Placed(999))));
        live.deliver(paid);
        live.deliver(placed);
        var rebuild = new Projection();
        source.history().forEach(rebuild::deliver);
        assert live.view.equals(new View(2, State.PAID, 1200));
        assert rebuild.view.equals(live.view);
        System.out.println("revision, duplicate, gap and replay checks passed");
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Strong fit | Reason to avoid |
|---|---|---|
| Current-state relational CRUD | Straightforward transaction and query needs | May need a separate audit or reporting mechanism |
| CQRS over one store | Distinct command and query code with shared consistency | Can add ceremony where both models are similar |
| Separate projection store | Heavy reads, search or cross-aggregate views | Lag, two stores, replay, data access and incident ownership |
| Event sourcing | Domain needs historical reconstruction and explicit transitions | Event evolution, recovery, storage and privacy overhead |
| CDC into analytics or search | Existing database needs downstream derived views | Connector and log operations, plus schema coupling |
| Service mesh | Multiple workloads need coherent transit policy | Additional hops, tenancy, trust and control plane complexity |
| Regional single writer | Strict aggregate invariants with clear authority | Remote latency and limited writes during isolation |

Avoid adding infrastructure as a proxy for a missing requirement. A database index or snapshot reporting query can solve a slow admin screen. A single-writer modular service may satisfy durability and audit needs with an explicit audit table. A gateway and library instrumentation may be enough for a small fleet. When experiments justify more components, name their owners and recovery targets.

## 7. Production considerations

Monitor command conflict rate, append latency, projector oldest unapplied event, source log retention, snapshot duration, rebuild progress, quarantine and discrepancies between views. Distinguish a stalled checkpoint from an idle source. Sample source revision at read time where the business needs freshness visibility. Use immutable deployment versions and retain rebuild provenance including source boundary, schema mappings and checksum or verified aggregate totals.

Long replays can exceed storage, broker throughput and cache budgets. Use bounded batches and isolate replay capacity so live writes remain healthy. Test losing the projection entirely, restoring from an older snapshot, duplicate application around checkpoint, and late arrival from another aggregate. Decide what users see while the projection catches up. Cross-region capacity needs a failover envelope, separate recovery objectives and a verified fencing plan.

Schema evolution is an operational commitment. Test decades-old events if the system retains decades of data. Keep timestamps, currency and external facts needed to reconstruct decisions in the event. Store only appropriate data and access-control both the event store and derived views. Narrow CDC privileges, keep sensitive fields out of indiscriminate streams and test deletion propagation through serving, backup and recovery layers.

## 8. Interview questions and answers

1. **Can CQRS use one database?** Yes. Distinct command and read models can share a store. Placement and consistency follow the requirements.
2. **What makes a system event sourced?** Its durable event stream is authoritative and valid state can be reconstructed from an ordered prefix, with snapshots permitted as accelerators.
3. **How do you avoid lost writes between two commands?** Append with expected revision under an atomic store rule. Re-evaluate the loser against the resulting history and preserve command idempotency.
4. **Is a database row change a domain event?** It describes a storage mutation. Domain events express intended facts such as PaymentAuthorized with contract metadata and meaning.
5. **Can a projection store just the highest seen revision?** Only with a protocol guaranteeing no gaps or with complete replaceable snapshots of intended state. A delta fold generally needs contiguous progress.
6. **What happens if replay triggers an external message twice?** The replay boundary is wrong. Rebuild state with a side-effect-free projector, and send commands through a separate durable recovery protocol with idempotent effects.
7. **How do you make views immediately up to date for editors?** Carry a minimum source revision or query the authoritative state. Bound waiting and show pending or unavailable when the promise cannot be met.
8. **Does mTLS from a mesh solve tenancy?** It provides peer identity when correctly configured. Authorization still needs the operation and resource's tenant context.
9. **When is active-active useful with a single writer?** Read and ingress paths can be local while writes route to a home region. Aggregate ownership can differ between keys and move only under safe transfer.
10. **What is the largest hidden cost of event sourcing?** Maintaining the semantics and recoverability of history through format changes, projection rebuilds and compliance obligations. Demonstrate why history is required.

## 9. Production scenarios

### Search results restore but incorrectly include deleted orders

Check delete events, CDC tombstones and snapshot boundaries. A rebuild on an old snapshot may have missed tail updates. Compare keys and source revisions, reapply a verified missing segment and block stale reads for affected searches. Validate deletion with an explicit fixture spanning snapshot and tail.

### An event relay delivers revision 14 before 13

Reject or hold 14 while requesting the missing revision. Diagnose producer publication, broker partitioning, redrive and source commit position. Apply both in order once 13 is available. If the source confirms no valid 13 exists, stop and investigate the historical inconsistency. Advancing a delta projector loses state.

### A replay from a new build resends shipment emails

Stop the effect path and preserve message IDs to determine impact. Isolate the rebuild target and run side-effect-free projection code. Repair replay permissions and split notification dispatch into a distinct pipeline with durable idempotency. When rerunning, verify output counts and the absence of external sends.

### Mesh policy increases cross-region latency during failover

Compare actual affinity, gateway hops, TLS setup and application and proxy retries. Restore intended routing with capacity checks. Scale heavy local endpoints only if shared dependencies permit it. Review authority independently so transport mitigation does not create multiple writers.

## 10. Solved problems

### 1. Fold, verify and rebuild an order

Input history contains Placed(1200) at 1 and Paid at 2. Starting empty, apply 1 and obtain pending, then 2 and obtain paid. Delivery of 2 first raises a gap. Delivery of 1 again is a repeat if its payload matches. A second revision 1 with 999 is a conflict. The expected revision guard rejects another command based on 0 once revision 1 exists. Cancel after payment violates this model's state transition.

Run the supplied program to compare a freshly replayed view with the live projection. A fixed-size step takes constant time and the replay takes O(n) work for n entries. The lab retains O(n) history and applied entries. In a production projection with one durable contiguous position plus bounded verification history, late duplicate conflict detection beyond the retained horizon needs another source of evidence.

### 2. Estimate a rebuild and select a cutover

There are six million events and new inputs arrive at 1,000/s. The rebuild consumes 6,000/s while sharing no bottleneck that materially changes those estimates. Net catch-up is 5,000/s and expected completion is 1,200 seconds, or 20 minutes. If processing drops to 900/s during peak, the rebuild cannot catch up. Throttle its competing demand or add safe capacity.

Create the target under a new alias. Record a source starting boundary, track independent position per partition and compare domain totals and sample keys. After catch-up, check a bounded watermark and verify user-visible freshness. Switch reads coherently and keep the prior view current during the rollback window. Test one missing partition, corruption near the cutover and a backlog spike. Rebuild work scales with events processed, while checkpoint state scales with partitions and output storage with projected records.

### 3. Choose the smallest pattern for support search

Input is a support screen needing filters over present order status and weekly lookup by customer. No historical reconstruction is required. At modest traffic add a suitable relational index and query within the current store. At higher reporting load, add a materialized projection or CDC-fed index only if query isolation and search needs justify lag. Preserve the order service as authority for effects.

Assess acceptable lag with synthetic changes and intended peak demand. Test deletes, role-scoped visibility and fallback when the index stalls. If analytics later needs history, assess event capture from that point or a dedicated audit source. Rewriting every command into event sourcing adds migration risk without satisfying a present requirement.

## 11. Quick revision

- CQRS changes model responsibilities. Event sourcing changes authoritative storage.
- Projections need progress, idempotency, gaps and a rebuild plan.
- Replay state without triggering business effects.
- CDC movement and domain semantics are separate concerns.
- Transport policy does not determine data authority.
- Choose regional writes and failure policy per invariant.

## 12. References

- [Azure Architecture Center on CQRS](https://learn.microsoft.com/en-us/azure/architecture/patterns/cqrs)
- [Azure Architecture Center on event sourcing](https://learn.microsoft.com/en-us/azure/architecture/patterns/event-sourcing)
- [Azure Architecture Center on materialized views](https://learn.microsoft.com/en-us/azure/architecture/patterns/materialized-view)
- [Debezium PostgreSQL connector and snapshots](https://debezium.io/documentation/reference/stable/connectors/postgresql.html)
- [Istio deployment models and multi-cluster options](https://istio.io/latest/docs/ops/deployment/deployment-models/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G12 — Scaling and reliability engineering](G12-scaling-and-reliability-engineering.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G13 generated.** Next is [H01 — Docker for Java services](../H-cloud-operations/H01-docker-for-java-services.md) (P0).

**Verification.** Strict Java 25 build and assertion-enabled execution passed conditional append, invalid transitions, live ordering, duplicate and conflicting delivery, revision gap and fresh rebuild checks. The model stores no external data. CDC, service mesh and failover are designs reviewed against the cited documentation.
