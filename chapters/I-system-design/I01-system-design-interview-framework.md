# I01 — System design interview framework

## 1. Metadata and learning objectives

Volume I · System design · P0 · Java 25 LTS.

Review G02 service contracts, G05 consistency, G10 SLOs and G12 capacity. Translate an open prompt into requirements and quantified assumptions, design APIs and data, follow read/write and recovery paths and communicate trade-offs. Use parcel tracking as a fictional worked design.

## 2. Executive overview

Suppose an interviewer asks for a package-tracking service. Begin by identifying senders, readers and the result each expects. A scan accepted by a warehouse should be durable. A public-facing timeline can tolerate bounded projection delay. Missing history and a displayed state moving backward call for different controls. These decisions precede a choice of databases.

In an interview, make a simple credible path visible early. Deepen it where a stated constraint forces a decision. If the interviewer changes scale or freshness, adapt the model and state which parts change.

## 3. Fundamentals

| Dimension | Useful question | Example decision |
|---|---|---|
| Functional scope | Who does what? | Carriers submit scans. Customers read status and recent timeline |
| Correctness | Which history is unacceptable? | A delivered parcel never becomes in transit in this ordinary lifecycle |
| Latency/freshness | At which boundary and percentile? | View reads target 200 ms p95 and accepted scans appear within 30 seconds at p99 under normal conditions |
| Durability | What has been acknowledged? | 202 means the scan is durably recorded |
| Security | Who may access each object and effect? | Carrier identity scoped to assigned parcels, customer authorized by account |
| Scale | Peak, average, skew and growth? | Eight million scans a day, with peak five times average |
| Recovery | Which promises survive dependencies failing? | View can serve declared stale data when allowed. Accepted scans remain recoverable |

State units, retention and failure assumptions. These targets are assumptions for the worked problem. Clarify global locations, retention obligations and whether data can cross boundaries. Define out-of-scope work such as billing or route optimization. Rank objectives when they conflict. Keep the invariant separate from the engineering mechanism so another mechanism can be judged against it.

### Estimate before fitting the architecture

Eight million scans/day are about 93/s averaged over 86,400 seconds and about 463/s at five times average. If four million customers each make three reads per day, twelve million reads/day average about 139/s. At a tenfold read spike use about 1,390/s. State whether a read is one record or a page. If 600 bytes per scan include the logical row payload, 30 days cost 144 GB decimal before indexes, compression, replication and backups. Three equal logical copies suggest 432 GB before overhead. This arithmetic guides options and needs validation with a workload model.

At 1,390 reads/s and 80 ms mean time, a stable service sees about 111 concurrent reads. A 200 ms p95 target does not imply a 200 ms mean. Use measured request mix for capacity planning. Access patterns may skew when many users check the same shipment or carrier outage triggers repeated refreshes.

## 4. Internal mechanics

### API and data contract

| Operation | Request | Response and safety |
|---|---|---|
| POST /carrier/parcels/{id}/scans | Carrier credential, event ID, source revision, occurredAt, status and bounded location fields | 202 after durable acceptance, same result for same authorized replay, conflict for reused identity with different payload |
| GET /parcels/{id} | Customer identity and optional minimum revision | Current visible state and revision, or explicit pending/unavailable when minimum cannot be met |
| GET /parcels/{id}/scans | Scoped cursor and bounded page size | Timeline with stable ordering and documented snapshot or pagination semantics |

Model each parcel as an immutable ownership scope plus status projection. Canonical scan rows are keyed by carrier and event ID, with uniqueness for parcel/source revision if the carrier contract guarantees revision identity. Preserve the payload digest for idempotent replays. Include ingestion timestamp and occurrence time. If clock skew or multiple sources are possible, define a tie-breaker and authoritative source precedence. Use a unique index on `(parcel_id, source_revision)` for chronological pagination by revision if supported. If ordering by event time, add a unique stable tie-breaker such as ingest identity. Build opaque cursors with tenant scope and range constraints.

The view has parcel ID, state, source revision and applied timestamp. The status example assumes globally comparable per-parcel source revisions and complete status snapshots. A jump from revision 2 to 4 can update status. The timeline still records accepted observations. A delta at revision 4 depending on missing revision 3 would require gap handling. Corrections and returns need explicit state transitions and separate semantics.

### Components and flow

```text
carrier -> intake API -> SQL scan + outbox commit -> 202
                               |
                             relay
                               v
                        keyed queue/log
                               |
                       projector transaction
                               |
customer -> query API -> status view and timeline index
                    |-> authorized read-floor fallback or pending
```

A small version can use one SQL database and asynchronous workers. A high-throughput version partitions log by parcel and may shard data by workload and jurisdiction, with separate query replicas or projection storage. Keep a durable outbox if accepting in SQL. The projector compares current revision and event identity atomically. It acknowledges applied progress only after a durable view mutation. A conditional read waits briefly or uses an authorized fallback within budget. Never return a stale view that violates an explicit floor.

Horizontal APIs scale if shared state and per-carrier quotas support the read/write mix. A keyed log gives per-partition order of appends, but carrier delivery order can differ from source revision. A single heavily tracked parcel may produce hot read traffic even when scans are sparse. An authorized short-lived cache of versioned view entries and coalesced refreshes can protect the read store. Do not use a globally shared cache key for private status unless scope and authorization are enforced at the correct boundary.

### Failure matrix and communication

| Failure | User-visible behavior | Recovery proof |
|---|---|---|
| Intake response lost after commit | Carrier repeats same event identity | One canonical event and stable acceptance result |
| Relay crash | Status delayed within or beyond freshness target | Resume outbox and dedupe downstream effects |
| Projection query store behind | Declared stale default or unresolved minimum request | Verify stage watermark and reconcile to stored source |
| Zone unavailable | Bounded errors and lower capacity during failover | Test eligible data, routes and remaining capacity |
| Late scan and revision conflict | History retained where valid, visible status holds | Quarantine conflict and reconcile trusted source |

Present the functional scope and invariant in the first few minutes, sketch the simplest design, then walk one write and read while marking acknowledgement and durability. Ask which deep dive matters. Narrate a trade-off with a consequence and escape hatch. When evidence is uncertain, offer a measurable experiment rather than inventing a benchmark.

## 5. Implementation

### Minimal conditional projection

```text
visible revision 2: IN_TRANSIT
receive revision 4: DELIVERED -> apply full snapshot
receive revision 1: RECEIVED -> retain visible revision 4
GET with minimum 5 -> unresolved
```

The older scan can still be valid timeline history even though it cannot change the current status. The lab models only the status view and simple cost arithmetic. It does not define carrier identity or record historic events. A production implementation uses a versioned, durable upsert and separately persists the canonical scan history.

### Runnable Java 25 example

Run the [complete program](../../examples/I01-system-design-interview-framework/TrackingProjection.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/I01-system-design-interview-framework/target examples/I01-system-design-interview-framework/TrackingProjection.java
java -ea -cp examples/I01-system-design-interview-framework/target TrackingProjection
```

Expect `projection, freshness and storage estimates passed`. The program checks independent keys, revision floors, late and duplicate events, conflicts and the 30-day storage calculation. It uses one process and sequential delivery to expose the projection contract.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class TrackingProjection {
    enum State { RECEIVED, IN_TRANSIT, DELIVERED }
    record Scan(String parcel, long revision, State state) {
        Scan {
            if (parcel.isBlank() || revision <= 0 || state == null) throw new IllegalArgumentException();
        }
    }

    static final class Projection {
        private final Map<String,Scan> current = new HashMap<>();

        void receive(Scan incoming) {
            Scan old = current.get(incoming.parcel());
            if (old != null) {
                if (incoming.revision() < old.revision()) return;
                if (incoming.revision() == old.revision()) {
                    if (!old.equals(incoming)) throw new IllegalArgumentException("revision conflict");
                    return;
                }
                if (incoming.state().compareTo(old.state()) < 0)
                    throw new IllegalArgumentException("state regression");
            }
            current.put(incoming.parcel(), incoming);
        }

        Optional<Scan> read(String parcel, long minimum) {
            if (minimum < 0) throw new IllegalArgumentException("invalid minimum revision");
            return Optional.ofNullable(current.get(parcel)).filter(scan -> scan.revision() >= minimum);
        }
    }

    static long storedBytes(long eventsPerDay, long bytesPerEvent, long days) {
        if (eventsPerDay < 0 || bytesPerEvent < 1 || days < 1) throw new IllegalArgumentException();
        return Math.multiplyExact(Math.multiplyExact(eventsPerDay, bytesPerEvent), days);
    }

    public static void main(String[] args) {
        if (!TrackingProjection.class.desiredAssertionStatus())
            throw new IllegalStateException("enable assertions");
        var projection = new Projection();
        assert projection.read("p1", 0).isEmpty();
        var transit = new Scan("p1", 2, State.IN_TRANSIT);
        var delivered = new Scan("p1", 4, State.DELIVERED);
        projection.receive(transit);
        assert projection.read("p1", 3).isEmpty();
        projection.receive(delivered);
        projection.receive(new Scan("p1", 1, State.RECEIVED));
        projection.receive(delivered);
        assert projection.read("p1", 4).orElseThrow().equals(delivered);
        for (Scan invalid : new Scan[]{new Scan("p1", 4, State.IN_TRANSIT),
                new Scan("p1", 5, State.IN_TRANSIT)}) {
            try {
                projection.receive(invalid);
                throw new AssertionError("accepted " + invalid);
            } catch (IllegalArgumentException expected) {
                assert projection.read("p1", 4).orElseThrow().equals(delivered);
            }
        }
        projection.receive(new Scan("p2", 1, State.RECEIVED));
        assert projection.read("p2", 1).orElseThrow().state() == State.RECEIVED;
        assert storedBytes(8_000_000, 600, 30) == 144_000_000_000L;
        System.out.println("projection, freshness and storage estimates passed");
    }
}
```

## 6. Alternatives and trade-offs

| Option | Fit | Trade-off |
|---|---|---|
| One relational database | Moderate scale, simple acceptance and query paths | Read load and retention compete with writes |
| Outbox plus separate view | High read amplification or search requirements | Projection, replay and explicit staleness |
| Authoritative read after write | Strong freshness for selected clients | More primary demand and possible remote latency |
| Minimum revision token | Explicit caller freshness without always hitting leader | Carry and validate tokens, handle unmet floors |
| Stable cursor | Bounded timeline traversal under writes | Requires order and snapshot policy |
| Offset pagination | Simple low-volume administration | Deep query cost and duplicates/skips when rows change |

Start with relational schema and an index that support the required queries. Add storage tiers and specialized indexing when actual traffic or retention warrants them. A fast projection cannot heal lost accepted writes, so verify the source before scaling downstream.

## 7. Production considerations

Authorize carrier submitter against parcel ownership and allowed event types. Use timestamps for diagnostics and expected freshness rather than treating them as reliable ordering beyond the protocol. Bound payload and paginate. Protect tracking identifiers and avoid leaking private recipient metadata in cache or logs. Use tenant-aware data policy and durable audit for sensitive lookups.

Measure request success, accepted scan rate, backlog age, duplicate and conflict rate, projected freshness and view lookup p95. Keep latency segmented by endpoint and version. Alert on oldest unapplied scan and allocation of retries. Slow timeline queries may need indexed bounded pages or archive cutovers. Plan a rebuild from canonical scans and test a missing version or partial archive restore.

Plan backups and region or zone isolation according to stated recovery objectives. Verify an isolated restore against acceptance evidence and account for late events delivered after promotion. Exercise old sessions with known source revisions. Load-test a single hot parcel and carrier, along with balanced synthetic traffic. Increase queue or worker capacity only after confirming the source database and downstream dependencies can sustain it.

## 8. Interview questions and answers

1. **What do you ask before choosing services?** Identify actors, critical use cases, correctness and latency/freshness, then decide what durability an acknowledgement represents.
2. **Why estimate peak and average?** Average drives several storage and data volume calculations. Peak and skew drive time-bounded capacity and potential failure.
3. **What defines success for POST /scans?** Durable acceptance under an authenticated idempotent identity. It does not imply the status projection is already updated unless promised.
4. **What if the status update is older than what the user saw?** Reject regression in the projection under the source revision contract, and use a session floor to avoid serving an older replica.
5. **How do you choose a partition key?** Use the grouping of the invariant, then measure skew and required co-location. Parcel key suits one parcel's state and timeline.
6. **Do all updates need total order?** Independent parcels need no total order. Partition appropriately and model authoritative ordering within each parcel.
7. **Why add an outbox?** It atomically binds accepted state and publication intent. Relay failures can retransmit, so consumers remain idempotent.
8. **How do you show a design can handle zone loss?** Show capacity and data placement of remaining zones and rehearse routing and safe promotion while checking acknowledged work.
9. **What can make a cache unsafe?** Cross-tenant keys, stale entries where a minimum revision is required and incorrectly shared authorization decisions.
10. **How does an interview answer improve after new constraints?** State the changed assumption, identify which component or contract becomes insufficient and revise only the affected path.

## 9. Production scenarios

### A partner sends a scan twice with different status

Compare payload digest and authenticated source. Reject the identity conflict and preserve original accepted state. Investigate whether revisions reset on partner restart. Introduce a versioned source epoch or contract repair with explicit ownership, and test old data instead of accepting a guess.

### Parcel status view is 90 seconds behind

Trace oldest outbox and queue position to the affected partition. Continue intake if durable capacity and the contract permit it. Show entry freshness and honor explicit read-floor handling. Restore consumers and verify matching revisions and backlog drain before clearing the incident.

### Tracking spikes for a popular shipment

Separate read and write saturation. Use a version-aware cache, coalesce refresh and enforce scoped tenant admission. Keep the scan-intake invariant independent of read surges. Verify the authorized cache path with a missing session and with a minimum revision.

### Orders from one carrier use incorrect event timestamps

Avoid sorting the current status by wall time alone. Check source revision and ingestion chronology, quarantine corrections where necessary and display timeline semantics consistently. Test identical timestamps and delayed updates in the pagination contract.

## 10. Solved problems

### 1. Size storage and peak ingest

Eight million daily events of 600 bytes yield 4.8 GB/day. Thirty days of logical data yield 144 GB. If a rough 40% index and overhead allowance applies before replication, one copy needs 201.6 GB for that workload. Three copies require about 604.8 GB before backups and headroom. Peak 463/s at 600 bytes is about 278 KB/s raw logical bytes. Wire protocol, metadata, redundancy and burst may raise actual throughput. Check zero input and overflow when using the executable calculation. Operations take constant arithmetic.

### 2. Pick an ordering and cursor contract

Input event time 10:04 appears on two scans for parcel P, with unique ingestion IDs 71 and 72. If ordering by event time, use composite timestamp and identity. Cursor after (10:04,71) can return (10:04,72). A cursor storing only time would skip the second. If a late scan has 10:03, forward pagination in a changing dataset may not show it unless queries use a fixed snapshot boundary or users refresh history. State the contract and choose it consistently.

Use a matching composite index and seek predicate. Retrieving a page of b records is approximately O(log n + b) under the B-tree model. Verify ties, first/last pages, concurrent arrivals, cursor tampering and unauthorized tenant access.

### 3. Choose a fresh read response

Partner accepts revision 4, then requests a query constrained to minimum 4. Projection sees 2. Try waiting briefly or query an authorized, adequately fresh source within budget. If no eligible source can respond, return a retryable unavailable or explicit pending response defined by the API. Do not promise the expected state just because intake accepted it. Without a read floor, returning 2 with metadata may be valid for the chosen eventual read contract.

Test older, matching, newer and absent projection values as in the Java model. With a well-distributed hash map a single projection lookup is expected O(1), while durable operations depend on store and index.

## 11. Quick revision

- State assumptions, actors, invariant and acknowledgement first.
- Estimate volume, peak, retention and skew with units.
- Walk one request and failure through every boundary.
- Choose labels, keys, data constraints and API outcomes that preserve the contract.
- Explain alternatives with concrete consequences.
- Verify recovery, not just the happy path.

## 12. References

- [HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110.html)
- [Google SRE Workbook on implementing SLOs](https://sre.google/workbook/implementing-slos/)
- [Kafka 3.9 design](https://kafka.apache.org/39/design/design/)
- [PostgreSQL 17 constraints](https://www.postgresql.org/docs/17/ddl-constraints.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · H05 — Production troubleshooting playbook](../H-cloud-operations/H05-production-troubleshooting-playbook.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I01 generated.** Next is **I02 — Payment service design** (P0). Manual continuation uses `NEXT`.

**Verification.** Strict Java 25 compilation and assertions passed for independent projections, monotonic state, duplicate and conflicting input, read floors and storage arithmetic. Load, recovery, API and persistence designs are analytical. No parcel service was deployed.
