# B03 — Java Memory Model and thread safety

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · B01 covers JVM memory areas. A02 covers immutability and object contracts. This chapter restates the concurrency rules needed for the examples.
- **Environment** · JDK 25 with the standard library. Five runnable files, no preview flags, no external services. The deadlock lab uses platform threads and a JVM that supports monitoring ownable synchronizers.
- **Audience** · Senior backend developers, technical leads and architects reviewing shared state and diagnosing production failures.

By the end, you should be able to draw a happens-before argument, distinguish a data race from a higher-level race condition, publish an immutable configuration, identify the indivisible part of a business operation and diagnose a lock cycle without leaving a test process stuck.

[Rules](#3-fundamentals) · [Mechanics](#4-internal-mechanics) · [Runnable examples](#5-implementation) · [Production](#7-production-considerations) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A ticket service has one remaining seat. Two requests each check availability and each returns a confirmed booking. The dashboard still reports zero seats left. How could both requests succeed without the counter going negative?

```text
Initial remaining = 1

Request A                       Request B
read remaining → 1
                                read remaining → 1
decide to accept                decide to accept
write 0
                                write 0
return confirmed                return confirmed
```

Every read can see a perfectly current value at the moment it occurs. The failure comes from separating the decision from the update. A volatile field alone would permit this sequence. Even an AtomicInteger can be misused if the code calls get and set separately.

The **Java Memory Model (JMM)** specifies which values reads may observe in multithreaded executions. JVM memory areas describe where a running program keeps things. The JMM answers a different question. Given two actions in different threads, what ordering and visibility can the program rely on?

In an interview, start by stating the invariant. Here, the number of successful reservations must never exceed the supplied inventory. Then identify the shared owner, the operation that changes the invariant and the synchronization used by every competing caller. Finally, check whether the owner spans one JVM or several service replicas.

## 3. Fundamentals

### 3.1 Four properties to separate

| Property | Question | Example failure |
|---|---|---|
| Visibility | What makes another thread's write observable to this reader? | A worker never observes a plain stop flag changing. |
| Atomicity | Can another operation interleave with the indivisible change? | Two requests both claim the final seat. |
| Ordering | Which earlier actions become visible through a handoff? | A consumer sees a ready signal but reads an old payload. |
| Liveness | Can the required operation eventually make progress? | Two transfers wait forever for each other's locks. |

A **safety** property rules out an unacceptable event, such as two owners of one seat. A **liveness** property concerns eventual progress, such as a waiting request completing. A program can protect every balance correctly while making no progress because of a deadlock.

### 3.2 Shared variables, conflicting accesses and races

Instance fields, static fields and array elements can be shared. A method's local reference is private to that invocation, but the object it refers to can be shared. Two calls can each have their own local variable named cart while modifying the same Cart instance.

Two accesses conflict when they touch the same variable and at least one writes. Conflicting accesses without a happens-before ordering constitute a **data race** under the JMM. A **race condition** is broader. It describes a correctness failure that depends on the interleaving or timing of operations.

```java
// Illustrative. Each call is thread-safe, but the compound decision is exposed.
if (available.get() > 0) {
    available.decrementAndGet();
    return true;
}
return false;
```

Here available is an AtomicInteger. Both reads can return 1. The two atomic decrements then produce 0 and −1. The individually synchronized operations can be perfectly well ordered, yet the invariant fails. Correcting this requires one conditional transition or one shared lock around the entire decision.

### 3.3 Happens-before is a proof relation

Happens-before, abbreviated HB, is a partial order over actions. An HB edge can come from program order within a thread or from specified synchronization between threads. Transitivity connects them. Timestamps, log order and a belief that one task started earlier cannot establish the relation by themselves.

| Earlier action | Later action ordered after it | Condition |
|---|---|---|
| An action in a thread | A subsequent action in that thread | Program order |
| Unlock of monitor m | Subsequent lock of m | Same monitor |
| Write to volatile v | Subsequent read of v | Same field, with subsequent defined by synchronization order |
| Call to Thread.start | Actions of the started thread | Actual start, not a direct run call |
| Actions of a terminating thread | Another thread successfully detects its termination | For example, join returns after termination |
| Actions before submitting a task to an executor | Execution of that task | Executor submission contract |
| Actions in an asynchronous computation | Actions after corresponding Future.get returns normally | Future completion contract |
| Actions before CountDownLatch.countDown | Actions after a successful await on that latch | Count reaches zero |

If A happens-before B and B happens-before C, A happens-before C. This lets one synchronization action publish many earlier writes. A timeout or interrupted wait is not proof that the producer completed. For a timed join, establish termination before relying on the result.

**Scope of the guarantee.** Suppose a writer sets x to 42 and the write happens-before a read of x. If the only other write is the earlier default initialization, the reader must see 42. Introduce another competing writer and the reasoning must include it. HB does not promise that a reader sees one particular writer's value forever.

Correctly synchronized programs enjoy a powerful guarantee. Their executions appear sequentially consistent, meaning they can be understood as an interleaving that respects each thread's program order. The opening reservation bug fits such an interleaving. Sequential consistency alone does not make a sequence of operations atomic.

### 3.4 A message-passing proof

Assume exactly one producer, one publication, no reset and no later payload mutation.

```java
// Illustrative shared fields, initially 0 and false
int payload;
volatile boolean ready;

// Producer                         // Consumer
payload = 42;                       // if (ready) {
ready = true;                       //     use(payload);
                                    // }
```

```text
Producer                                    Consumer
write payload = 42
       │ program order
       ▼
volatile write ready = true ──────────────→ volatile read ready == true
                             synchronizes                 │ program order
                             with                        ▼
                                                   read payload
```

When the consumer observes true, the only possible source is the producer's volatile write. Following the arrows proves that the payload write happens-before the payload read. Reading false is legal if the producer has not published yet.

Three small changes break different parts of the argument.

1. **Make ready plain.** There is no specified cross-thread handoff for these fields. The consumer can miss the signal, and observing true no longer establishes visibility of the payload.
2. **Publish before assigning the payload.** The volatile write cannot publish a future ordinary write. The reader can see true and zero even under a simple sequential interleaving.
3. **Reuse the slot while a reader is consuming it.** The proof covers writes before the observed publication. It does not prevent a new writer from changing the contents midway through a read. Publish immutable snapshots or use an ownership-transfer protocol.

### 3.5 Atomic access and compound operations

Reads and writes of references and most primitive values are individually atomic. The Java specification permits nonvolatile long and double accesses to be treated as two 32-bit halves. Volatile long and double accesses are atomic. Portable code should use a proper concurrency mechanism whenever these fields are shared and mutated.

Even if the access itself is atomic, `count++` does a read, arithmetic and a write. Volatile visibility cannot stop another thread from reading the same original value between those steps. The same applies to `balance -= amount` and `if (cache == null) cache = load()`.

Declaring `volatile int[] counts` gives volatile semantics to the array reference. Writing `counts[0]++` still updates an ordinary array element. Consider an AtomicIntegerArray for independent counters or a lock if updates must preserve relationships between several elements.

## 4. Internal mechanics

### 4.1 Why reordering is legal

The compiler and processor can optimize execution while preserving the observable behavior required by the Java specification. A plain loop such as `while (!done) { }` has no synchronization edge to a writer in another thread. A compiler may reuse a previously read value. A program that works during debugging can fail under an optimized workload.

A useful model for volatile is a release on publication and an acquire on observation. Earlier writes can travel through a matching volatile handoff to later reads. Volatile accesses also participate in the JMM's synchronization order. Describing this as flushing every CPU cache to main memory is misleading. Different processors and compilers can implement the same Java guarantee with different instructions.

**A two-thread thought experiment.** Both x and y start at zero. Thread A writes x = 1 then reads y into a. Thread B writes y = 1 then reads x into b. The main thread waits for both to terminate before inspecting the results.

| Fields | Can a and b both be zero? | Reason |
|---|---|---|
| Plain int | Yes, the JMM permits this outcome. | The threads lack a cross-thread ordering for those accesses. |
| Both volatile int | No. | The required order would form a cycle in the total synchronization order. |

For both volatile reads to see zero, A's read of y would have to precede B's write of y. Likewise B's read of x would have to precede A's write of x. Combine those constraints with each thread's write-before-read order. The result is a cycle. The final joins make the observations available to main, but they do not serialize the two worker bodies with each other.

### 4.2 Monitors and synchronized

Every Java object has an associated monitor. Entering a synchronized block acquires its monitor. Exiting normally or through an exception releases it. A thread can enter the same monitor repeatedly because intrinsic locks are reentrant.

| Form | Monitor |
|---|---|
| `synchronized void update()` | The receiver, this |
| `static synchronized void reset()` | The declaring class's Class object |
| `synchronized (guard)` | The object obtained by evaluating guard |

A synchronized instance method does not exclude a static synchronized method just because both belong to the same class. Two service instances also have different receiver locks. An unsynchronized getter can read a field while a synchronized writer is changing it. Every participant must follow the agreed protocol.

A private final guard keeps lock identity stable and prevents outside callers from deliberately locking the same object through a public reference. Avoid locking on string literals, boxed numbers or a reference that gets replaced. Unlocking publishes prior writes, but it does not roll back half an update when an exception occurs. Validate and compute fallible operations before committing related field changes.

### 4.3 Waiting for a condition

```java
// Illustrative methods on one shared object
private final Object guard = new Object();
private boolean open;

void awaitOpen() throws InterruptedException {
    synchronized (guard) {
        while (!open) guard.wait();
    }
}

void openGate() {
    synchronized (guard) {
        open = true;
        guard.notifyAll();
    }
}
```

The thread must own guard before calling wait or notifyAll on it. wait releases that monitor while the thread waits and reacquires it before returning or throwing InterruptedException. Other monitors held by that thread remain held. notifyAll makes waiters eligible to compete for the monitor. The notifier retains ownership until it exits the synchronized region.

Use a loop because a wakeup can be spurious and because another thread may consume a condition before a waiter reacquires the monitor. The durable fact here is open. A caller arriving after the notification sees open and need not wait. For a one-way gate, CountDownLatch usually expresses this intent more directly.

Thread.sleep does not release an owned monitor. Neither sleep nor yield establishes the visibility edge needed for shared data. Thread.onSpinWait is a processor hint. A spin loop still needs a valid visibility mechanism, and a busy wait can waste scarce CPU.

### 4.4 Final fields and safe publication

A properly constructed object receives special final-field guarantees. When a constructor finishes without exposing the incomplete object to readers, another thread that obtains the object can rely on its initialized final fields under the JMM's final-field rules. These rules also protect certain construction-time state reached through final references. They do not ensure timely discovery of an unsafely shared reference or cover arbitrary later mutations.

```java
// Illustrative. This object escapes before construction finishes.
Listener(Registry registry) {
    registry.register(this);
    this.region = "west";
}
```

A registry that invokes a callback immediately can observe a partially initialized Listener. Construct it first, then register it through a thread-safe handoff. Starting a thread in a constructor or publishing a lambda that captures this can create a similar hazard.

| Publication route | Useful property | Boundary |
|---|---|---|
| Static initialization or lazy holder class | JVM coordinates successful initialization | A failed initializer can leave the class erroneous |
| Volatile reference to an immutable snapshot | One read can obtain a coherent version | Concurrent writers still need a conflict policy |
| Shared monitor | Readers and writers can guard several related fields | All accesses must use the same monitor |
| Concurrent collection handoff | The API can publish actions before insertion to a later accessor | Later changes to the element need separate protection |
| Task submission and Future.get | Natural handoff to a worker and back | Cancellation or timeout requires explicit handling |

A final reference prevents reassignment of that field. A final list can still be mutable. List.copyOf or Map.copyOf protects the structure, but mutable elements remain shared. A record is a convenient starting point for immutable state when its components are also safe to share.

### 4.5 Liveness and deadlock

```text
Transfer A holds account 10 → waits for account 20
Transfer B holds account 20 → waits for account 10
```

The four classic conditions are mutual exclusion, holding one resource while waiting for another, no forced removal of a held resource, and circular wait. A stable global lock order breaks the cycle. It must cover every path, including administrative operations and callbacks. If distinct objects can have equal ordering keys, introduce a unique stable tie-breaker or reject that representation.

**Deadlock** means the participants cannot proceed because each needs something another holds. **Livelock** means they keep reacting, releasing and retrying without completing useful work. **Starvation** means an eligible participant repeatedly fails to obtain enough service while other work proceeds.

A future can also stall when a worker submits another task to the same saturated executor and waits for it. No pair of Java monitors need be involved. A clean lock-deadlock report therefore cannot rule out all forms of stalled progress.

On Java 25, ordinary blocking in synchronized code no longer causes the monitor pinning behavior familiar from Java 21. This improvement arrived in JDK 24. A virtual thread that holds a monitor across a slow provider call can still serialize every competing caller. Carrier availability, mutual exclusion and deadlock are separate concerns.

## 5. Implementation

Each named program is a separate Java file. Save them in an empty directory and use the commands in section 10. The checks run without enabling assertions. No test relies on Thread.sleep to establish ordering. All domain examples are fictional.

### 5.1 Minimal program — StartJoin.java

Pass a plain input field to a worker, then read its plain result after joining. This simple example has two distinct synchronization edges.

```java
public class StartJoin {
    static final class Work {
        int input;
        int result;
    }

    public static void main(String[] args) throws InterruptedException {
        Work work = new Work();
        Thread worker = new Thread(() -> work.result = work.input * 2);
        work.input = 21;
        worker.start();
        worker.join();
        if (work.result != 42) throw new AssertionError(work.result);
        System.out.println("result=" + work.result);
    }
}
```

Expected output is `result=42`. The parent writes input before start. The worker's actions follow start, so the worker can see 21 even though the Thread object was constructed earlier. The worker writes result before termination. The successful join makes that result available to the parent.

Moving the input assignment after start loses the first guarantee. Moving the result read before join loses the second. A join at the end cannot retroactively correct an earlier unsynchronized read. This pattern also works on Java 8. Substituting an unstarted virtual thread on Java 25 leaves the same start and join reasoning intact.

### 5.2 Enterprise example — RoutingSnapshot.java

A payment gateway publishes a route and a timeout together. Version 1 uses provider A with 100 ms. Version 2 uses provider B with 900 ms. A request must use either complete version. Assume a single configuration publisher and many readers. A request already under way may finish with its original snapshot.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class RoutingSnapshot {
    record Config(int version, Map<String, String> routes, int timeoutMs) {
        Config {
            routes = Map.copyOf(routes);
            if (version < 1 || timeoutMs <= 0 || !routes.containsKey("pay"))
                throw new IllegalArgumentException("invalid configuration");
        }
    }

    private volatile Config current;

    RoutingSnapshot(Config initial) {
        current = java.util.Objects.requireNonNull(initial);
    }

    void publish(Config next) {
        current = java.util.Objects.requireNonNull(next);
    }

    String route(Runnable afterRead) {
        Config snapshot = current;
        afterRead.run();
        return snapshot.version() + "/" + snapshot.routes().get("pay")
                + "/" + snapshot.timeoutMs();
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("timeout");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    public static void main(String[] args) throws Exception {
        var source = new HashMap<>(Map.of("pay", "A"));
        var router = new RoutingSnapshot(new Config(1, source, 100));
        source.put("pay", "changed");
        var captured = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var inFlight = executor.submit(() -> router.route(() -> {
                captured.countDown();
                await(resume);
            }));
            try {
                await(captured);
                router.publish(new Config(2, Map.of("pay", "B"), 900));
            } finally {
                resume.countDown();
            }
            String first = inFlight.get(10, TimeUnit.SECONDS);
            String next = router.route(() -> {});
            if (!first.equals("1/A/100") || !next.equals("2/B/900"))
                throw new AssertionError(first + " " + next);
            System.out.println(first + " -> " + next);
        }
    }
}
```

**Output** · `1/A/100 -> 2/B/900`. The first caller captures one reference before the reload. The local snapshot still points to the original immutable object. The second caller reads the new version. Changing the original source map cannot change the stored snapshot because the constructor made a defensive copy and the keys and values are immutable strings.

**Failure to avoid.** Reading `current.routes()` and later `current.timeoutMs()` gives the publisher an opportunity to replace current between the two reads. Both volatile reads are legal and visible. Their combination could be A with 900 ms. Capturing one reference gives the request a single version boundary.

**What does the test establish?** The callback and latches force a publication between capture and use. They also introduce synchronization. This test checks snapshot consistency and defensive copying. It cannot demonstrate that removing volatile would be safe. The volatile publication argument follows from §3.4, independently of the test harness.

**Operational boundary.** Validate a candidate fully before publication. If construction fails, leave the last usable version active and surface the failed refresh. The example assumes one ordered publisher. If independent publishers can deliver versions out of order, guard the version comparison and replacement together with a lock or an atomic conditional update. The current publish method alone allows an older version to overwrite a newer one.

Constructing a snapshot of n routes takes O(n) time and space for a general mutable map. Acquiring the reference is O(1). A request retaining an older snapshot keeps that version alive until it is released. Avoid putting large unrelated data into a configuration captured by long-running jobs.

## 6. Alternatives and trade-offs

| Requirement | Starting choice | Why and where it stops |
|---|---|---|
| No concurrent access needed | Thread confinement or task-local state | Avoids shared mutation. Handoffs still need safe publication. |
| One independent stop flag | volatile boolean | Communicates a change. It cannot wake an indefinitely blocked I/O call. |
| Many reads, occasional complete replacement | Volatile immutable snapshot | One coherent reference per read. Coordinate competing writers. |
| One conditional numeric update | AtomicInteger with compareAndSet | One successful transition. Retries can be expensive under contention. |
| Several fields must change together | One private monitor or explicit lock | Easy to state the invariant. Keep the critical section bounded. |
| Acquire with timeout or interruption | ReentrantLock with tryLock or lockInterruptibly | Explicit lifecycle and cleanup in finally. |
| Exactly one startup milestone | CountDownLatch | Waiters can block efficiently. A latch cannot be reset. |
| Exchange many work items | Bounded BlockingQueue | Bundles transfer and capacity control. Decide how to handle saturation. |

**Choosing between volatile and synchronized.** Ask whether the operation merely publishes one value or depends on the previous state. Publishing an independently constructed policy is a good candidate for a volatile reference. Checking a balance, subtracting an amount and recording a corresponding movement requires one coordinated transition. A lock often produces the clearest implementation.

**A note on double-checked locking.** For a lazy singleton, prefer a static holder when class initialization semantics fit. In a double-checked implementation, the reference must be volatile for the usual safe-publication pattern, with a second check under the same lock before construction. The inner check prevents duplicate creation. The volatile handoff protects readers that skip the lock. A singleton is typically scoped to its defining class loader.

```java
// Illustrative. Initialization occurs on first active use of Holder.INSTANCE.
final class Codec {
    private Codec() {}
    private static class Holder {
        static final Codec INSTANCE = new Codec();
    }
    static Codec instance() { return Holder.INSTANCE; }
}
```

The holder avoids manual double-checked locking. It is a poor place for retryable remote initialization because a failed class initializer leaves that class erroneous. Safe creation also does not make every later mutation of Codec thread-safe.

## 7. Production considerations

### 7.1 Review a shared component

1. **Name the invariant.** For example, zero or more reservations can succeed, but successful reservations never exceed supplied inventory.
2. **Locate every access.** Include background refreshes, metrics, cancellation, exception cleanup, management endpoints and test-only callbacks. A synchronized writer with a plain reader still needs review.
3. **Identify the owner.** State the monitor, atomic field, immutable object, worker or database that owns the transition. Verify that every participant refers to that same owner.
4. **Mark the decision point.** For a successful compare-and-set, the change takes effect at that operation. For a locked mutation, identify the step inside the critical section at which the effect can be treated as having occurred. This is the linearization point.
5. **Check failure and cancellation.** Can an exception leave only half the fields changed? Can an interrupted waiter release a lock it never acquired? Can a retried atomic update duplicate an external action?
6. **Check deployment scope.** A Spring singleton can be called by many request threads. A monitor on that bean protects only callers using that object. It cannot coordinate other application contexts, different replicas or direct database writers.

### 7.2 Diagnose stalled progress

Capture several thread snapshots separated in time under an approved diagnostic procedure. Look for owners, requested locks and repeated stacks. A platform thread in BLOCKED is typically waiting to enter an intrinsic monitor. A thread waiting on a ReentrantLock may instead appear as WAITING or TIMED_WAITING through parking. A thread can also wait legitimately for work.

A cycle in the wait-for graph is stronger evidence than a single large count of waiting threads. ThreadMXBean.findDeadlockedThreads can inspect platform-thread cycles involving monitors and supported ownable synchronizers. The narrower findMonitorDeadlockedThreads covers monitor cycles. ThreadMXBean excludes virtual threads, so a null result cannot clear a virtual-thread service of every possible deadlock. Use virtual-thread-aware dumps and application traces as appropriate.

Also inspect active workers, queue depth, oldest queued task, connection pool waits, lock hold duration and downstream deadlines. A service with low CPU and no progress may have saturated a scarce resource. Distinguish that from high CPU spent retrying without useful progress.

### 7.3 Verification strategy

| Test | What it can establish | What remains |
|---|---|---|
| Forced interleaving with latches | A specific harmful schedule is reachable or a specific output is preserved | Other possible schedules |
| Invariant checks under repeated contention | Violations observed under a workload | Rare compiler, CPU or timing behaviors |
| Dedicated memory-model stress harness such as jcstress | The outcomes observed for carefully isolated actors | A proof that an unobserved result is forbidden |
| JMM argument and ownership review | Why a guarantee follows from documented rules | Whether the real implementation follows every assumption |

Avoid printing inside a race demonstration. Shared logging can serialize activity and change scheduling. Queue handoffs, latches, thread creation and joins can also introduce edges accidentally. A test for weak publication must distinguish the synchronization used to collect results from the handoff under investigation.

### 7.4 Java 8 through Java 25

The monitor, volatile, final-field and start/join rules in this chapter apply to both Java 8 and Java 25. Java 8 has the atomic classes, CountDownLatch, Future and ReentrantLock. The newer examples use records, collection copy factories, virtual threads and try-with-resources for executors. On Java 8 use ordinary immutable classes, defensive copies, platform executors and explicit shutdown. Switching to virtual threads changes scheduling and capacity, while the shared-state correctness proof remains the same.

## 8. Interview questions and answers

### 1. Is happens-before the same as wall-clock order?

No. It is an ordering relation derived from program order and defined synchronization. Two requests may execute seconds apart on different workers without the application establishing the handoff it needs. Identify the synchronization edge rather than relying on timestamps.

### 2. Does volatile make an object thread-safe?

It protects the publication and observation of the field itself. Earlier initialization writes can become visible through a volatile reference. Changes made later to the referenced object's mutable state still require a protocol. A volatile reference to a mutable HashMap does not make concurrent structural updates safe.

### 3. Why does volatile count++ lose updates?

Each caller reads, computes and writes. Two callers can read 7, each compute 8 and each write 8. Use incrementAndGet for an independent counter or guard the complete transition if the counter must stay consistent with another field.

### 4. Can a correctly synchronized program still have a race condition?

Yes. An individually synchronized contains call followed by a separately synchronized add can interleave with another caller doing the same thing. The business invariant requires an atomic insert-if-absent or a common lock spanning the decision and update.

### 5. Is a synchronized setter enough if the getter only reads?

No. The unlock-to-lock edge requires a corresponding acquisition of the same monitor or another valid publication mechanism. A plain getter may race with the writer. For a simple replacement, a volatile field may be sufficient. For related fields, return one immutable snapshot or read under the same lock.

### 6. What does final guarantee that volatile does not?

A final field normally cannot be reassigned after construction and receives special initialization guarantees for properly constructed objects. A volatile field can be reassigned repeatedly and provides ordering for those handoffs. A useful combination is a volatile reference to an object with final immutable components.

### 7. Why does wait need a loop if notifyAll was called?

Another waiter may take the resource before this waiter reacquires the lock. Spurious wakeups are permitted too. The predicate guarded by the lock determines whether it is safe to proceed. Notification only gives waiters an opportunity to check again.

### 8. Can interrupt stop a thread blocked on synchronized entry?

An interrupt cannot abort intrinsic monitor acquisition. The interrupt status can remain set while the thread waits. Use an interruptible explicit lock when cancellation during acquisition is a requirement. Object.wait is different because it can throw InterruptedException after reacquiring its monitor.

### 9. What happens if an exception leaves a synchronized block?

The JVM releases the monitor. Business state changed before the exception can remain changed. For a transfer, compute and validate both resulting balances before writing either one. External effects require separate recovery and transactional design.

### 10. Can lock ordering eliminate every deadlock?

A consistent total order prevents circular waits among the resources that follow that order. It cannot constrain an unknown callback, a database lock acquired elsewhere or a task waiting for a queued dependency. Review the entire dependency graph and avoid holding local locks across external calls.

## 9. Production scenarios

### 1. A configuration refresh occasionally mixes two policy versions

**Assumption.** Separate volatile fields hold a rate and its effective date. Capture the version that supplied each value. If a reader can straddle a refresh, replace both fields with one immutable policy and read its volatile reference once per decision. If every request must switch at the same business instant across replicas, define the effective-time and coordination policy separately.

### 2. A service still oversells after adding synchronized

**Assumption.** Three replicas each synchronize on their local inventory service. Move the decision to the authoritative store. A conditional update can decrement inventory only when remaining stock is positive. Check the affected row count and couple that transition with the reservation record in a transaction. Use a unique request identifier so a retry after a lost response cannot claim a second unit.

### 3. Cancellation sets a flag but a worker never exits

**Assumption.** The flag is volatile and the worker is blocked waiting for input. A visibility guarantee matters only when the worker performs the read. Use an interruptible wait, a bounded deadline or a supported resource-close mechanism. Preserve interrupt status when translating an interruption and verify cleanup on the cancellation path.

### 4. An endpoint stalls after a metrics callback is introduced

**Assumption.** One path holds a cache lock and enters the metrics registry. Another holds the registry lock and calls back into the cache. Confirm the owner cycle from thread snapshots. Capture a small immutable metrics value under the cache lock and publish it after release. Decide whether a slightly stale measurement is acceptable. If events must never be lost, design an explicit durable handoff.

## 10. Solved problems

### Problem 1 — Reproduce a lost update and repair it

**Requirement.** Demonstrate that two increments of a volatile counter can leave the result at 1. Produce the same failure on demand without relying on chance. Then implement an exact independent counter.

**Approach.** Expand increment into read and write phases. A latch ensures both workers have captured the initial value before either can store its result. Compare this with AtomicInteger.incrementAndGet. The latch coordinates the demonstration rather than protecting the update.

**Complete program — LostUpdate.java**

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class LostUpdate {
    private volatile int broken;
    private final AtomicInteger correct = new AtomicInteger();
    private final CountDownLatch bothRead = new CountDownLatch(2);

    int increment() throws InterruptedException {
        int before = broken;
        bothRead.countDown();
        if (!bothRead.await(10, TimeUnit.SECONDS))
            throw new AssertionError("second worker missing");
        broken = before + 1;
        return correct.incrementAndGet();
    }

    public static void main(String[] args) throws Exception {
        var test = new LostUpdate();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(test::increment);
            var b = pool.submit(test::increment);
            int first = a.get(15, TimeUnit.SECONDS);
            int second = b.get(15, TimeUnit.SECONDS);
            if (test.broken != 1 || test.correct.get() != 2 ||
                    Math.min(first, second) != 1 || Math.max(first, second) != 2)
                throw new AssertionError();
            System.out.println("volatile=" + test.broken + " atomic=" + test.correct.get());
        }
    }
}
```

**Walkthrough.** A reads zero and waits. B reads zero and opens the latch. Both now write one. The atomic increments have distinct effects and return 1 and 2 in either order. Future.get brings completion and worker exceptions back to main. The printed result is always `volatile=1 atomic=2` on successful completion.

**What the result proves.** This is a legal interleaving of the read and write operations making up an increment. It demonstrates a lost update without requiring stale reads or unusual hardware. A one-worker executor could never reach the second participant while the first waits. The timeout exposes that test configuration error.

**Cost and limits.** The two-worker demonstration uses constant storage. For an independent counter each successful increment performs one logical update. Actual contention cost depends on the implementation and schedule. AtomicInteger wraps on integer overflow. A financial sequence or bounded inventory needs explicit overflow and conditional-update rules.

### Problem 2 — Transfer funds without a lock-order cycle

**Requirement.** Move positive integer cents between two in-memory accounts. Reject an insufficient balance. Preserve the combined balance, including when the recipient would overflow. Opposing transfers must use the same lock order. This simulation assumes one canonical Account object per immutable ID.

**Approach.** Reject self-transfers and equal IDs. Acquire the lower-ID account's private guard first regardless of payment direction. Check funds and compute the new recipient balance with checked arithmetic before modifying either account. Restrict the critical section to local operations.

**Complete program — OrderedTransfer.java**

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class OrderedTransfer {
    static final class Account {
        private final long id;
        private final Object guard = new Object();
        private long cents;

        Account(long id, long cents) {
            if (cents < 0) throw new IllegalArgumentException("negative balance");
            this.id = id;
            this.cents = cents;
        }

        long balance() {
            synchronized (guard) { return cents; }
        }
    }

    static boolean transfer(Account from, Account to, long amount) {
        if (amount <= 0 || from.id == to.id)
            throw new IllegalArgumentException("amount or account");
        Account first = from.id < to.id ? from : to;
        Account second = first == from ? to : from;
        synchronized (first.guard) {
            synchronized (second.guard) {
                if (from.cents < amount) return false;
                long credited = Math.addExact(to.cents, amount);
                from.cents -= amount;
                to.cents = credited;
                return true;
            }
        }
    }

    static int repeat(Account from, Account to, CountDownLatch start)
            throws InterruptedException {
        start.await();
        for (int i = 0; i < 10_000; i++)
            if (!transfer(from, to, 1)) throw new AssertionError("unexpected refusal");
        return 10_000;
    }

    public static void main(String[] args) throws Exception {
        var a = new Account(10, 10_000);
        var b = new Account(20, 10_000);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var forward = pool.submit(() -> repeat(a, b, start));
            var reverse = pool.submit(() -> repeat(b, a, start));
            start.countDown();
            if (forward.get(15, TimeUnit.SECONDS) + reverse.get(15, TimeUnit.SECONDS)
                    != 20_000) throw new AssertionError();
        }
        if (transfer(a, b, 10_001)) throw new AssertionError("overdraft");
        var full = new Account(30, Long.MAX_VALUE);
        try {
            transfer(a, full, 1);
            throw new AssertionError("overflow accepted");
        } catch (ArithmeticException expected) {
            if (full.balance() != Long.MAX_VALUE) throw new AssertionError();
        }
        if (a.balance() != 10_000 || b.balance() != 10_000)
            throw new AssertionError("balance changed");
        System.out.println("A=" + a.balance() + " B=" + b.balance());
    }
}
```

**Walkthrough.** A transfer from 20 to 10 still locks 10 before 20. One worker may wait at the first guard, but neither worker can hold 20 while waiting for 10. With a strict total order every additional acquired ID must be greater than the previous one. A cycle would require a strictly increasing sequence to return to its start, which is impossible.

Each worker can spend its full initial 10,000 cents even if the opposite worker has not yet started. The final balances return to 10,000 each. An overdraft returns false. The failed overflow check occurs before the debit, so the source remains intact.

**Subtle read case.** Two separately synchronized balance calls can observe different moments while transfers are active. To report a consistent pair, hold both locks in the same global order for the whole read. This test reads after both futures complete. The timed gets are diagnostic bounds. They cannot break an intrinsic monitor deadlock, and executor close can wait for unfinished work. The safety argument comes from the lock order.

**Cost and limits.** Constant arithmetic and auxiliary space per transfer, plus potentially unbounded lock wait. Real account IDs must resolve to the same owner on every path. Separate objects representing the same account break this premise. In-memory locks provide neither durable recovery nor coordination across JVMs. A payment ledger needs transactional persistence, idempotency and reconciliation.

### Problem 3 — Detect a deadlock and release both participants

**Requirement.** Construct a controlled lock cycle between two platform threads, identify both using ThreadMXBean, then end the experiment without leaving either thread blocked. Run only as a standalone lab.

**Approach.** Each worker acquires a different ReentrantLock. A two-party latch prevents either worker from requesting its second lock too early. Each then calls lockInterruptibly on the other's lock. A separate main thread inspects the wait graph. The cleanup path interrupts both workers and waits for termination.

**Complete program — DeadlockLab.java**

```java
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

public class DeadlockLab {
    static void worker(ReentrantLock first, ReentrantLock second,
                       CountDownLatch held) {
        first.lock();
        try {
            held.countDown();
            held.await();
            second.lockInterruptibly();
            try {
                // During cleanup the other worker may already have released its lock.
            } finally {
                second.unlock();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            first.unlock();
        }
    }

    static boolean contains(long[] ids, long id) {
        return ids != null && Arrays.stream(ids).anyMatch(x -> x == id);
    }

    public static void main(String[] args) throws InterruptedException {
        var bean = ManagementFactory.getThreadMXBean();
        if (!bean.isSynchronizerUsageSupported())
            throw new UnsupportedOperationException("synchronizer monitoring unavailable");
        var left = new ReentrantLock();
        var right = new ReentrantLock();
        var held = new CountDownLatch(2);
        var a = Thread.ofPlatform().daemon().name("left-first")
                .unstarted(() -> worker(left, right, held));
        var b = Thread.ofPlatform().daemon().name("right-first")
                .unstarted(() -> worker(right, left, held));
        boolean detected = false;
        try {
            a.start();
            b.start();
            if (!held.await(5, TimeUnit.SECONDS)) throw new AssertionError("startup");
            long start = System.nanoTime();
            while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                long[] ids = bean.findDeadlockedThreads();
                if (contains(ids, a.threadId()) && contains(ids, b.threadId())) {
                    detected = true;
                    break;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
        } finally {
            a.interrupt();
            b.interrupt();
            a.join(5000);
            b.join(5000);
        }
        if (!detected || a.isAlive() || b.isAlive() || left.isLocked() || right.isLocked())
            throw new AssertionError("detection or cleanup failed");
        System.out.println("cycle detected, both locks released");
    }
}
```

**Walkthrough.** The latch opens only when left and right have different owners. Neither participant can acquire the second lock while the first remains held by its peer. The monitor thread checks for both specific IDs. The brief park spaces out diagnostic requests. The latch and lock ownership establish the cycle, independently of that delay.

During cleanup, interruption can end a pending interruptible acquisition. A worker releases only the locks it successfully acquired. If one worker releases first, the other may briefly acquire both before exiting. The final checks require both workers to have terminated and both locks to be available. Daemon status is a last safeguard for the disposable lab, not the cleanup mechanism.

**Limits and cost.** The lab holds two lock objects and two workers. The management operation examines JVM-wide state and can be expensive. Do not put it on a request path or run it continuously at the example's polling interval. The test deliberately uses platform threads. An equivalent cycle consisting of virtual threads would not be covered by this detection API. Interrupting arbitrary production workers is unsafe without a cancellation and state-recovery contract.

### Compile and run on JDK 25

```powershell
javac --release 25 -Xlint:all -Werror StartJoin.java RoutingSnapshot.java LostUpdate.java OrderedTransfer.java DeadlockLab.java
java StartJoin
java RoutingSnapshot
java LostUpdate
java OrderedTransfer
java DeadlockLab
```

Expected console output in order on a JVM with ownable synchronizer monitoring

```text
result=42
1/A/100 -> 2/B/900
volatile=1 atomic=2
A=10000 B=10000
cycle detected, both locks released
```

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| Visibility | Draw the writer, handoff and reader. Name the same field or monitor on both sides. |
| Atomicity | Identify the complete business decision that must appear indivisible. |
| Volatile | Publishes prior writes. Compound read-modify-write operations can interleave. |
| Final | Protect construction, prevent early escape and inspect mutable components. |
| Synchronized | Same monitor, every access path, bounded critical section. |
| Wait and notify | Guard a durable condition and recheck it in a loop. |
| Snapshot | Read one immutable version once per business operation. |
| Deadlock | Draw owners and waits, then prevent the cycle through global ordering. |
| Multi-replica service | Put the invariant at the shared authoritative owner. |

**Interview-ready answer to the opening incident**

“Two callers can read one remaining seat before either updates it. The visible counter can reach zero even though both confirmations succeeded. I would combine the positive check and decrement into one transition. In one JVM a shared lock or conditional atomic update can do that. With several replicas I would enforce it at the shared store, link the reservation to the inventory change transactionally and deduplicate retries by request ID. I would test both the final stock and the number of successful reservations.”

## 12. References

- [Java Language Specification §17.4](https://docs.oracle.com/javase/specs/jls/se25/html/jls-17.html#jls-17.4) defines synchronization order, happens-before, data races and sequential consistency. [§17.5](https://docs.oracle.com/javase/specs/jls/se25/html/jls-17.html#jls-17.5) covers final fields and [§17.7](https://docs.oracle.com/javase/specs/jls/se25/html/jls-17.html#jls-17.7) covers long and double accesses.
- [Class initialization in JLS §12.4.2](https://docs.oracle.com/javase/specs/jls/se25/html/jls-12.html#jls-12.4.2), [Object.wait and notification](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Object.html) and [Thread](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Thread.html) explain initialization, waiting, starting and joining.
- The [java.util.concurrent package](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/package-summary.html), [CountDownLatch](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CountDownLatch.html), [Future](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Future.html) and [AtomicInteger](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/atomic/AtomicInteger.html) document handoffs and atomic operation contracts.
- [ThreadMXBean](https://docs.oracle.com/en/java/javase/25/docs/api/java.management/java/lang/management/ThreadMXBean.html) explains platform-thread deadlock detection. The [Java 25 virtual threads guide](https://docs.oracle.com/en/java/javase/25/core/virtual-threads.html) covers scheduling and remaining pinning cases. See also the [JDK 24 monitor change](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html).

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B02 — Garbage collection and tuning](B02-garbage-collection-and-tuning.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B03 generated.** Continue to [B04 — Concurrent collections and synchronization](B04-concurrent-collections-and-synchronization.md) (P0). Reading progress is tracked independently.

**Verification.** All five standalone programs extracted from the chapter compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror`. Each ran ten times in separate JVMs and produced the expected output. DeadlockLab checked worker termination and lock release on every run. These checks exercise the stated scenarios. They do not exhaust possible schedules or replace the happens-before arguments. No production service or distributed store was used.
