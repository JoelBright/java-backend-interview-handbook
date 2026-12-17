# G05 — Distributed data and consistency

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · PostgreSQL 17 replication terminology.

Prerequisites include transaction isolation, indexes, G02 communication failures and G04 deadlines. The Java exercise needs only the JDK.

By the end you should be able to identify a consistency violation from a history, distinguish availability during a partition from normal latency, explain replication acknowledgement points, design a read-your-writes API and protect a resource against a paused lease holder.

## 2. Executive overview

A merchant changes a price from 900 to 950 cents. Save succeeds. The editing screen reloads with 900. Meanwhile another merchant submits 980. What must the first merchant see? What price should a shopper pay?

The answer depends on the operation. Editing requires at least the saved revision, along with a way to detect conflicting edits. Search may allow recently superseded values. Checkout needs an enforceable price agreement at a specified decision point. Copying data closer to readers helps latency and availability, but introduces multiple possible answers during propagation and failure.

Interviewers often ask for a database choice before revealing the failure model. Start by specifying an observable history the business would reject. Identify which components must communicate to prevent that history and what happens when they cannot.

## 3. Fundamentals

### Consistency is a contract on observations

A history records operation invocation, response, arguments and results. If A returns before B begins, A precedes B in real time. Overlapping calls can be ordered either way when the result permits. Wall-clock log lines from unsynchronized hosts are weak evidence. A client receiving a response before initiating the next request establishes a useful causal edge.

| Contract | Required behavior | Example of remaining freedom |
|---|---|---|
| Linearizability | Each operation appears to take effect at a point between invocation and response in a legal sequential history | A read overlapping a write may see the old value |
| Sequential consistency | One legal order respects each participant's program order | Real-time order across independent clients need not hold |
| Causal consistency | Observers respect dependencies such as a reply following its parent | Concurrent independent writes may be observed in different orders |
| Read-your-writes | A session sees its acknowledged effects or a state that supersedes them | Another client's later write may still be missing |
| Monotonic reads | Within the relevant session and history, a later read cannot regress | A session can stay stale |
| Eventual consistency | Under the stated recovery and propagation assumptions, replicas converge after updates cease | No particular convergence deadline follows |
| Bounded staleness | Reads are within a specified time or version distance | A replica unable to prove the bound must wait, redirect or reject |

These guarantees have different scopes. Session guarantees require a session definition across reconnects, browsers and devices. Serializability asks if committed transactions admit a serial explanation. Strict serializability also preserves real-time precedence. Linearizable reads and writes on individual objects do not make an arbitrary sequence of them one atomic transaction. Checking balance and debiting separately still permits races.

### CAP during a partition

Imagine two live replicas L and R, initially zero, separated by an indefinitely delayed link. A client writes 1 at L. To remain available under the model, L must eventually complete the valid write. After it returns, an independent client reads at R. R's local state is indistinguishable from an execution in which the write never happened. Returning zero violates linearizability in the first execution. Guessing 1 breaks the other. Waiting forever sacrifices availability. Refusing the valid operation also gives up the required service.

CAP's consistency property here is atomic single-copy behavior. Availability requires eventual valid responses at nonfailed nodes, with no fixed millisecond SLA. A system that rejects minority-side writes can have excellent measured uptime and still give up CAP availability for those operations. Partition tolerance describes the network failures admitted by the model. Choosing two letters for an entire product obscures differences between APIs, configurations and failure paths.

### PACELC when the network is healthy

PACELC adds a second question. During a partition, which operations trade availability for consistency? Else, with functioning links, how much coordination latency will the service accept for stronger consistency? A distant synchronous replica adds a network round trip on a serial commit path. Returning after local persistence reduces that path but can expose stale remote reads or lose recent writes during failover. Read placement, leader location, batching and parallel replication change the actual costs. No theorem sets a universal latency penalty for every operation.

## 4. Internal mechanics

### Follow a committed change

Conceptual single-leader path for one price key with ordered, non-reused revisions follows.

```text
editor -> price leader -> append durable log -> acknowledge version 17
                |                |
                |                +-> follower receives -> flushes -> applies
                |                                           |
editor -> read router (minimum 17) --------------------> visible 16
                |                                           |
                +-> eligible leader or wait for 17 <---------+
```

A leader assigns an order, enforces an expected revision and commits the row with its new revision. In asynchronous replication the response may precede follower receipt. Distinguish receipt in memory, persistence across a process or host crash and replay visible to a new read snapshot. PostgreSQL streaming replication is asynchronous by default. With synchronous standbys configured, synchronous_commit settings such as remote_write, on and remote_apply distinguish operating-system write, durable flush and replay on the required synchronous standbys. Check actual standby selection. A different asynchronous standby can still lag. A transaction that already holds an older snapshot may require a fresh snapshot.

Failover needs an authority to select an eligible new leader and fence the old writer. Promoting any reachable copy can lose acknowledged updates or create two conflicting histories. A safe election protocol and committed-prefix rules matter even when data is replicated to many nodes. A follower can have received an entry that is unsafe to expose. Reading from a former leader after leadership changes is equally dangerous. A linearizable leader read needs evidence of current authority and sufficiently applied committed state.

### Session routing and conflicts

For a single product, store `(tenant, market, sku, currency, cents, revision)`. The editor sends `PUT /prices/S42` with the previously read strong ETag as `If-Match`. Authenticate the tenant and market. Atomically compare the revision and write a successor. Return a new ETag and a scoped read token. A failed precondition yields 412 and a merge or refresh flow. A lost success response followed by a failed precondition needs a result lookup if the client must know who wrote the revision.

A later `GET /prices/S42` carries a minimum revision using an application-defined token. This differs from a conditional GET for cache validation. Authenticate or validate token scope and expiry. Attempt a snapshot satisfying the minimum, wait briefly if useful, then consult an eligible authority within the deadline. If the contract cannot be met return an explicit unavailable result, for example 503. Never let a CDN answer a constrained read from an arbitrary older representation.

Update the session floor to the maximum revision **observed** to add monotonic reads. Tracking only acknowledged writes permits regression after reading someone else's newer revision. A scalar floor works here because there is one ordered history for this key. Independent shards need scoped positions or causal metadata. After a restore or divergent promotion, a higher number alone may refer to a history missing the acknowledged write. Require proven ancestry, reject invalid epochs and reconcile any lost writes.

### Multiple writers and convergence

A leaderless design can accept writes at different replicas and reconcile later. Version vectors record causal progress by writer. Compare coordinates componentwise. If neither vector dominates, the versions are concurrent and need a merge or arbitration rule. Physical last-write-wins can lose an update because of skew. An observed-remove set or a counter with mergeable per-replica contributions can converge under appropriate rules. A bank balance invariant needs more than a deterministic winner. Allocate bounded spending rights in advance or coordinate the decision.

Use durable retries, repair of divergent ranges and read repair where appropriate. Convergence requires updates or equivalent state eventually reaching replicas and a consistent resolution rule. Tombstones prevent older copies from resurrecting a deleted record. Purging them before a disconnected replica is repaired can undo deletion.

### Leases and fencing

```text
worker A obtains 41 ---- pauses beyond lease ---------------- write 41
worker B                       obtains 42 -> write 42            |
resource                                     accepts 42 -> rejects 41
```

A lease bounds ownership in the coordinator's view. A paused process, stalled kernel or delayed packet can outlive it. Checking time immediately before sending cannot cover the gap after the check. Issue strictly increasing ownership tokens per resource from an authority that survives failover. Store the highest accepted token at the protected resource and compare it atomically with each effect. All writers must use this path. A UUID identifies an owner for conditional release but cannot order grants.

A fence rejects older tokens once a newer one has reached the resource. It cannot reject a still-unseen supersession by magic. If expiration itself must invalidate all effects immediately, integrate the authority into the decision or install a new barrier at the resource as part of acquisition. For multiple ordered actions per owner add a sequence and operation IDs. An email provider ignoring fences cannot unsend a message.

## 5. Implementation

### Minimal read rule

```text
visible version = 16, minimum = 17 -> no eligible result
visible version = 17, minimum = 17 -> return payload from that same snapshot
visible version = 18, minimum = 17 -> return newer payload on the same history
```

A separate check followed by a second arbitrary replica read is unsafe. Tie eligibility and payload to one snapshot. Avoid using a missing key as evidence of freshness when a create or delete may still be in transit.

### Pricing snapshots and report publication

The first part of the model uses complete snapshots. Installing revision 2 before 1 is safe because 2 contains the whole state. A delta stream would need gap detection and replay. The second part represents a report store allowing one immutable replacement per grant and exact replay of that replacement. The synchronized method models a single atomic compare-and-update in one JVM. In production persist the fence with the replacement in a conditional update.

### Runnable Java 25 example

Run the [complete program](../../examples/G05-distributed-data-and-consistency/ReplicaModel.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/G05-distributed-data-and-consistency/target examples/G05-distributed-data-and-consistency/ReplicaModel.java
java -ea -cp examples/G05-distributed-data-and-consistency/target ReplicaModel
```

Expected output is `session floor, convergence and fencing passed`. A single thread scripts replica delivery and leader reachability. The local resource models the storage decision. There is no real coordinator, lease clock, distributed consensus or durability.

```java
import java.util.Optional;

public final class ReplicaModel {
    record Price(long version, int cents) {
        Price {
            if (version < 0 || cents < 0) throw new IllegalArgumentException();
        }
    }

    static final class Replica {
        private Price current = new Price(0, 900);

        void install(Price snapshot) {
            if (snapshot.version() == current.version() && !snapshot.equals(current))
                throw new IllegalStateException("conflicting snapshot");
            if (snapshot.version() > current.version()) current = snapshot;
        }

        Optional<Price> read(long minimum) {
            if (minimum < 0) throw new IllegalArgumentException();
            return current.version() >= minimum ? Optional.of(current) : Optional.empty();
        }
    }

    static Optional<Price> route(Replica local, Optional<Replica> leader, long minimum) {
        return local.read(minimum).or(() -> leader.flatMap(r -> r.read(minimum)));
    }

    // One complete replacement per token. Equality allows identical replay only.
    static final class Resource {
        private long fence;
        private String report;

        synchronized boolean publish(long token, String replacement) {
            if (token <= 0 || replacement == null) throw new IllegalArgumentException();
            if (token == fence) return replacement.equals(report);
            if (token < fence) return false;
            fence = token;
            report = replacement;
            return true;
        }
    }

    static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (RuntimeException e) {
            if (!type.isInstance(e)) throw e;
        }
    }

    public static void main(String[] args) {
        if (!ReplicaModel.class.desiredAssertionStatus())
            throw new IllegalStateException("use -ea");
        Replica primary = new Replica();
        Replica follower = new Replica();
        Price v1 = new Price(1, 950);
        Price v2 = new Price(2, 980);
        primary.install(v1);
        assert follower.read(0).orElseThrow().cents() == 900;
        assert route(follower, Optional.of(primary), 1).orElseThrow().equals(v1);
        assert route(follower, Optional.empty(), 1).isEmpty();
        primary.install(v2);
        follower.install(v1);
        assert route(follower, Optional.of(primary), 1).orElseThrow().equals(v1);
        assert route(follower, Optional.of(primary), 2).orElseThrow().equals(v2);
        follower.install(v2);
        follower.install(v1);
        follower.install(v2);
        assert route(follower, Optional.empty(), 2).orElseThrow().equals(v2);
        assert route(follower, Optional.of(primary), 3).isEmpty();
        rejects(IllegalStateException.class, () -> follower.install(new Price(2, 999)));
        rejects(IllegalArgumentException.class, () -> follower.read(-1));

        Resource resource = new Resource();
        assert resource.publish(42, "new");
        assert !resource.publish(41, "late");
        assert resource.publish(42, "new");
        assert !resource.publish(42, "different");
        assert resource.publish(43, "next");
        assert !resource.publish(42, "new");
        rejects(IllegalArgumentException.class, () -> resource.publish(0, "bad"));
        System.out.println("session floor, convergence and fencing passed");
    }
}
```

## 6. Alternatives and trade-offs

| Design | Appropriate use | Cost and caveat |
|---|---|---|
| Authoritative reads with validated leadership | Decisions requiring current committed state | Coordination, leader load and minority-side rejection |
| Asynchronous local read | Search suggestions and approximate counts | Staleness and possible regression when switching replicas |
| Session floor with redirect | Editing and immediate confirmation | Carries metadata and may concentrate fallback traffic |
| Wait for replica replay | Short propagation delays with available budget | Lag spikes consume connections and request time |
| Optimistic compare-and-set | Low-contention changes to one versioned aggregate | Conflicts require re-read and re-evaluation |
| Fenced lease | Expensive exclusive work where storage can reject old owners | Grant ordering, durable resource cooperation and recovery |
| Partitioned rights | Local sales with a hard global stock ceiling | Capacity can be stranded in the wrong region |

Prefer an atomic conditional write when the resource itself can uphold the invariant. An external lock adds a second failure domain. A best-effort lock may still be useful to reduce duplicate cache fills when duplicates are harmless. Document which purpose the lock serves.

## 7. Production considerations

Measure durable and applied positions separately, oldest outstanding update age, read-floor misses, follower redirects, unavailable responses, conflict rates, fence rejections and time to recover after promotion. Time since the last change can grow on an idle system with no lag. Compare actual positions on the same timeline and use synthetic progress markers if necessary. Avoid logging signed tokens or exposing tenant identifiers as high-cardinality labels.

Plan for a regional link outage. If every local miss redirects to a distant primary, that primary must absorb a step increase. Bound fallback concurrency by operation class, preserve capacity for writes, shed lower-priority reads and enforce end-to-end deadlines. A per-key hot merchant may dominate a shard despite even record counts. Cache versioned immutable content where safe, with invalidation or eligibility checks for mutable pointers.

Write a promotion runbook identifying quorum, last safe committed point, old-leader isolation, new routing and rejoin criteria. Quarantine divergent copies. Reconcile against accepted operation IDs before resuming automatic merges. Exercise old-client tokens after promotion. Document recovery point and time objectives separately. A five-minute restoration target says nothing about permissible data loss.

For debugging capture invocation and completion events, participant, object, value, revision, request ID, leadership epoch and observed result. Include timeouts as uncertain outcomes. Dropping an indeterminate write can make a legal read appear impossible. Use a history checker suited to the model and test partition, process pause, delayed delivery, duplicate messages and recovery independently.

## 8. Interview questions and answers

1. **Does eventual consistency impose a maximum lag?** No. A convergence claim needs assumptions about delivery, repair and quiescence. If the business requires a bound, specify the bound and what to do when it cannot be established.
2. **Can a quorum service be highly available?** It can meet a demanding operational SLO while a majority is reachable. A healthy isolated minority refusing a valid write still violates the formal all-nonfailed-nodes availability requirement.
3. **Is a leader read always current?** A former leader may be partitioned and a new leader may still be applying committed entries. Require a suitable leadership and read protocol.
4. **Will a sticky session solve stale reads?** Only while the pinned target contains the relevant state and the routing assumption holds. Failover or reconnect can invalidate it. Carry a verifiable floor for explicit guarantees.
5. **Why distinguish monotonic reads and read-your-writes?** A user can write 5, read 8, then read 6. Both reads include the user's revision but the second regresses. Track reads as well as writes.
6. **Can replicas converge and still be wrong?** Yes. Resolving two valid debits by keeping only the later timestamp makes everyone agree on a lost debit. Convergence and preservation of business effects are separate checks.
7. **What does R + W > N prove?** With the same fixed N distinct members, every read set intersects every successful write set of those sizes. Correct version selection, partial writes, reconfiguration and ordering still require a protocol.
8. **Why is a random lock value useful?** It supports owner-checked release, preventing an expired owner from deleting its successor's lease. It cannot tell the protected storage which owner is newer.
9. **Does a long lease fix pauses?** It changes the probability of overlap and increases takeover time. An arbitrarily long delay can still exceed the lease. Use storage enforcement for correctness.
10. **How would you serve a product page spanning shards?** Define whether independently recent fields suffice. For a coherent cross-shard snapshot, use compatible snapshot timestamps with a safe read frontier or publish an immutable assembled version. Per-key floors alone do not guarantee a consistent cut.

## 9. Production scenarios

### Editing succeeds but refresh shows old data

Trace the save revision and GET path including CDN, application cache, replica and transaction snapshot. Reproduce with a constrained GET and compare payload revision to the token. Remove any cache path bypassing the floor. If the follower is behind, route to a qualified replica or leader. Do not mask a missing write by waiting a guessed number of seconds.

### Two regions sell the last seat

Both accepted reservations from a local count of one during a partition. A later merge can detect two sales but cannot honor both. Use a single authority for that seat or preassign the seat to one region with a safe ownership transfer. During isolation the other region can collect waitlist interest. Reconcile existing duplicates with a defined customer remedy.

### A report reverts after a worker pause

Correlate lock grant history with storage writes. A lease renewal timeout followed by a delayed object upload can overwrite the latest report. Upload immutable objects under unique names and advance a durable manifest pointer conditionally on the fence. Readers follow that pointer. Restrict writers from replacing published objects directly and reclaim unreferenced uploads after a safe delay.

### A promoted standby cannot satisfy acknowledged tokens

Stop accepting writes on the old path and establish the authoritative history. Check whether the lost segment was durable elsewhere. If unavailable, communicate the recovery-point breach, identify affected operations and reconcile from durable business records. Minting new higher revisions without restoring missing effects would defeat the token contract.

## 10. Solved problems

### 1. Classify a price history

Input starts at zero. Client A writes 1 and receives success. Only afterward B invokes a read returning 0, then a second read returning 1. No other writes occur.

A real-time order forces the write before the first read. Returning 0 makes linearizability impossible. Sequential consistency remains possible by ordering B's first read, A's write and B's second read. B moves forward. B has no own write to violate. If A instead issued the first read, its own program order would prohibit that explanation. If B's first invocation overlapped A's write, returning 0 could be linearizable.

For a totally ordered, non-overlapping trace of successful register operations, scan in order and compare each read to the current value. This is O(n) time and O(1) register state for fixed-size values. Test empty input, repeated equal writes and a stale read. Concurrent histories require exploring admissible orders or another suitable checker. Sorting by response timestamp alone can reject legal overlapping operations.

### 2. Choose a quorum and break an overstrong claim

Five fixed replicas A through E tolerate two unavailable members for both reads and writes. Require read/write intersection and write/write intersection. W must exceed half of five and be at most three for availability with two failures, so W = 3. R must exceed 5 − 3 and be at most three, so R = 3. Every read and write share at least one member. With only two connected members the isolated side cannot complete those operations.

Now let only A receive revision 9 of an unfinished write, while others retain 8. A read from A,B,C returns the largest version, 9. A later read from C,D,E returns 8. No legal single register order explains the reversal. The failed assumption was that selecting the highest observed value with set intersection alone ensures linearizability. A suitable protocol can propagate a selected value to a quorum before completing the read, together with properly ordered tags and write rules, or expose only a safely committed prefix with leadership validation.

Check the boundary R = 2, W = 3 by choosing D,E against A,B,C. The calculation uses constant arithmetic. Querying R replicas requires O(R) response processing for fixed-size versions. Sloppy quorums using substitutes invalidate the fixed-membership proof.

### 3. Resolve concurrent inventory counts

Starting with ten units, region East sells three and West sells four while disconnected. Both store an absolute remainder, 7 and 6. Last-write-wins yields one of those values. The expected remainder is 3. For this sales-only example assign each region a monotonic cumulative sales coordinate. East reports (3,0), West (0,4). Merge using coordinatewise maximum, giving (3,4). Compute 10 − 3 − 4 = 3. Reapplying either snapshot leaves the result unchanged.

Now sell eight in each region. The same merge correctly reports −6 and reveals an oversell. For a hard ceiling allocate six rights to East and four to West. Locally serialize decrements with sale deduplication and refuse orders exceeding the remaining local rights. A transfer must debit the donor before crediting the recipient and be replay-safe. During isolation an order for five in West can be refused despite sufficient global stock.

Test duplicate delivery, reversed delivery, exactly exhausted rights and a regional restart. Persist each coordinate and writer identity to avoid reuse or lost increments. A dense vector with k regions costs O(k) state and merge time. This example excludes returns and assumes a single serialized writer per coordinate.

### 4. Check the fencing predicate

Input is an empty report store followed by (42, new), (41, late), (42, new), (42, different), (43, next). Expected decisions are accept, reject, acknowledge replay, reject, accept. The final report is next. Atomically reject smaller grants, compare payload on equality and persist both fields on a greater grant. The executable program also retries 42 after 43 and rejects token zero.

A conditional write that merely allows equal grants could overwrite the report with a different payload. A separate read followed by an unconditional save can race a newer holder. Compare and publish as one storage operation. For fixed-width tokens the comparison is O(1), payload equality can take O(bytes), and storage retains one payload and fence per key. The single retained record cannot replay arbitrary historical responses. Use a separate idempotency history when that is required.

## 11. Quick revision

- Name the object, operation, session and unacceptable history.
- CAP addresses partition behavior. PACELC also asks about coordination in healthy operation.
- Replication receipt, durable flush, replay and visibility differ.
- A session floor can permit stale reads. Carry forward observed progress to prevent regression.
- Set intersection is one proof step. Check membership, ordering and incomplete writes.
- Fence at the resource and preserve the high-water mark through recovery.
- A deterministic merge can converge while violating an invariant.

## 12. References

- [Gilbert and Lynch, Perspectives on the CAP Theorem](https://dspace.mit.edu/entities/publication/dfcb6512-af44-4fc9-8e8b-1a8f28f1b53a)
- [Abadi, Consistency Tradeoffs in Modern Distributed Database System Design](https://www.cs.umd.edu/%7Eabadi/papers/abadi-pacelc.pdf)
- [Jepsen consistency models, linearizability](https://jepsen.io/consistency/models/linearizable)
- [Kleppmann on distributed locks, delayed requests and fencing](https://martin.kleppmann.com/2016/02/08/how-to-do-distributed-locking.html)
- [PostgreSQL 17 standby servers and synchronous replication](https://www.postgresql.org/docs/17/warm-standby.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G04 — Resilience and failure handling](G04-resilience-and-failure-handling.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G05 generated.** Next is [G06 — Distributed transactions and Sagas](G06-distributed-transactions-and-sagas.md) (P0).

**Verification.** Strict Java 25 compilation and assertion-enabled execution printed the expected success line. Checks include constrained reads with an unreachable leader, newer unseen writes, duplicate and out-of-order snapshots, conflicts, invalid floors and stale grants. Histories and quorum examples are analytical. No replicated server, network partition or live lease service was used.
