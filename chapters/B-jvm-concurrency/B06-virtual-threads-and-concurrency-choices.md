# B06 — Virtual threads and concurrency choices

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · B03 introduced visibility and locks, B04 covered resource limits and B05 separated waiting from cancellation. The examples restate the relevant contracts.
- **Environment** · JDK 25, standard library only. Five programs use permanent APIs. A sixth, optional program uses the **Java 25 preview** of structured concurrency. The monitor experiment also runs on JDK 21.
- **Audience** · Senior backend developers, technical leads and architects choosing how a service should execute concurrent work.

By the end, you should be able to explain mounting and pinning, estimate useful concurrency, bound a large fan-out, choose between explicit parameters and scoped context, and defend a platform-thread, virtual-thread or reactive design using measurable constraints.

[Fundamentals](#3-fundamentals) · [Scheduling](#4-internal-mechanics) · [Programs](#5-implementation) · [Design choices](#6-alternatives-and-trade-offs) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A catalog endpoint spends 4 ms of CPU time and about 96 ms waiting for a provider per request. It runs on four effective CPU cores with a pool of 32 platform workers. The target is 600 successful requests per second. Would switching to virtual threads solve the capacity problem?

Start with three estimates. Assume steady traffic, one provider call per request, no retries and no queueing in the measured service times.

| Quantity | Calculation | Interpretation |
|---|---|---|
| Average active requests needed | 600/s × 0.100 s = 60 | A pool of 32 blocking workers is too small for this model. |
| CPU demand | 600/s × 0.004 s = 2.4 CPU-seconds/s | The workload consumes about 60% of four cores before other costs. |
| Average active provider calls needed | 600/s × 0.096 s = 57.6 | A provider cap of 40 would prevent the target even if Java could start unlimited threads. |

With 40 provider slots, the idealized ceiling is about 417 calls/s. With adequate provider capacity, both a larger platform pool and virtual threads deserve consideration. A virtual thread per request can keep straightforward blocking code practical at much higher concurrency. It does not eliminate the 96 ms wait or add CPU capacity.

**The key distinction is between a task waiting and a platform thread being occupied by that wait.** Virtual threads can separate those costs for many blocking operations. The request still has a lifetime, references, deadlines and downstream obligations.

## 3. Fundamentals

### 3.1 Platform threads, virtual threads and carriers

A platform thread is a Java Thread typically backed by an operating-system thread for its lifetime. A virtual thread is also a Java Thread. The JDK schedules its execution on a platform thread called a **carrier**. The operating system schedules the carriers.

| Property | Platform thread | Virtual thread in Java 25 |
|---|---|---|
| Scheduling | Typically an OS-managed thread | JDK-managed task execution on a carrier |
| Waiting | A blocking operation can occupy the associated OS thread | Many supported waits let the virtual thread unmount |
| Lifetime | Often reused as a worker | Usually created for one task |
| Stack resources | Native stack reservation and commitment depend on the runtime | Suspended Java stack data can reside in heap chunks that grow as needed |
| Thread identity | Represents the platform thread | Remains the same Java Thread across mounts, even if the carrier changes |
| JVM exit | A live non-daemon thread can keep the JVM running | Always a daemon thread |
| Primary constraint | Native resources, scheduling and available CPU | Live task state, scheduler capacity, CPU and external resources |

A virtual thread has its own interrupt status, thread-local values and stack trace. Calling Thread.currentThread inside its body returns that virtual thread. A library normally does not need to know which carrier is executing it. Do not key request state by an OS thread ID.

**Concurrency** counts tasks with overlapping lifetimes. **Parallelism** concerns how many tasks execute at the same instant. Ten thousand virtual threads waiting on sockets can coexist on a machine with eight cores. That machine cannot simultaneously execute ten thousand independent CPU-heavy Java loops.

### 3.2 Creating and owning tasks

```java
// Illustrative Java 21+ alternatives. Each line launches a separate task.
Thread a = Thread.startVirtualThread(() -> refresh());
Thread b = Thread.ofVirtual().name("catalog-refresh").start(() -> refresh());
Thread c = Thread.ofPlatform().name("catalog-worker").start(() -> refresh());
```

A builder's unstarted method creates a Thread without starting it. A direct invocation of run is not a substitute for start. For a virtual thread, calling run directly does nothing. Use start and join for simple controlled lifetimes or a per-task executor when results, failures and cancellation handles matter.

Executors.newVirtualThreadPerTaskExecutor starts a new virtual thread for each submitted task. It has no built-in maximum in-flight task count. Its close method waits for termination. A timed Future.get inside a try-with-resources block can therefore time out before the enclosing method actually returns if another task continues running. An application-owned executor should be closed by its owner.

Virtual threads are daemon threads. Starting one and returning from main without waiting can lose unfinished work when the JVM exits. In a service, a process shutdown can also end accepted in-memory jobs. A successful submission is not a durable acknowledgment.

### 3.3 Which work benefits?

| Workload | Initial hypothesis | Reason to reconsider |
|---|---|---|
| Many independent blocking HTTP calls | Virtual thread per admitted operation | A downstream cap, slow connection pool or unbounded fan-out can dominate. |
| Image transformation or compression | Bounded CPU executor sized from effective CPUs | Native libraries may already parallelize internally. |
| Existing event-driven streaming pipeline | Retain the non-blocking pipeline where it fits | Blocking adapters must be isolated from event-loop threads. |
| Small sequential maintenance job | Direct call or a small scheduled executor | Concurrency adds coordination without shortening dependencies. |
| Request with independent read-only lookups | Controlled fan-out with a shared deadline | Each extra branch increases downstream load and failure exposure. |

Cheap blocking helps when there is independent work to execute while a task waits. A sequence of three dependent database calls still has three waits. If one call needs the preceding result, changing thread type cannot make those dependencies disappear.

### 3.4 Version map for interviews

| Release | Relevant status |
|---|---|
| Java 8 | Platform-thread pools, Future and CompletableFuture. No virtual threads, ScopedValue or Flow API. |
| Java 9 | Flow introduced standard publisher, subscriber, subscription and processor interfaces. |
| Java 19 and 20 | Virtual threads in preview. Structured concurrency in incubator modules. |
| Java 21 | Virtual threads permanent. Scoped values and structured concurrency in preview. Blocking while holding a monitor can pin a carrier. |
| Java 24 | JEP 491 changes monitor handling so ordinary synchronized blocking can unmount. VirtualThreadSchedulerMXBean becomes available. |
| Java 25 | ScopedValue permanent. StructuredTaskScope is still preview, with the Java 25 open and Joiner API. |

For Java 8 targets, use a bounded platform executor for blocking tasks, compose asynchronous clients where useful, and propagate immutable request parameters explicitly. When discussing a migration, identify the deployed runtime before applying a Java 21 pinning remedy to Java 25.

## 4. Internal mechanics

### 4.1 Mount, park, unmount and resume

```text
Conceptual timeline, one possible schedule

carrier 1     [request A runs] [request B runs] [other work]
carrier 2     [other work....................] [A resumes]
request A      parse → socket read waits ─────→ decode → return
request B                       compute → wait
```

1. The scheduler selects a runnable virtual thread and mounts it on an available carrier.
2. Request A executes ordinary Java code. While executing, it occupies the carrier just as other computation would.
3. A supported blocking operation cannot finish immediately. The runtime can suspend A, preserving the continuation needed to resume its Java execution, and free the carrier.
4. A readiness event or other wakeup makes A eligible to run. Eligibility does not guarantee immediate execution.
5. The scheduler mounts A again, potentially on a different carrier. Execution continues from the waiting operation. The Java Thread identity and its local state remain associated with A.

OpenJDK uses a dedicated work-stealing scheduler for virtual threads. Treat its policy as an implementation detail. It is distinct from the common ForkJoinPool commonly used by CompletableFuture async methods without an explicit executor. A virtual thread calling supplyAsync does not automatically place that supplier on another virtual thread.

Do not rely on equal time slices among CPU-intensive virtual threads. A long computation that never blocks can occupy a carrier for a long time. For independent heavy calculations, control CPU parallelism separately and measure scheduler delay under realistic load.

### 4.2 Four delays that look similar in a dashboard

| Delay | What is occupied? | What to inspect |
|---|---|---|
| Supported blocking wait | A live virtual task and its retained state. Its carrier can run other work. | Dependency latency, number of waiters and request lifetime |
| Pinning during a blocking operation | The virtual thread cannot unmount and the carrier remains occupied. | Runtime version, native or foreign frames and JFR pinned events |
| Lock contention | Many callers need a resource held by another task. | Owner stack, wait duration, critical-section boundaries |
| CPU saturation | Runnable work competes for execution capacity. | CPU quota, runnable backlog, hot methods and throttling |

Not every operation that blocks a carrier is reported as a virtual-thread pinning event. Some operating-system operations, including some file-system calls, can occupy a platform thread. HotSpot can compensate for certain blocking operations with additional carriers. This is implementation-dependent and cannot be treated as a general capacity guarantee.

### 4.3 Java 21 versus Java 25 monitor behavior

```java
// Illustrative shared monitor
synchronized (client) {
    return client.fetch(id);
}
```

**On Java 21**, a virtual thread that blocks inside a synchronized region can pin its carrier. If many different monitors are held across blocking operations, enough carriers can be occupied to delay unrelated runnable tasks. A shared monitor also serializes callers.

**On Java 25**, ordinary monitor ownership no longer forces this pinning behavior. JDK 24 introduced the change. A virtual thread waiting on supported I/O inside synchronized can release its carrier while still owning the monitor. Other tasks needing that same monitor must still wait. A virtual thread executing a native method or foreign function can still be pinned.

If fetch takes 100 ms and every call needs the same exclusive monitor for the entire operation, that protected path can handle at most about ten calls/s before overhead. Freeing carriers helps unrelated work. It cannot admit another owner into the protected region.

First determine whether the client actually requires serialized access. If only a small configuration read needs protection, capture an immutable value under the lock and perform independent I/O afterward. Do not move I/O outside a lock if it would break a protocol that truly requires exclusive use. In that case, consider a bounded pool of independent clients.

### 4.4 Resource pools and admission limits

A thread pool used for blocking work often served two roles in an older service. It reused expensive platform threads and incidentally limited concurrency. Moving to virtual threads can remove both restrictions at once. Preserve the second role explicitly wherever it represents a real resource limit.

```text
request admission       outstanding requests, deadlines, tenant fairness
       ↓
virtual thread          one logical task and its request state
       ↓
provider permits        maximum simultaneous calls from this process
       ↓
connection pool         sockets or database sessions actually available
       ↓
external service        total quota shared with replicas and retries
```

Distinguish five quantities.

- **Admitted tasks** include both running and waiting tasks that the service owns.
- **Provider permits** limit operations inside a particular protected interval.
- **Connection capacity** limits usable connections. A multiplexed protocol can support several operations per connection.
- **Rate limits** constrain arrivals over time. A concurrency limit alone cannot enforce requests per second.
- **Deadlines** bound useful waiting. Expired tasks can continue consuming resources if cancellation is ineffective.

Consider 20 database connections held for 50 ms each. The idealized throughput ceiling is 20 / 0.05 = 400 operations/s. If 600/s arrive, a backlog can grow by roughly 200/s. After 30 seconds that is about 6,000 pending operations. With 64 KiB of retained state per pending operation, that accounts for roughly 375 MiB before other overhead.

The remedy is a combination of admission, efficient use of the actual resource and explicit overload behavior. A second semaphore duplicating a connection pool's limit may add a redundant queue. It can still be useful when one workload needs a smaller share, a shorter wait or an independent refusal policy. State which problem it solves.

### 4.5 ThreadLocal and ScopedValue

A ThreadLocal belongs to the current Java thread. Virtual threads support it. In a per-task design, a fresh thread does not reuse a previous task's ordinary thread-local value. A ThreadLocal cache that formerly kept one expensive object per platform worker can now allocate one per request.

For example, 10,000 simultaneous tasks each initializing a 32 KiB scratch buffer can hold approximately 312.5 MiB of payload. Their carriers might number only a few dozen. The lifetime and count of the logical tasks determine that cost. A long blocked wait can extend the lifetime of a thread-local value.

| Mechanism | Appropriate use | Boundary |
|---|---|---|
| Explicit immutable parameter | A few collaborators need the value | Clear dependency visible in the signature |
| ThreadLocal | Thread-confined mutable state or integration with an existing library | Manage mutation, cleanup and memory cost. No automatic transfer to arbitrary tasks. |
| InheritableThreadLocal | Selected values inherited when a child thread is created | Creation-time inheritance can share a mutable object. Existing pool workers are not recreated per submission. |
| ScopedValue | Read-only contextual binding with a bounded dynamic lifetime | Nested scopes can rebind. The referenced value must itself be safe. |
| Explicit context in a reactive pipeline | Context must follow a logical subscription across callbacks | Follow the selected framework's propagation contract. |

A ScopedValue key is typically private and static final. ScopedValue.where creates a binding for the dynamic extent of run or call. A nested binding can temporarily shadow it. Normal return or an exception restores the previous binding. A binding does not make a mutable object immutable.

An unrelated executor submission does not automatically inherit a scoped binding. Pass the context explicitly or bind it within the submitted task. A Java 25 structured task scope supports inheritance of captured scoped-value bindings by its forked subtasks. The context API is permanent in 25. The structured concurrency API still requires preview flags.

## 5. Implementation

Save the named Java blocks in individual files in an empty directory. All checks run without enabling assertions. The five permanent examples compile together. Keep StructuredQuote.java separate unless compiling with preview enabled.

### 5.1 Minimal program — VirtualIdentity.java

Run work on a named virtual thread. Verify that a blocking wait preserves the logical thread identity. Also verify that the main thread remains a platform thread when using the ordinary java launcher.

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public class VirtualIdentity {
    public static void main(String[] args) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var task = new FutureTask<String>(() -> {
            Thread before = Thread.currentThread();
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("gate");
            if (before != Thread.currentThread() || !before.isVirtual() ||
                    !before.isDaemon()) throw new AssertionError("identity");
            return before.getName();
        });
        Thread worker = Thread.ofVirtual().name("catalog-lookup").start(task);
        try {
            if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("start");
            if (Thread.currentThread().isVirtual()) throw new AssertionError("main");
        } finally {
            release.countDown();
        }
        String name = task.get(5, TimeUnit.SECONDS);
        worker.join();
        if (!name.equals("catalog-lookup")) throw new AssertionError(name);
        System.out.println(name + " virtual=true daemon=true");
    }
}
```

**Output** · `catalog-lookup virtual=true daemon=true`. The FutureTask transports a worker failure back to the main thread. A join waits for termination but does not rethrow a worker exception. The identity check establishes the Java Thread seen by application code. It does not establish that a carrier change occurred. The gate could already be open by the time the worker calls await.

### 5.2 Enterprise example — TenantContext.java

A service reads a tenant ID at an authentication boundary. An internal audit method needs the tenant and a request ID. An administrative sub-operation must temporarily change the tenant and restore the outer context even when the operation fails.

```java
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class TenantContext {
    record Context(String tenant, String requestId) {}
    private static final ScopedValue<Context> CURRENT = ScopedValue.newInstance();

    static String auditKey() {
        var ctx = CURRENT.get();
        return ctx.tenant() + "/" + ctx.requestId();
    }

    static String request(Context incoming) throws Exception {
        return ScopedValue.where(CURRENT, incoming).call(() -> {
            String original = auditKey();
            try {
                ScopedValue.where(CURRENT, new Context("admin", incoming.requestId()))
                        .run(() -> {
                            if (!CURRENT.get().tenant().equals("admin"))
                                throw new AssertionError();
                            throw new IllegalStateException("audit unavailable");
                        });
                throw new AssertionError("missing failure");
            } catch (IllegalStateException ex) {
                if (!"audit unavailable".equals(ex.getMessage())) throw ex;
            }
            if (!auditKey().equals(original)) throw new AssertionError("restore");

            Context captured = CURRENT.get();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var unbound = executor.submit(() -> CURRENT.isBound());
                if (unbound.get(5, TimeUnit.SECONDS)) throw new AssertionError("implicit");
                var explicit = executor.submit(() ->
                        ScopedValue.where(CURRENT, captured).call(TenantContext::auditKey));
                return explicit.get(5, TimeUnit.SECONDS);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        String result = request(new Context("T7", "R19"));
        if (!result.equals("T7/R19") || CURRENT.isBound())
            throw new AssertionError("context leaked");
        System.out.println(result + " restored=true");
    }
}
```

**Walkthrough.** The outer binding supplies T7/R19. The nested call throws, and the outer tenant is restored during unwinding. The first independently submitted task has no binding. The second receives a captured immutable value and binds it explicitly. After request returns, CURRENT is unbound in main.

**Production boundary.** Context propagation does not authorize a tenant switch. The administrative binding is a local demonstration. Validate permissions before changing effective identity. Avoid passing secrets, mutable sessions or entire HTTP requests into long-running work. The executor belongs to the finite example. In a service, decide ownership and shutdown separately from each request.

### 5.3 Optional lab — StructuredQuote.java · Java 25 preview

Two independent read-only operations provide a price and shipping cost. Both are mandatory. They share the request's scoped currency binding. If shipping fails, the caller should receive a failure and the unfinished sibling should be asked to stop.

The Java 25 preview uses `StructuredTaskScope.open()`. The default policy waits for all subtasks to succeed or cancels the scope when one fails. The owner forks subtasks, joins and inspects successful results. Closing the scope waits for its child threads to finish. This is a lifetime boundary. It cannot forcibly terminate code that ignores interruption.

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class StructuredQuote {
    private static final ScopedValue<String> CURRENCY = ScopedValue.newInstance();

    static int quote(boolean fail, AtomicBoolean cleaned, AtomicBoolean interrupted)
            throws Exception {
        return ScopedValue.where(CURRENCY, "USD").call(() -> {
            var started = new CountDownLatch(1);
            var blocked = new CountDownLatch(1);
            try (var scope = StructuredTaskScope.open()) {
                var price = scope.fork(() -> {
                    try {
                        if (!CURRENCY.get().equals("USD")) throw new AssertionError();
                        started.countDown();
                        if (fail && !blocked.await(10, TimeUnit.SECONDS))
                            throw new AssertionError("cancellation missing");
                        return 2500;
                    } catch (InterruptedException ex) {
                        interrupted.set(true);
                        throw ex;
                    } finally {
                        cleaned.set(true);
                    }
                });
                var shipping = scope.fork(() -> {
                    if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError();
                    if (fail) throw new IllegalStateException("shipping failed");
                    return 200;
                });
                scope.join();
                return Math.addExact(price.get(), shipping.get());
            }
        });
    }

    public static void main(String[] args) throws Exception {
        var cleaned = new AtomicBoolean();
        var interrupted = new AtomicBoolean();
        int total = quote(false, cleaned, interrupted);
        if (total != 2700 || !cleaned.get()) throw new AssertionError();
        cleaned.set(false);
        try {
            quote(true, cleaned, interrupted);
            throw new AssertionError("failure lost");
        } catch (StructuredTaskScope.FailedException ex) {
            if (!(ex.getCause() instanceof IllegalStateException) ||
                    !interrupted.get() || !cleaned.get() || CURRENCY.isBound()) throw ex;
        }
        System.out.println("total=2700 sibling cleanup observed");
    }
}
```

Compile and run this file **separately on JDK 25**.

```powershell
javac --enable-preview --release 25 StructuredQuote.java
java --enable-preview StructuredQuote
```

**Expected output** · `total=2700 sibling cleanup observed`. The successful branch adds 2,500 and 200 cents. The failing branch starts the price task before shipping fails. That task uses an interruptible wait with a defensive timeout. The cleanup check occurs after the scope closes. Scope cancellation is cooperative and cannot undo an already committed external effect.

**Permanent alternative.** Use an owned ExecutorService, retain each Future, observe failures in completion order and cancel unfinished tasks in finally. B05 demonstrates this pattern. In either approach, apply downstream timeouts. The preview code is tied to Java 25 and should be rechecked against the target release before adoption.

## 6. Alternatives and trade-offs

### 6.1 Platform workers, virtual threads and reactive pipelines

| Dimension | Bounded platform pool | Virtual thread per task | Reactive pipeline |
|---|---|---|---|
| Control flow | Ordinary calls inside workers | Ordinary calls and blocking waits inside logical tasks | Signals, operators and subscription lifecycle |
| Main capacity control | Worker count, queue and rejection | Explicit admission, resource limits and deadlines | Demand, bounded buffers, operator concurrency and admission |
| Blocking dependency | Occupies a worker | Supported waits can release a carrier | Blocking on an event loop can stall unrelated subscriptions |
| CPU-heavy work | Bounded parallelism is natural | Still consumes carrier CPU while running | Needs explicit CPU scheduling and limits |
| Context | Worker reuse needs explicit cleanup | Per-task context and scoped bindings | Context follows the library's subscription rules |
| Typical fit | CPU work, limited concurrency, established worker lifecycle | High concurrency with blocking libraries and readable call stacks | Existing non-blocking stacks, incremental streams and demand-aware composition |

An Executor, a virtual thread and a reactive protocol describe different parts of a design. A reactive application can delegate a blocking adapter to a bounded virtual-thread-based component. A virtual-thread service can consume an asynchronous API. Keep the boundary visible so cancellation, flow control and failure handling survive the transition.

### 6.2 Backpressure and demand

In Java's Flow API, a subscriber requests a positive number of elements from a subscription. A compliant publisher emits at most the outstanding demand through onNext. The subscriber can replenish demand after processing. A virtual thread blocked on an ordinary method call does not by itself communicate such a demand signal upstream.

Requesting one element per subscriber can bound a handoff, but upstream components may prefetch, buffer or have many subscriptions. A subscriber that immediately schedules asynchronous processing and requests another element can recreate an unbounded backlog outside the stream. Replenish demand at the point that actually represents available capacity.

**Example decision.** A service returning a single quote through an existing blocking client may benefit from a virtual thread per request. A dashboard computing time windows over a long-lived market-data stream may benefit from a reactive model with explicit demand and cancellation. For a nightly CPU-heavy image conversion, a bounded CPU executor is a strong baseline.

## 7. Production considerations

### 7.1 Diagnose before changing the scheduler

| Observation | First hypothesis to test | Evidence |
|---|---|---|
| Many live virtual threads, low CPU, rising latency | Waiting on a saturated dependency | Connection acquisition time, permit waits, downstream spans |
| High CPU and rising runnable backlog | More CPU work than the quota can service | CPU profile, throttling, runnable estimates |
| Short requests queue behind one slow operation | Shared lock held across I/O | Lock owner stacks, hold time and critical-section review |
| Memory rises with concurrency | Request graphs, thread-local buffers or queued results retained | Allocation profiles and retained paths per active request |
| Pinned events during a native integration | A native or foreign call prevents unmounting | JFR duration, stack traces and deployment version |

JDK Flight Recorder exposes events including `jdk.VirtualThreadPinned` and `jdk.VirtualThreadSubmitFailed`. Check event settings and thresholds before interpreting the absence of events. High-volume start and end events can add substantial data. Use a bounded recording under the service's diagnostic policy.

The Java 25 JDK management interface `jdk.management.VirtualThreadSchedulerMXBean` exposes target parallelism, platform worker pool size and estimates of mounted and queued virtual threads. Some estimates can be unavailable. A queued scheduler task is different from a request parked on an application semaphore. Observing low scheduler queue depth says little about the number of requests waiting for a connection.

ThreadMXBean and Thread.getAllStackTraces do not provide a complete virtual-thread inventory. Use a virtual-thread-aware dump when investigating a possible stall. The following commands are illustrative for an authorized local process. Replace 12345 with its actual PID, use an appropriately protected output location and verify command support with the installed JDK.

```powershell
$javaProcessId = 12345
jcmd $javaProcessId Thread.dump_to_file -format=json threads.json
jcmd $javaProcessId JFR.start name=vt settings=profile duration=30s filename=vt.jfr
# After the recording completes
jfr print --events jdk.VirtualThreadPinned,jdk.VirtualThreadSubmitFailed vt.jfr
```

Thread dumps and recordings can expose sensitive paths and request data. Control access and limit retention. A single dump describes one instant. Compare several samples with workload metrics before inferring the cause.

### 7.2 A migration experiment

1. Measure the current service's offered traffic, successful throughput, p50/p95/p99, CPU, memory, queued work, connection waits, timeouts and error rate.
2. Identify which platform pools currently impose accidental concurrency limits. Replace those limits explicitly before removing the pools.
3. Keep the workload, service limits, JDK build and dependency configuration comparable. Change only the execution model initially.
4. Include warm-up, sustained traffic, a short burst, slow downstream responses and cancellation. Test recovery after the downstream service returns to normal.
5. Check that accepted work stays bounded, abandoned clients do not leave an uncontrolled task population and resource use returns to baseline. Compare throughput at equal latency and error budgets.
6. Canary the change. Retain the previous configuration if increased concurrency creates more timeouts, higher retained memory or a worse failure recovery profile.

Do not use a latch experiment or a loop sleeping for a fixed duration as evidence that one approach will deliver a particular production speedup. Those experiments demonstrate scheduling properties without modeling transport pools, TLS, remote quotas, CPU distribution or failure tails.

## 8. Interview questions and answers

### 1. Are virtual threads faster than platform threads?

A virtual thread executing the same CPU work still needs CPU time. Its main advantage is the ability to support many concurrent tasks that spend significant time waiting. Under saturation that can reduce time spent waiting for a worker. For an isolated remote call the provider's response time remains a lower bound.

### 2. Why does the JDK recommend a virtual thread per task?

Reusing virtual threads through a fixed worker pool gives up much of the simple task-lifetime model. Create a virtual thread for each admitted task, then bound the actual dependency using permits, connection limits or a controlled submission window. Reuse expensive connections and clients where their contracts allow it.

### 3. What remains on the heap when a virtual thread blocks?

The suspended Java execution state can occupy heap stack chunks. Reachable arguments, local values, thread-local state and callbacks can retain additional object graphs. A small virtual-thread object can indirectly keep a large decoded response alive. Measure memory per in-flight request under a slow dependency.

### 4. Does unmounting release locks?

No. Unmounting allows the carrier to run other work. The virtual thread can remain the owner of its monitors or explicit locks. Object.wait releases the particular monitor it waits on as part of that API's contract. An arbitrary blocking socket read does not release an application lock.

### 5. Would you replace synchronized with ReentrantLock on Java 25?

I would first identify the reason. Ordinary monitor-related pinning changed in JDK 24. ReentrantLock remains useful for interruptible acquisition, timed entry and multiple conditions. If a lock is held for the duration of an expensive call, switching lock types alone still serializes callers.

### 6. Do virtual threads remove the need for connection pools?

No. Connections consume service-side sessions, memory, sockets and transaction capacity. A virtual thread can wait cheaply for a connection while the database remains overloaded. Size the connection pool from measured database capability. Bound how many operations can wait and how long their results remain useful.

### 7. Does a virtual thread inherit its carrier's ThreadLocal values?

No. A virtual thread has its own thread-local state. A value belonging to the carrier is not automatically exposed to the mounted virtual thread. InheritableThreadLocal is a separate creation-time mechanism involving the parent and child, independent of later carrier selection.

### 8. When would you choose ScopedValue over ThreadLocal?

A scoped value fits an immutable request ID, tenant identity or locale supplied by a caller and read downstream for a bounded operation. The binding unwinds automatically. A mutable per-thread cache requires a different design. Before carrying over a thread-local cache, estimate its total cost at the new concurrency level.

### 9. Are virtual threads a replacement for reactive streams?

They address different needs. Virtual threads let blocking code scale across many waits. Reactive streams describe a demand and cancellation protocol for a sequence of items. A single-result request can favor a blocking style. A continuous stream with bounded demand, transformations and existing non-blocking clients may favor reactive composition.

### 10. What does structured concurrency add beyond launching two futures?

A task scope ties child lifetimes and a completion policy to an enclosing operation. With the Java 25 preview default policy, a failing child requests cancellation of unfinished siblings and the owner observes the failure at join. Closing the scope waits for child termination. Detached tasks require equivalent ownership and cleanup logic to be designed explicitly.

## 9. Production scenarios

### 1. The endpoint admits more work and the database slows down

**Assumption.** Moving from 50 workers to virtual threads removed the only practical admission limit. Compare active database sessions, connection waits, transaction duration and outstanding requests. Reinstate bounded admission, release connections before independent remote calls when transaction semantics permit, and reserve capacity for critical traffic. Reject or defer requests whose deadlines cannot survive the queue.

### 2. A Java 21 service shows pinned events in a legacy client

**Assumption.** The JFR stacks point to blocking I/O inside synchronized. Compare monitor hold time and the number of distinct locks. For Java 21, shorten the critical section or evaluate an explicit lock where appropriate. On Java 25 repeat the workload before retaining a workaround. If the bottleneck remains, inspect shared lock serialization and native calls separately.

### 3. Heap usage grows after converting a platform pool to virtual threads

**Assumption.** A per-worker ThreadLocal previously cached a large parser buffer. Compare the number of live tasks with buffer counts and retained paths. Replace that cache with a smaller task-local allocation or a deliberately bounded resource pool when reuse is valuable. Test cancellation, failure cleanup and the worst-case number of waiting requests. An immutable scoped binding still retains whatever object it references.

### 4. A reactive pipeline begins timing out after a blocking SDK is introduced

**Assumption.** A callback on an event loop calls a synchronous provider SDK. Confirm this with thread stacks and callback duration. Move the blocking boundary to an explicitly limited executor or adopt an asynchronous SDK. Tie demand to actual completion, cap queued work, define cancellation and propagate only necessary context. An unbounded handoff to virtual threads can hide the event-loop delay while creating a new backlog.

## 10. Solved problems

### Problem 1 — Isolate monitor pinning from lock contention

**Requirement.** Run identical Java 21-compatible bytecode on HotSpot 21 and 25. A virtual thread holds a monitor while waiting on a latch. A second, unrelated virtual thread must run to release that latch. Restrict the virtual-thread scheduler to one carrier so the effect of pinning becomes visible. The experiment must exit even when the second task cannot run in time.

**Approach.** The second thread never tries to acquire the monitor. This removes ordinary lock contention as the cause of its delay. A platform main thread waits for the outcome and supplies an emergency release in finally. The first virtual thread has a bounded wait.

**Complete program — MonitorProbe.java**

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class MonitorProbe {
    public static void main(String[] args) throws Exception {
        var monitor = new Object();
        var entered = new CountDownLatch(1);
        var signal = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = executor.submit(() -> {
                synchronized (monitor) {
                    entered.countDown();
                    boolean received = signal.await(2, TimeUnit.SECONDS);
                    if (!Thread.holdsLock(monitor)) throw new AssertionError("ownership");
                    return received;
                }
            });
            try {
                if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("start");
                var helper = executor.submit(() -> {
                    signal.countDown();
                    return Thread.currentThread().isVirtual();
                });
                boolean received = holder.get(6, TimeUnit.SECONDS);
                if (!helper.get(5, TimeUnit.SECONDS)) throw new AssertionError("helper");
                System.out.println("signal before timeout=" + received);
            } finally {
                signal.countDown();
            }
        }
    }
}
```

**Run in PowerShell.** Compile once with JDK 25 targeting Java 21. Set JDK21 and JDK25 to your local JDK root directories before running the commands.

```powershell
& "$env:JDK25/bin/javac" --release 21 MonitorProbe.java
& "$env:JDK21/bin/java" '-Djdk.virtualThreadScheduler.parallelism=1' '-Djdk.virtualThreadScheduler.maxPoolSize=1' MonitorProbe
& "$env:JDK25/bin/java" '-Djdk.virtualThreadScheduler.parallelism=1' '-Djdk.virtualThreadScheduler.maxPoolSize=1' MonitorProbe
```

**Expected interpretation.** Under this specific one-carrier configuration on Java 21, the waiting holder pins the carrier. The helper ordinarily runs only after the two-second wait expires, so the holder reports false. On Java 25 the holder can unmount while retaining its monitor. The helper can run and signal, so the holder normally reports true.

**Control.** With more carriers the helper may run on Java 21 too. If the helper itself required the held monitor, it would have to wait on both versions. A busy machine can miss a timed deadline for unrelated reasons. Treat the result as an observation about the configured runtimes. These scheduler properties are experimental controls for this lab, not recommended production tuning values.

**Cost.** The experiment uses two virtual tasks, two latches and one monitor. Runtime is dominated by scheduling and the intentional bounded wait. It measures no application throughput.

### Problem 2 — Bound outstanding work and active provider calls separately

**Requirement.** Fetch results for a batch of IDs. Allow a maximum of four submitted but uncollected tasks per batch, with a provider limit of two shared by callers of the same client. Preserve input order even if calls finish out of order. On failure stop submitting and request cancellation of outstanding work.

**Approach.** Use a sliding submission window. Submit up to four tasks, take the next completed result and replace that slot with one new task. Keep a semaphore on the client instance, separate from each batch's executor. Store the input position with the result.

**Complete program — WindowedFetch.java**

```java
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class WindowedFetch {
    record Result(int index, String value) {}

    private static final int WINDOW = 4;
    private final Semaphore permits = new Semaphore(2);
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();

    private Result lookup(int index, String id) throws InterruptedException {
        permits.acquire();
        try {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            if (id.isBlank()) throw new IllegalArgumentException("blank ID");
            Thread.sleep(index % 2 == 0 ? 4 : 1);
            return new Result(index, "ok-" + id);
        } finally {
            active.decrementAndGet();
            permits.release();
        }
    }

    List<String> fetch(List<String> input)
            throws InterruptedException, ExecutionException, TimeoutException {
        var ids = new ArrayList<>(input);
        var answers = new String[ids.size()];
        var pending = new HashSet<Future<Result>>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var done = new ExecutorCompletionService<Result>(executor);
            int next = 0;
            try {
                while (next < ids.size() || !pending.isEmpty()) {
                    while (next < ids.size() && pending.size() < WINDOW) {
                        int i = next++;
                        pending.add(done.submit(() -> lookup(i, ids.get(i))));
                    }
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new TimeoutException("batch");
                    var finished = done.poll(left, TimeUnit.NANOSECONDS);
                    if (finished == null) throw new TimeoutException("batch");
                    pending.remove(finished);
                    Result r = finished.get();
                    answers[r.index()] = r.value();
                }
                return List.copyOf(Arrays.asList(answers));
            } finally {
                for (var task : pending) task.cancel(true);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var client = new WindowedFetch();
        var result = client.fetch(List.of("A", "B", "A", "C", "D", "E"));
        if (!result.equals(List.of("ok-A", "ok-B", "ok-A", "ok-C", "ok-D", "ok-E")))
            throw new AssertionError(result);
        if (!client.fetch(List.of()).isEmpty()) throw new AssertionError();
        try {
            client.fetch(List.of("A", "", "C", "D", "E"));
            throw new AssertionError("bad ID accepted");
        } catch (ExecutionException ex) {
            if (!(ex.getCause() instanceof IllegalArgumentException)) throw ex;
        }
        if (client.peak.get() < 1 || client.peak.get() > 2 ||
                client.active.get() != 0 || client.permits.availablePermits() != 2)
            throw new AssertionError("admission or cleanup");
        System.out.println(result);
    }
}
```

**Walkthrough.** Four tasks can be outstanding before the first result is collected. At most two can enter lookup's protected provider section. If B finishes before the first A, its result goes into position 1. Duplicate IDs remain distinct by index. Once a failure is observed, control enters finally and outstanding tasks receive cancellation requests. The test checks permit recovery after the owned executor closes.

**Edge cases.** Empty input returns an empty list. Interruption before acquire succeeds cannot release an unearned permit. The short sleeps simulate latency variation. Correctness does not depend on their order. The code has a deadline for collecting completions. It does not forcibly stop an uninterruptible provider or undo earlier operations. In production, check remaining budget before new submissions and at the provider boundary, configure transport deadlines and handle uncertain outcomes.

**Cost and limits.** For n IDs there are n submissions and expected O(n) bookkeeping operations. The per-batch active task and completion state is O(window). The copied input and ordered output are O(n). For unbounded sources, consume a bounded page at a time or stream results to a bounded sink. Ten simultaneous batches can have up to 40 outstanding tasks even though one shared client still permits only two provider calls. A process-wide outstanding limit would need an additional admission policy.

### Problem 3 — Make demand visible in a reactive handoff

**Requirement.** A publisher offers three IDs. The subscriber initially requests only one. Verify that it receives exactly one before requesting the other two. Preserve order and propagate terminal failures. Avoid using a sleep as evidence of demand.

**Approach.** Use the standard Flow interfaces and SubmissionPublisher with a direct executor and a buffer larger than this three-item fixture. The direct executor runs delivery tasks inline so the test can inspect state between calls without racing a background thread.

**Complete program — DemandWindow.java**

```java
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;

public class DemandWindow implements Flow.Subscriber<String> {
    private Flow.Subscription subscription;
    private final List<String> received = new ArrayList<>();
    private final CompletableFuture<List<String>> result = new CompletableFuture<>();

    @Override public void onSubscribe(Flow.Subscription s) {
        if (subscription != null) {
            s.cancel();
            return;
        }
        subscription = s;
        s.request(1);
    }

    @Override public void onNext(String value) { received.add(value); }
    @Override public void onError(Throwable error) { result.completeExceptionally(error); }
    @Override public void onComplete() { result.complete(List.copyOf(received)); }

    public static void main(String[] args) throws Exception {
        var sink = new DemandWindow();
        try (var publisher = new SubmissionPublisher<String>(Runnable::run, 8)) {
            publisher.subscribe(sink);
            publisher.submit("A");
            publisher.submit("B");
            publisher.submit("C");
            if (!sink.received.equals(List.of("A"))) throw new AssertionError();
            sink.subscription.request(2);
        }
        var all = sink.result.get(5, TimeUnit.SECONDS);
        if (!all.equals(List.of("A", "B", "C"))) throw new AssertionError(all);
        var failed = new DemandWindow();
        try (var publisher = new SubmissionPublisher<String>(Runnable::run, 8)) {
            publisher.subscribe(failed);
            publisher.closeExceptionally(new IllegalStateException("feed failed"));
        }
        if (!failed.result.isCompletedExceptionally()) throw new AssertionError();
        System.out.println("initial=1 final=" + all);
    }
}
```

**Walkthrough.** The subscriber requests one element during onSubscribe. A is delivered. B and C can enter the publisher's buffer but cannot yet be delivered through onNext. Requesting two more permits both signals. Normal close produces the final list. Exceptional close completes the second subscriber's result exceptionally.

**What this proves.** Demand limits delivery at this boundary. All three values were already submitted, and two were buffered. This is why request(1) alone does not mean one item exists in the entire system. A real pipeline must also bound buffers and asynchronous processing beyond the subscriber.

**Cost and limits.** The demonstration retains O(n) output and performs O(n) item handling. In a production stream, process and release each element if the full history is unnecessary. The direct executor is a test convenience. With a full buffer and the next request scheduled on the same blocked producer thread, submit could stall the system. Use a suitable asynchronous execution policy and an explicit overload contract.

### Compile and run the permanent examples

```powershell
javac --release 25 -Xlint:all -Werror VirtualIdentity.java TenantContext.java MonitorProbe.java WindowedFetch.java DemandWindow.java
java VirtualIdentity
java TenantContext
java '-Djdk.virtualThreadScheduler.parallelism=1' '-Djdk.virtualThreadScheduler.maxPoolSize=1' MonitorProbe
java WindowedFetch
java DemandWindow
```

Expected Java 25 output under normal scheduling

```text
catalog-lookup virtual=true daemon=true
T7/R19 restored=true
signal before timeout=true
[ok-A, ok-B, ok-A, ok-C, ok-D, ok-E]
initial=1 final=[A, B, C]
```

The Java 21 comparison requires recompiling MonitorProbe with `--release 21` as shown in problem 1. The optional preview lab has its own commands in section 5.

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| Virtual thread | Java thread scheduled by the JDK on a carrier platform thread |
| Throughput | Estimate concurrent work from arrival rate and time in the system. |
| CPU saturation | More logical tasks cannot create additional cores. |
| Monitor ownership | Unmounting can free a carrier while a monitor stays owned. |
| Pinning | Distinguish Java 21 from JDK 24+ and investigate native or foreign calls on 25. |
| Resource pools | Keep connection and provider limits explicit. Bound outstanding work separately. |
| ThreadLocal | Multiply the retained value by logical task count, not carrier count. |
| ScopedValue | Permanent in 25, read-only binding, scoped lifetime, explicit propagation for ordinary executor tasks |
| Structured concurrency | Preview in 25. Scope ownership and cooperative sibling cancellation. |
| Reactive streams | Demand controls delivery. Check buffering and asynchronous work at every boundary. |

**Interview-ready answer to the opening scenario**

“I would estimate the number of simultaneous requests and provider calls needed for the target. At 600 requests per second and 100 ms of service time, we need about 60 active requests. The current 32 blocking workers are a constraint. A virtual thread per admitted request could help, but 40 provider slots held for 96 ms would still cap us around 417 calls per second. I would address the provider limit, preserve explicit admission control and compare both execution models at the same traffic level.”

## 12. References

- Compare Oracle's [Java 21 virtual thread guide](https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html) with the [Java 25 guide](https://docs.oracle.com/en/java/javase/25/core/virtual-threads.html) and [JDK 24 monitor changes](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html). The [Thread API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Thread.html) describes identity, daemon behavior, execution and interruption.
- [ThreadLocal](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ThreadLocal.html) and [ScopedValue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ScopedValue.html) define context lifetime. [StructuredTaskScope](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/StructuredTaskScope.html), [Joiner](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/StructuredTaskScope.Joiner.html) and the [Java 25 preview list](https://docs.oracle.com/en/java/javase/25/docs/api/preview-list.html) document the optional lab's version-specific API.
- [Executors](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html), [Semaphore](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Semaphore.html) and [ExecutorCompletionService](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ExecutorCompletionService.html) describe per-task execution, permit accounting and completion order.
- [Flow](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.html), [Flow.Subscription](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.Subscription.html) and [SubmissionPublisher](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/SubmissionPublisher.html) cover demand and buffering. [VirtualThreadSchedulerMXBean](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.management/jdk/management/VirtualThreadSchedulerMXBean.html) documents scheduler estimates.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B05 — Executors and asynchronous programming](B05-executors-and-asynchronous-programming.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B06 generated.** Next is **B07 — Performance investigation** (P1). Use `NEXT` to generate B07 or `READ AND NEXT` to confirm B06 as read and generate B07.

**Verification.** All five permanent examples extracted from the chapter compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror`. StructuredQuote compiled separately with Java 25 preview enabled. All six produced the expected output in ten separate Java 25 runs each. The preview failure path checked both sibling interruption and cleanup.

The same MonitorProbe class file compiled with `--release 21` was then run three times per JVM with both scheduler settings fixed at one. The signal missed the deadline on Temurin 21.0.5 in all three runs and arrived before it on Temurin 25.0.5.1 in all three. This controlled scheduling observation does not measure application performance. No live provider, production recording or load benchmark was used.
