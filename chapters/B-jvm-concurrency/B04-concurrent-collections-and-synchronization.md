# B04 — Concurrent collections and synchronization

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · A05 covers collection costs. B03 introduces happens-before, visibility and atomicity. This chapter restates the guarantees used by each example.
- **Environment** · JDK 25, standard library only. Five standalone programs use permanent features. All business scenarios are fictional.
- **Audience** · Senior backend developers, technical leads and architects choosing synchronization policies for shared services.

After reading, you should be able to identify the smallest operation that must be atomic, explain the limits of a concurrent collection, implement conditional updates, protect related data, bound active and queued work separately, and shut down a pipeline after either success or failure.

[Decision guide](#3-fundamentals) · [Internals](#4-internal-mechanics) · [Programs](#5-implementation) · [Production](#7-production-considerations) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A notification service receives 500 messages in a burst. Each message has a tenant and a delivery channel. The provider allows eight active calls from this instance. At most 100 messages may wait locally. Operations wants delivery counts per tenant. Can one thread-safe collection satisfy all three requirements?

| Requirement | State that must be protected | Candidate |
|---|---|---|
| Count deliveries by tenant | A counter per tenant | ConcurrentHashMap with LongAdder values |
| Keep at most eight calls in flight | Eight admission permits shared by the callers | Semaphore |
| Retain at most 100 waiting messages in the queue | A bounded number of queue slots | ArrayBlockingQueue |
| Confirm that all workers started | A one-time completion count | CountDownLatch |
| Change the routing table and its version together | One coherent configuration | A private lock or an immutable snapshot |

The critical interview question is **what must remain true after every operation?** Each row describes a different guarantee. A thread-safe queue can hold too much work. A semaphore can limit calls while thousands of submitted tasks wait for permits. A correct counter can report an approximate total during concurrent updates.

There is also an accounting issue. Eight active requests and 100 queued requests account for only 108 of the 500 arrivals. Assuming an initially empty service and no completions during admission, the other 392 need a defined destination. They might stay with a durable upstream system, receive an explicit refusal or wait at a bounded producer. Hiding them in an unbounded executor queue defeats the local capacity plan.

## 3. Fundamentals

### 3.1 Match the primitive to the operation

| Operation | Starting choice | Guarantee boundary |
|---|---|---|
| Install a value only if its key is absent | ConcurrentHashMap.putIfAbsent | One mapping, with an eagerly constructed candidate |
| Derive a new mapping from its current value | ConcurrentHashMap.compute or merge | One mapping during that operation |
| Increment an exact independent sequence | AtomicLong.incrementAndGet | One variable, subject to numeric overflow |
| Record frequent statistical increments | LongAdder | Exact after writers stop, no atomic snapshot during updates |
| Check a condition and update several fields | synchronized or ReentrantLock | Only participants following the same lock policy |
| Permit concurrent reads of protected mutable state | ReentrantReadWriteLock | Readers must finish using protected state or copy it before unlocking |
| Admit at most N participants | Semaphore | The interval between successful acquisition and release |
| Release waiters after N completion signals | CountDownLatch | One transition to zero |
| Transfer ownership with a capacity bound | BlockingQueue with explicit capacity | One successful insertion and its subsequent retrieval |
| Iterate a stable list of rarely changed listeners | CopyOnWriteArrayList | Snapshot of references, with copying on ordinary mutations |

**Linearizability** means an operation can be treated as taking effect at a single point between invocation and return, in a way consistent with real-time ordering of non-overlapping operations. A successful compare-and-set has such a point. A lengthy sequence of individually atomic calls does not automatically have one shared point.

### 3.2 Visibility across a handoff

Synchronization can publish ordinary data as well as control access. The relevant Java concurrency contracts include these relationships.

- Actions before an object is placed in a concurrent collection happen-before actions following a corresponding access or removal of that object by another thread.
- Actions before releasing a lock happen-before actions after a subsequent successful acquisition of the same lock under its synchronization contract.
- Actions before Semaphore.release happen-before actions after a corresponding successful acquire in another thread.
- Actions before CountDownLatch.countDown happen-before actions after a successful await once the latch reaches zero.

Consider a producer that fills a mutable request, places it in a queue and immediately clears it for reuse. The queue handoff publishes the earlier writes. It cannot protect a consumer from the subsequent clear. Transfer exclusive ownership, send an immutable value or establish another synchronization protocol before reusing the object.

A timeout, interrupted acquire or unsuccessful offer is a distinct outcome. Do not proceed as though the handoff succeeded. Likewise, successfully obtaining a semaphore permit says nothing about which item belongs to that caller. A permit has no payload.

### 3.3 The collection can be safe while its values are unsafe

```java
// Illustrative. The map is concurrent. The values are ordinary ArrayLists.
ConcurrentHashMap<String, List<String>> seen = new ConcurrentHashMap<>();
seen.computeIfAbsent(tenant, key -> new ArrayList<>()).add(eventId);
```

Two callers can get the same list and mutate it concurrently after the map operation returns. The map protects installation of the reference. It cannot intercept later list operations.

For small, read-heavy groups, publish an immutable replacement under compute.

```java
// Illustrative. Assume all writers follow this policy and IDs are non-null.
seen.compute(tenant, (key, old) -> {
    var next = new ArrayList<String>();
    if (old != null) next.addAll(old);
    next.add(eventId);
    return List.copyOf(next);
});
```

Readers now see stable lists. Appending to a group of size n costs O(n), making n successive appends O(n²) in total. For a large append-only history, prefer a suitable event store. For unordered unique IDs, a concurrent key set may fit if its lifecycle and memory bound are explicit.

### 3.4 Blocking, waiting and ownership

A lock has an owner. A semaphore tracks permits without checking which thread acquired them. A latch only counts down. A queue carries elements and often controls waiting. Choosing by method names such as acquire or await can obscure those differences.

For interruptible acquisition, put the acquisition **before** the try block that releases the resource.

```java
// Illustrative. The enclosing method propagates InterruptedException.
lock.lockInterruptibly();
try {
    updateState();
} finally {
    lock.unlock();
}
```

If acquisition throws, the protected block is never entered and no release occurs. A premature semaphore release can silently increase available capacity. Unlocking a ReentrantLock from a non-owner instead throws IllegalMonitorStateException.

## 4. Internal mechanics

### 4.1 ConcurrentHashMap on Java 25

The following implementation sketch describes OpenJDK 25. The public contract is the basis for correctness. Future runtimes can use different internal mechanisms.

```text
spread key hash → select bin in current table
                     │
                     ├─ empty          → attempt CAS installation
                     ├─ ordinary bin   → coordinate update and validate bin
                     ├─ tree bin       → use tree-specific coordination
                     └─ forwarding node → consult the replacement table
```

An ordinary get generally follows visible table and node references without taking the update monitor used for a normal occupied bin. An insertion into an empty bin can install a node with CAS. Updates to a populated linked bin commonly synchronize on its first node and check that the node still heads that bin. This validation matters if another thread resized or replaced the bin while the updater waited.

During resizing, forwarding nodes direct operations to a replacement table. Some updating threads can help transfer bins. Counts can be distributed across multiple cells under contention. These details explain how different keys can often progress independently and why poorly distributed hashes or a single very hot key can still serialize work.

**Java 8 comparison.** The familiar fixed-segment explanation describes older implementations. Java 8 already used the newer table-oriented design. The concurrencyLevel constructor argument is a sizing hint in the modern implementation. It does not promise a corresponding number of independent locks.

| API | Absent mapping | Existing mapping | Subtlety |
|---|---|---|---|
| putIfAbsent(k, v) | Installs v and returns null | Returns previous value | Candidate v is evaluated before the call |
| computeIfAbsent(k, f) | Calls f and installs a non-null result | Returns existing value | A null result leaves the key absent |
| compute(k, f) | Passes null as the old value | Passes the current value | A null result removes or leaves absent |
| merge(k, v, f) | Installs the supplied non-null v | Combines old value and v | A null remapping result removes the key |
| remove(k, expected) | Returns false | Removes only a matching value | Matching uses equality, which may not identify a particular generation |

ConcurrentHashMap forbids null keys and values. That makes null from get an absence signal at that observation. A mapping may appear immediately afterward. Its computeIfAbsent invokes the function once per invocation when absent and skips it when present. A failure, null result or later removal can lead to another computation. A loader that calls a provider inside computeIfAbsent can delay other updates. Keep callbacks short and avoid modifying the same map from inside a computation.

A non-null retrieval for a key has the documented happens-before relationship with the update that supplied that value. Iterators are weakly consistent. They can observe concurrent changes without producing a frozen whole-map image. size, isEmpty and containsValue can be useful observations during updates, but a capacity decision such as `if (map.size() < limit) map.put(k, v)` is a race.

### 4.2 Atomic classes and compare-and-set

An AtomicInteger can perform a conditional update with `compareAndSet(expected, next)`. The operation succeeds only if the current value equals expected at the atomic comparison. For AtomicReference, compareAndSet tests reference identity, not equals.

```text
A reads 1                       B reads 1
A computes 0                    B computes 0
A CAS(1, 0) succeeds
                                B CAS(1, 0) fails
                                B reads 0 and refuses
```

On failure, reread and recompute from the current state. Atomic update functions such as updateAndGet can run their supplied function more than once because of retries. A lambda that sends an email, increments an unrelated metric or charges a card inside the retryable computation can perform the effect repeatedly. Keep the computation pure and design external effects with their own failure policy.

**Progress.** A CAS retry loop can let the system make progress while one unlucky thread repeatedly loses. It does not by itself guarantee a bounded completion time for every participant. Under heavy contention, retries, cache traffic and wasted computation can make a lock or partitioned design preferable.

**ABA.** A thread observes reference A. Another replaces A with B and later restores the same A reference. A CAS expecting A can now succeed even though the value changed twice. If intervening history matters, include a version in an immutable state object and create a fresh state for each transition, or use AtomicStampedReference with a correctly maintained stamp. Consider stamp wraparound. For a simple stock counter where only the current quantity matters, returning to an earlier number may be perfectly valid.

**AtomicLong versus LongAdder.** AtomicLong supports an exact atomic read-modify-write on one value. LongAdder spreads updates over a base and additional cells under contention. Its sum reads those contributions without freezing concurrent writers. Use it for high-rate statistics. Avoid basing the last available reservation, an exact sequence or a billing cutoff on a concurrent sum.

### 4.3 ReentrantLock, conditions and read/write locks

ReentrantLock supports repeated acquisition by the owner, interruption while waiting, timed acquisition and multiple Condition objects. Every successful acquisition needs a corresponding unlock. A fair lock favors longer-waiting contenders under contention, but scheduler fairness is a separate issue. An untimed tryLock can acquire a free lock ahead of queued contenders even on a fair lock.

Many OpenJDK synchronizers use AbstractQueuedSynchronizer (AQS). It supplies a synchronization state and machinery for queuing and parking waiters. An exclusive synchronizer can represent an owner and reentrant hold count. Shared acquisition can allow several participants as with a semaphore or a latch that has opened. Queueing alone does not guarantee fair admission. The synchronizer's acquisition policy determines whether a new arrival may proceed.

A Condition gives a predicate its own wait set. A bounded buffer might have notEmpty and notFull conditions associated with one lock.

```java
// Illustrative fragment inside a custom bounded buffer
lock.lockInterruptibly();
try {
    while (queue.isEmpty()) notEmpty.await();
    Item item = queue.removeFirst();
    notFull.signal();
    return item;
} finally {
    lock.unlock();
}
```

An await on the lock's condition releases the associated lock while waiting and reacquires it before continuing. A signal makes a waiter eligible to compete again. It does not hand over ownership immediately. Use a while loop because another consumer can act first and spurious wakeups are possible. Prefer an existing BlockingQueue when it already expresses the whole protocol.

**ReentrantReadWriteLock** permits multiple readers or one exclusive writer. A thread holding the write lock can acquire the read lock and then release the write lock to downgrade without a gap. A thread holding only a read lock cannot safely upgrade by waiting for the write lock while keeping its read hold. Release the read lock, acquire the write lock and recheck the predicate because another writer may have intervened.

Read/write locking helps only when useful concurrent read work outweighs bookkeeping, contention and writer delays. For read-mostly data replaced as a single unit, B03's volatile immutable snapshot can be simpler. For short critical sections, measure a plain monitor first.

### 4.4 Semaphore and latch protocols

A semaphore with N permits allows at most N concurrent holders **if** the application acquires one permit before each protected operation and releases exactly once afterward. An asynchronous API changes where the operation ends. Releasing immediately after starting a network future limits submission time, while the network calls can still overlap without bound. Tie release to actual completion and handle synchronous submission failures.

A semaphore is a concurrency limiter. With eight permits, 10 ms calls and 10 s calls produce radically different request rates. A provider's requests-per-second quota needs a rate policy in addition to any concurrency cap. Fair semaphores can reduce barging, although untimed tryAcquire does not honor fairness.

A CountDownLatch begins at a fixed nonnegative count. Each countDown reduces it until zero, when current and future await calls can pass. The count never resets. A completion latch reaching zero means the completion signals arrived. It does not establish that every task succeeded. If countDown is in finally, even a failure counts as completion. Collect results or exceptions separately.

Use a fresh latch for each independent one-shot event. CyclicBarrier supports repeated rendezvous of a fixed group. Phaser supports multiple phases and changing registrations. A worker waiting on an event that can only be signaled by another task stuck behind it in the same full executor is a common source of stalled progress.

### 4.5 Blocking queues and backpressure

| Action | Immediate exception | Immediate special result | Wait indefinitely | Wait up to a deadline interval |
|---|---|---|---|---|
| Insert | add | offer returns false | put | offer(item, time, unit) |
| Remove head | remove | poll returns null | take | poll(time, unit) |
| Inspect head | element | peek returns null | — | — |

BlockingQueue forbids null. An empty poll has an unambiguous meaning. A successful put publishes previous writes to the consumer. A successful offer reports admission, not processing success or durable persistence.

| Queue | Main behavior | Operational concern |
|---|---|---|
| ArrayBlockingQueue | Fixed-capacity FIFO backed by an array | Explicit bound and optional fairness, shared lock for ordinary operations |
| LinkedBlockingQueue | FIFO with linked nodes and optional capacity | Default capacity is Integer.MAX_VALUE. Specify a realistic limit. |
| SynchronousQueue | Direct rendezvous with no stored elements | A producer needs a compatible waiting consumer or must wait or fail |
| PriorityBlockingQueue | Priority-based retrieval, logically unbounded | No inherent memory backpressure or FIFO guarantee for ties |
| ConcurrentLinkedQueue | Non-blocking FIFO, unbounded | No blocking take or capacity control |

There is no general close operation on BlockingQueue. A finite batch needs an end-of-stream protocol. A common design uses one explicit end marker per consumer, inserted after every producer has finished. This assumes a queue ordering that puts earlier work ahead of those markers. A failure path must also wake blocked participants if normal end markers never arrive.

## 5. Implementation

Save the five named blocks as separate files in one directory. Each program has self-checks and uses bounded waits where coordination failures could otherwise leave a test waiting. Section 10 contains the commands. No network or database access is required.

### 5.1 Minimal program — TenantCounts.java

Count notifications for two tenants. Writers share a ConcurrentHashMap. Each counter remains installed until every writer finishes. Only then does the program assert exact totals.

```java
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

public class TenantCounts {
    public static void main(String[] args) throws Exception {
        var counters = new ConcurrentHashMap<String, LongAdder>();
        var start = new CountDownLatch(1);
        var jobs = new ArrayList<Future<Void>>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int worker = 0; worker < 4; worker++) {
                jobs.add(pool.submit(() -> {
                    if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError();
                    for (int i = 0; i < 10_000; i++) {
                        String key = i % 2 == 0 ? "A" : "B";
                        counters.computeIfAbsent(key, k -> new LongAdder()).increment();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var job : jobs) job.get(15, TimeUnit.SECONDS);
        }
        long a = counters.get("A").sum();
        long b = counters.get("B").sum();
        if (a != 20_000 || b != 20_000 || counters.size() != 2)
            throw new AssertionError();
        System.out.println("A=" + a + " B=" + b);
    }
}
```

**Output** · `A=20000 B=20000`. Four workers each add 5,000 to both keys. Future.get exposes exceptions and establishes completion before the final sums. The start gate lets each worker proceed once opened. It does not promise simultaneous CPU execution.

**Lifecycle trap.** Suppose a maintenance thread removes A between computeIfAbsent returning the adder and the worker invoking increment. The increment can land on an object no longer in the map. If counters must be rotated at an exact accounting boundary, coordinate the rotation with writers or persist events in an authoritative ledger. Simply calling sumThenReset during updates cannot guarantee an exact interval.

### 5.2 Enterprise example — PriceCatalog.java

A catalog receives small patches from a pricing service. A quote needs a price and the version from the same catalog state. Late updates must never overwrite newer prices. The example assumes one currency, nonnegative minor units, monotonically increasing version numbers and patches that are safe to apply to the current base.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class PriceCatalog {
    record Quote(long version, long cents) {}

    private final ReentrantReadWriteLock guard = new ReentrantReadWriteLock();
    private final Map<String, Long> prices = new HashMap<>();
    private long version;

    boolean apply(long nextVersion, Map<String, Long> patch) {
        var copy = Map.copyOf(patch);
        if (copy.isEmpty() || copy.values().stream().anyMatch(v -> v < 0))
            throw new IllegalArgumentException("invalid patch");
        var write = guard.writeLock();
        write.lock();
        try {
            if (nextVersion <= version) return false;
            prices.putAll(copy);
            version = nextVersion;
            return true;
        } finally {
            write.unlock();
        }
    }

    Quote quote(String sku) {
        var read = guard.readLock();
        read.lock();
        try {
            Long cents = prices.get(sku);
            if (cents == null) throw new NoSuchElementException(sku);
            return new Quote(version, cents);
        } finally {
            read.unlock();
        }
    }

    public static void main(String[] args) throws Exception {
        var catalog = new PriceCatalog();
        catalog.apply(1, Map.of("P", 100L));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var older = pool.submit(() -> catalog.apply(2, Map.of("P", 200L)));
            var newer = pool.submit(() -> catalog.apply(3, Map.of("P", 300L)));
            older.get(10, TimeUnit.SECONDS);
            if (!newer.get(10, TimeUnit.SECONDS)) throw new AssertionError();
        }
        if (catalog.apply(2, Map.of("P", 999L))) throw new AssertionError();
        try {
            catalog.apply(4, Map.of("P", -1L));
            throw new AssertionError("invalid price");
        } catch (IllegalArgumentException expected) {
            if (!"invalid patch".equals(expected.getMessage())) throw expected;
        }
        Quote q = catalog.quote("P");
        if (!q.equals(new Quote(3, 300))) throw new AssertionError(q);
        System.out.println(q);
    }
}
```

**Output** · `Quote[version=3, cents=300]`. If version 2 wins the lock first, version 3 follows it. If version 3 wins first, version 2 fails the version check inside the write lock. Moving the check outside the lock would let both writers pass against version 1. The reader obtains both values under one read hold and returns an immutable record.

**What the example assumes.** The patch input is stable while copied. For a delta stream in which version 3 depends on missed changes from version 2, accepting a jump is unsafe. Require the expected predecessor, buffer gaps or reload a full snapshot. The version in the example describes the catalog as a whole. A product absent from a patch retains its previous price.

Validating and copying k entries costs O(k) for ordinary inputs. Applying the patch costs expected O(k) plus any table resize. Lookup is expected O(1) plus lock wait. The read section is short, so compare a simpler monitor and a volatile immutable replacement before choosing a read/write lock for an actual service.

## 6. Alternatives and trade-offs

| Decision | Prefer the first when… | Prefer the second when… |
|---|---|---|
| ConcurrentHashMap vs a locked HashMap | Most operations are independent per key | One invariant spans several keys or an exact whole-map snapshot |
| AtomicLong vs LongAdder | The caller needs the exact result of an update | Many writers record statistics and a live sum may be approximate |
| synchronized vs ReentrantLock | Lexical ownership and automatic release suffice | Timed entry, interruptible acquisition or multiple conditions matter |
| Read/write lock vs immutable snapshot | Incremental changes to a large mutable structure are important | Readers dominate and replacing the whole state is affordable |
| Semaphore vs fixed worker count | Different callers need one shared cap around a particular resource | The entire workload is owned by a fixed group of dedicated workers |
| CopyOnWriteArrayList vs synchronized list | Traversals dominate and listeners change rarely | Frequent mutations make copying costly and readers can coordinate |
| Bounded queue vs direct handoff | Short bursts should be absorbed up to a limit | Waiting work should remain upstream until a consumer is ready |

A CopyOnWriteArrayList iterator observes the array snapshot captured when the iterator was created. Removing a listener does not remove it from a previously captured traversal. A listener can still be called once after deregistration unless the design adds another validity check. A long-lived iterator can also keep an older array and its elements alive. ConcurrentHashMap iteration instead offers a weakly consistent view that can include changes made during traversal.

A synchronized collection wrapper serializes individual operations. Iteration over a synchronized map's entry set requires the documented synchronization on the map wrapper, or a copy created while holding that lock. Avoid arbitrary callbacks under the wrapper lock. Taking a snapshot can give a cleaner boundary if slight staleness is acceptable.

## 7. Production considerations

### 7.1 Budget active work and waiting work separately

Suppose eight provider calls take 80 ms each on average. With continuous demand and no other bottleneck, eight divided by 0.08 gives an idealized capacity of 100 calls per second. If 150 calls/s arrive continuously, the backlog grows by approximately 50 calls/s. A queue with 100 free slots fills in roughly two seconds under those assumptions.

A larger queue buys time during a burst. It cannot fix sustained excess load. At a steady drain rate of 100 calls/s, a newly arriving FIFO item behind 100 waiting items faces approximately one second of queued work. A caller with a 300 ms deadline may be better served by an immediate rejection or durable deferral.

Count every place an item can wait. A queue of 100 plus 50 consumers that take items before competing for eight permits can retain 150 accepted items across those two stages. Of the 50 consumers, up to 42 can be waiting for permits while eight are active. A separate submission queue, pending retries and incoming request bodies add more. A count bound also needs a payload-size bound to become a useful memory budget.

### 7.2 Define the failure policy before choosing an API

- **Admission.** An unsuccessful timed offer leaves ownership with the producer. Record rejection or return a retryable outcome according to the API contract. Never report acceptance for a dropped item.
- **Processing.** A successful take removes the item from the local queue. If the worker dies afterward, there is no built-in redelivery. Use persistent staging or a broker with an appropriate acknowledgment protocol for recoverable work.
- **Retries.** Avoid re-enqueuing from every worker with an indefinite put into the same full queue. All workers can block producing retries while nobody drains the queue. Budget retries separately, cap attempts and preserve an idempotency key.
- **Shutdown.** Stop new admissions, finish or cancel producers, then drain or cancel consumers under a defined deadline. An executor shutdown request cannot make an arbitrary blocking operation finish.
- **Isolation.** A semaphore created once per request limits only that request. A shared process limiter still multiplies across replicas. A provider-wide limit needs an explicit allocation across instances or coordinated admission.

### 7.3 Observe and diagnose

| Symptom | Useful evidence | Candidate experiment |
|---|---|---|
| One tenant stalls, others stay fast | Key distribution, compute callback duration and blocked stacks | Move slow work outside map computations and measure again |
| CPU rises while throughput stalls | CAS retries, hot counters and CPU throttling | Partition independent work or test LongAdder for statistics |
| Writers wait behind frequent reads | Read hold times, writer wait percentiles and fairness setting | Shorten read sections or compare immutable versions |
| Consumer latency rises before CPU saturates | Queue age, depth, arrival rate, completions and permit waits | Limit admission and test a slower downstream dependency |
| Startup occasionally hangs | Completion signals versus actual submitted tasks and failed futures | Simulate rejected submissions and startup failure with a deadline |

availablePermits, remainingCapacity and lock queue length are observations. Another caller can change them immediately. Use tryAcquire, offer or tryLock to make the actual admission decision. Record waiting time separately from service time and use bounded metric labels.

### 7.4 Java 8 to Java 25

Java 8 already includes the essential primitives used here, including LongAdder and the ConcurrentHashMap computation methods. For Java 8 source, replace records with immutable classes, use defensive copies instead of Map.copyOf and explicitly shut down executors. Java 25's virtual threads make many blocking workflows economical, but each waiting task can still retain data. Keep admission limits aligned with the real bottleneck.

Since JDK 24, ordinary synchronized blocking no longer has the Java 21 monitor-pinning behavior. Choose ReentrantLock for its capabilities and measured workload characteristics. A migration motivated only by an old pinning rule can make ownership harder to review without fixing contention.

## 8. Interview questions and answers

### 1. Is ConcurrentHashMap lock-free?

Calling the whole collection lock-free is too broad. Ordinary retrievals generally avoid update locks. OpenJDK can use CAS for an empty bin and synchronization for updates to occupied bins. Long-running computations and poorly distributed keys can affect other updates. Base correctness on documented per-operation guarantees.

### 2. Does computeIfAbsent guarantee one database query per key forever?

No. A successful non-null mapping can be reused while it remains installed. Null results, exceptions, removals, process restarts and separate service instances allow later attempts. Keep map computations short. For expensive loading, coordinate a shared in-flight result and handle failure cleanup explicitly.

### 3. How do you prevent an old worker from deleting a newer mapping?

Use a conditional removal such as `map.remove(key, expected)` when equality identifies the generation you own. If two different generations can compare equal, add a unique token or use a value whose identity reflects ownership. An unconditional remove after a delayed completion can erase someone else's replacement.

### 4. When would you reject LongAdder despite high contention?

When a decision depends on an exact current value, such as remaining stock, sequence allocation or permission to exceed a hard limit. A concurrent sum can observe contributions from different moments. Use an atomic conditional update or a lock over the actual invariant.

### 5. Does a failed CAS mean the operation failed?

It means the attempted conditional transition did not take effect. The business operation may still succeed after rereading the state. If capacity is now exhausted, return a refusal. If the state still permits the operation, recompute a candidate and retry. Keep retryable calculations free of external effects.

### 6. Why not always enable fairness?

Fair acquisition can reduce some forms of starvation and waiting-time variability, but it can reduce throughput by restricting immediate progress. It does not guarantee operating-system scheduling fairness. Untimed tryLock and tryAcquire can still bypass waiting callers. Measure the waiting-time distribution the business cares about.

### 7. Can a read lock safely be upgraded to a write lock?

ReentrantReadWriteLock does not support direct read-to-write upgrade. Release the read hold, acquire the write lock and recheck the observed condition. A competing writer may already have done the work. Downgrading is possible by acquiring the read lock while still owning the write lock.

### 8. Is a semaphore with one permit equivalent to a mutex?

It can serialize a region when used correctly. A semaphore has no ownership check and is not inherently reentrant. One thread can acquire and another release. That can be useful for specific handoffs, but a stray release can violate the capacity bound. An owner-enforced lock is usually clearer for protecting shared mutable state.

### 9. Why can a latch reach zero even when initialization failed?

A task can signal in finally after an exception. CountDownLatch communicates the occurrence of signals, with no built-in success value. Track outcomes with futures or a separate result structure. Also account for tasks whose submission failed before they could signal anything.

### 10. How do you terminate several consumers on a BlockingQueue?

For finite work in a FIFO queue, stop producers and insert one distinct end marker per consumer. A consumer exits after receiving its marker. If a producer or consumer fails before that protocol completes, use a supervisor that detects the failure and cancels blocked tasks. For durable work, reconcile items already removed but not acknowledged.

## 9. Production scenarios

### 1. The first request for a customer blocks unrelated lookups

**Assumption.** A database call runs inside a ConcurrentHashMap mapping callback. Inspect blocked update stacks and time the loader. One design uses putIfAbsent to install a fresh CompletableFuture placeholder. Only the winner starts the load outside the map operation. Other callers await the same result with their own deadline. Complete the placeholder exceptionally on failure and conditionally remove it so a later call can retry. Define eviction and handle submission failure. One impatient caller should not cancel the shared result for everyone.

### 2. A provider reports 200 active calls despite a semaphore limit of 20

**Assumption.** Ten application replicas each hold a local limiter. First check whether the permit surrounds the complete remote operation. Then confirm replica count, other callers and asynchronous retries. If the provider's cap applies to the entire account, allocate per-replica budgets with headroom or implement shared admission. Revisit the policy during autoscaling and rolling deployments.

### 3. A read-heavy pricing service has slow writes

**Assumption.** The reporting endpoint holds a read lock while serializing a large response. Capture the required immutable data under the read lock and serialize after release. If the snapshot itself is expensive, evaluate immutable versioned indexes. Compare writer wait time, reader throughput and allocation cost before changing fairness.

### 4. A notification queue is full and all consumers appear idle

**Assumption.** Failed deliveries are put back into the same bounded queue by the worker threads. Inspect stacks for workers blocked in put. If every worker is producing a retry, nobody can consume the waiting items. Move retry scheduling to an independently drained mechanism with explicit capacity, backoff and a terminal failure path. Reconcile any uncertain deliveries before replay.

## 10. Solved problems

### Problem 1 — Reserve a quantity without overselling

**Requirement.** A single in-memory stock owner starts with 100 units. Two hundred callers each request one unit. Exactly 100 requests must succeed. Also support a positive multi-unit request that either receives its entire quantity or leaves stock unchanged.

**Approach.** Read the current stock once per attempt. Reject a request larger than the observed balance. Otherwise subtract only if the balance still matches the observed value. Retry after a failed comparison. A separate get followed by addAndGet would allow another caller to spend the same stock.

**Complete program — StockGate.java**

```java
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class StockGate {
    private final AtomicInteger remaining;

    StockGate(int initial) {
        if (initial < 0) throw new IllegalArgumentException("initial");
        remaining = new AtomicInteger(initial);
    }

    boolean reserve(int units) {
        if (units <= 0) throw new IllegalArgumentException("units");
        while (true) {
            int before = remaining.get();
            if (before < units) return false;
            if (remaining.compareAndSet(before, before - units)) return true;
        }
    }

    public static void main(String[] args) throws Exception {
        var stock = new StockGate(100);
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Boolean>>();
        int winners = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 200; i++) {
                results.add(pool.submit(() -> {
                    if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError();
                    return stock.reserve(1);
                }));
            }
            start.countDown();
            for (var result : results)
                if (result.get(10, TimeUnit.SECONDS)) winners++;
        }
        if (winners != 100 || stock.remaining.get() != 0)
            throw new AssertionError("stock mismatch");
        var small = new StockGate(3);
        if (small.reserve(4) || !small.reserve(3) || small.reserve(1))
            throw new AssertionError("partial reservation");
        try {
            small.reserve(0);
            throw new AssertionError("invalid quantity accepted");
        } catch (IllegalArgumentException expected) {
            if (!"units".equals(expected.getMessage())) throw expected;
        }
        System.out.println("accepted=" + winners + " remaining=" + stock.remaining.get());
    }
}
```

**Proof.** The successful CAS is the point at which a reservation takes effect. Its precondition guarantees that subtracting a positive quantity leaves a nonnegative value. A failed CAS changes nothing. A refusal is valid at the read that observed too little stock. Since this example has no replenishment, the stock decreases monotonically. The program checks the number of successful outcomes as well as the final balance.

**Cost and limits.** O(1) work per attempt and O(1) shared state. Contention can cause repeated attempts. In this finite, decrement-only model every failed strong CAS implies another successful change since the read. A general system with continuous replenishment has no comparable bound for one caller. This implementation does not handle durable inventory, multiple replicas, duplicate request IDs or a transaction spanning several products.

### Problem 2 — Prove a permit cannot leak or multiply

**Requirement.** At most two synchronous provider calls may be active. A timed-out caller must make no provider call and must not release an unearned permit. A provider exception must return its permit. Demonstrate both conditions without depending on sleep timing.

**Approach.** Let two workers enter and hold both permits behind a latch. Try a third request with zero wait. Then release the workers, simulate a provider exception and verify that exactly two permits remain. A negative result from tryAcquire returns before the try/finally region.

**Complete program — ProviderLimit.java**

```java
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class ProviderLimit {
    private final Semaphore permits = new Semaphore(2);

    boolean invoke(long waitMillis, Callable<Void> provider) throws Exception {
        if (!permits.tryAcquire(waitMillis, TimeUnit.MILLISECONDS)) return false;
        try {
            provider.call();
            return true;
        } finally {
            permits.release();
        }
    }

    public static void main(String[] args) throws Exception {
        var gate = new ProviderLimit();
        var entered = new CountDownLatch(2);
        var resume = new CountDownLatch(1);
        var calls = new AtomicInteger();
        Callable<Void> hold = () -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!resume.await(15, TimeUnit.SECONDS)) throw new AssertionError("resume");
            return null;
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> gate.invoke(1000, hold));
            var b = pool.submit(() -> gate.invoke(1000, hold));
            try {
                if (!entered.await(10, TimeUnit.SECONDS)) throw new AssertionError("entry");
                if (gate.invoke(0, () -> { throw new AssertionError("over capacity"); }))
                    throw new AssertionError("third call accepted");
                if (gate.permits.availablePermits() != 0) throw new AssertionError();
            } finally {
                resume.countDown();
            }
            if (!a.get(10, TimeUnit.SECONDS) || !b.get(10, TimeUnit.SECONDS))
                throw new AssertionError("unexpected rejection");
        }
        try {
            gate.invoke(0, () -> { throw new IllegalStateException("provider failed"); });
            throw new AssertionError("missing failure");
        } catch (IllegalStateException ex) {
            if (!"provider failed".equals(ex.getMessage())) throw ex;
        }
        if (calls.get() != 2 || gate.permits.availablePermits() != 2)
            throw new AssertionError("permit accounting");
        System.out.println("busy request refused, permits restored=2");
    }
}
```

**Walkthrough.** The entered latch reaches zero only after both successful acquisitions. Neither holder can return normally until resume opens. This makes the third admission decision reproducible. The exception test then exercises the finally block. Checking availablePermits is meaningful here because the test controls the existing holders and waits for completion before the final check.

**Cost and limits.** The gate uses a fixed permit counter and synchronization state that can grow with waiting callers. A timed acquisition bounds admission waiting only. A separate downstream deadline bounds provider execution. A provider can continue processing after a client timeout, so a local permit may represent client-side work more closely than actual provider activity. Use provider-side idempotency and reconciliation where outcomes matter.

### Problem 3 — Drain a bounded pipeline and cancel it on failure

**Requirement.** One producer emits integers 1 through n into a FIFO queue of capacity four. Two consumers compute partial sums. For n = 100 the total must be 5,050. Empty input must finish. If either consumer rejects a selected item, the supervisor must observe the error and stop the other tasks even when a producer is blocked in put.

**Approach.** Use an explicit End value, one marker per consumer, and a fixed set of three tasks. Each consumer owns its sum. An ExecutorCompletionService lets the supervisor observe whichever task finishes first. Waiting for the producer's Future first could hide a failed consumer while the producer remains blocked. The queue carrying work is bounded separately from the three task submissions.

**Complete program — BoundedPipeline.java**

```java
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class BoundedPipeline {
    sealed interface Item permits Value, End {}
    record Value(int number) implements Item {}
    enum End implements Item { INSTANCE }
    static final int WORKERS = 2;

    static long run(int n, int reject)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (n < 0) throw new IllegalArgumentException("count");
        var queue = new ArrayBlockingQueue<Item>(4);
        var tasks = new ArrayList<Future<Long>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var completed = new ExecutorCompletionService<Long>(pool);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            try {
                tasks.add(completed.submit(() -> {
                    for (int i = 0; i < n; i++) queue.put(new Value(i + 1));
                    for (int i = 0; i < WORKERS; i++) queue.put(End.INSTANCE);
                    return 0L;
                }));
                for (int w = 0; w < WORKERS; w++) {
                    tasks.add(completed.submit(() -> {
                        long sum = 0;
                        while (true) {
                            Item item = queue.take();
                            if (item == End.INSTANCE) return sum;
                            int value = ((Value) item).number();
                            if (value == reject)
                                throw new IllegalArgumentException("rejected " + value);
                            sum = Math.addExact(sum, value);
                        }
                    }));
                }
                long total = 0;
                for (int i = 0; i < tasks.size(); i++) {
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new TimeoutException("pipeline");
                    var finished = completed.poll(left, TimeUnit.NANOSECONDS);
                    if (finished == null) throw new TimeoutException("pipeline");
                    total = Math.addExact(total, finished.get());
                }
                return total;
            } finally {
                for (var task : tasks) task.cancel(true);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (run(0, -1) != 0 || run(1, -1) != 1) throw new AssertionError();
        long sum = run(100, -1);
        if (sum != 5050) throw new AssertionError(sum);
        try {
            run(10_000, 3);
            throw new AssertionError("missing worker failure");
        } catch (ExecutionException ex) {
            if (!(ex.getCause() instanceof IllegalArgumentException cause)
                    || !"rejected 3".equals(cause.getMessage())) throw ex;
        }
        System.out.println("sum=" + sum + " failure propagated");
    }
}
```

**Walkthrough.** The producer can enqueue four items before it needs a consumer to make space. Each successful take removes a unique queue element. FIFO ordering places both end markers after all values. A worker exits upon consuming its first marker, so it cannot consume the other worker's marker. A worker may still be processing an earlier value when its peer exits. The supervisor collects all three successful completions before returning the result.

On rejection, the failed task's Future carries the original exception. The supervisor's finally requests cancellation of remaining tasks. Blocking put and take respond to interruption. Cancelling an already completed task has no effect. The outer executor closes after the cancellation requests, so this example waits for task termination. The deadline bounds the supervisory wait, not arbitrary uninterruptible external code.

**Cost and limits.** O(n) arithmetic and queue operations, with O(capacity + workers) live pipeline state for fixed-size records. Scheduling and contention affect wall time. Total allocated objects can still grow with n. This solution deliberately abandons partial work on failure. An in-memory queue does not give crash recovery or exactly-once processing. For multiple producers, a separate coordinator must establish that all producers have finished before inserting end markers.

### Compile and run on JDK 25

```powershell
javac --release 25 -Xlint:all -Werror TenantCounts.java PriceCatalog.java StockGate.java ProviderLimit.java BoundedPipeline.java
java TenantCounts
java PriceCatalog
java StockGate
java ProviderLimit
java BoundedPipeline
```

Expected output in execution order

```text
A=20000 B=20000
Quote[version=3, cents=300]
accepted=100 remaining=0
busy request refused, permits restored=2
sum=5050 failure propagated
```

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| ConcurrentHashMap | Mapping-level atomicity, weakly consistent traversal, no automatic safety for values |
| computeIfAbsent | Keep work short. Revisit nulls, failures, removal and stale references. |
| CAS | Read, validate, compare and retry with fresh state. Keep effects outside the retry loop. |
| ABA | The same observed value can hide intervening changes. Use versioning when history matters. |
| LongAdder | Good for statistics under contention. Read after quiescence for an exact final sum. |
| ReentrantLock | Acquire successfully before entering the release block. Use finally. |
| Read/write locks | Recheck after releasing read access. Downgrade while holding the write lock. |
| Semaphore | Bound actual active operations and release exactly once per successful acquisition. |
| CountDownLatch | One-shot completion signals. Inspect task failures independently. |
| BlockingQueue | Decide capacity, overload outcome, handoff, normal shutdown and failure cancellation. |

**Interview-ready answer to the opening service design**

“I would use a bounded queue with an explicit admission policy and cap active provider calls at eight. If exactly eight dedicated workers own every synchronous call, their count may already enforce that limit. If several execution paths call the provider, they need one shared limiter. I would track tenant statistics separately, measure queue age and permit waits, and keep work that cannot be admitted with a durable upstream owner. I would also check whether the provider quota applies per replica or to the whole account.”

## 12. References

- [ConcurrentHashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html) and [ConcurrentMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ConcurrentMap.html) specify mapping and publication guarantees. The [OpenJDK 25u implementation](https://github.com/openjdk/jdk25u/blob/master/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java) illustrates bin updates, forwarding nodes and resize cooperation. [CopyOnWriteArrayList](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html) describes snapshot traversal.
- [AtomicInteger](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/atomic/AtomicInteger.html), [AtomicReference](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/atomic/AtomicReference.html) and [LongAdder](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/atomic/LongAdder.html) cover conditional updates, identity and sum semantics.
- [ReentrantLock](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html), [ReentrantReadWriteLock](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/locks/ReentrantReadWriteLock.html), [Condition](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/locks/Condition.html) and [AbstractQueuedSynchronizer](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/locks/AbstractQueuedSynchronizer.html) document acquisition, release, waiting and synchronizer design.
- [Semaphore](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Semaphore.html), [CountDownLatch](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CountDownLatch.html), [BlockingQueue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/BlockingQueue.html) and [ArrayBlockingQueue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html) define permit, completion and handoff contracts. [ExecutorCompletionService](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ExecutorCompletionService.html) describes retrieval of completed tasks.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B03 — Java Memory Model and thread safety](B03-java-memory-model-and-thread-safety.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B04 generated.** Continue to [B05 — Executors and asynchronous programming](B05-executors-and-asynchronous-programming.md) (P0). Reading progress is tracked independently.

**Verification.** All five standalone programs extracted from this file compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror`. Each produced the expected output in ten separate JVM runs. These checks cover the illustrated success and failure paths, not every possible schedule. The provider and inventory examples are local simulations. No external service or throughput benchmark was used.
