# B05 — Executors and asynchronous programming

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · B03 explains publication across threads. B04 covers queues, permits and latches. This chapter restates the guarantees needed to use them with executors.
- **Environment** · JDK 25, standard library only. Five standalone programs use permanent features. No preview flags, build tool or remote services are needed.
- **Audience** · Senior developers, technical leads and architects responsible for backend latency, overload and recovery.

By the end, you should be able to predict which tasks will queue or be rejected, estimate a starting pool size, draw an asynchronous dependency graph, propagate failures, and explain exactly what remains running after a timeout.

[Fundamentals](#3-fundamentals) · [Scheduling and sizing](#4-internal-mechanics) · [Programs](#5-implementation) · [Production](#7-production-considerations) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A checkout endpoint has 300 ms to return a shipping quote. It submits a provider call and waits on its Future. At 300 ms the caller receives TimeoutException. Five seconds later the provider records a successful reservation. The customer has already retried.

Three independent decisions explain the incident.

| Decision | Responsible mechanism | What happened |
|---|---|---|
| Was the work admitted? | Executor and rejection policy | The task was accepted. |
| How long would the caller wait? | Timed Future.get | The caller stopped waiting after its budget. |
| When would the operation stop? | Task cancellation, transport deadlines and provider behavior | The provider continued processing. |

**A timeout describes what the caller knows.** It may leave the business outcome unknown. A read-only search can usually abandon a late answer. A reservation or debit needs a stable request ID, a way to reconcile the outcome and a policy for duplicate submissions.

An executor separates the work from its scheduling. A Future represents one result. A CompletableFuture can also describe how one completion triggers another. None of these abstractions by itself supplies a capacity plan, a business deadline or a rollback mechanism.

## 3. Fundamentals

### 3.1 Read the contracts before choosing the implementation

| Type | Main responsibility | Important boundary |
|---|---|---|
| Runnable | Perform work without a returned value | run cannot declare an arbitrary checked exception |
| Callable<V> | Compute a V, possibly throwing a checked exception | Calling call directly still runs on the calling thread |
| Executor | Accept a Runnable through execute | An implementation may run the command inline |
| ExecutorService | Submit work, obtain futures and control lifecycle | Someone must own shutdown and failure observation |
| ThreadPoolExecutor | Configure platform workers, waiting work and rejection | Queue choice changes when the pool grows |
| ScheduledExecutorService | Schedule delayed or periodic execution | Eligibility after a delay does not guarantee an exact start time |
| Future<V> | Observe completion, wait, retrieve a result or request cancellation | Completion can mean success, failure or cancellation |
| CompletionStage<T> | Describe dependent computations | The interface does not prescribe a dedicated thread per stage |
| CompletableFuture<T> | A Future and CompletionStage that can also be completed explicitly | Completing the result need not stop its producer |

```java
// Illustrative. Assume pool is an ExecutorService.
pool.execute(() -> refreshIndex());
Future<Integer> rows = pool.submit(() -> importRows());
```

With a standard ThreadPoolExecutor, an unchecked exception that escapes a task passed directly to execute can reach the worker's uncaught-exception handler. A normal submit wraps the task so its failure is captured in a Future. If the caller discards the returned Future, that failure can be practically invisible. A task submitted after shutdown can fail synchronously with RejectedExecutionException before any Future reaches the caller.

### 3.2 The Future state model

```text
Submitted work
    ├── completes normally     → SUCCESS    → get returns the value
    ├── throws                 → FAILED     → get throws ExecutionException
    └── cancellation succeeds  → CANCELLED  → get throws CancellationException
```

Java 25's Future.state reports RUNNING for an incomplete task, including one still queued. It is a result-state observation, not a worker activity probe. isDone covers all terminal states. A successful completion can legitimately return null.

| Observation | Meaning | Appropriate response |
|---|---|---|
| `get()` returns | The computation completed normally | Use the result |
| ExecutionException | The computation failed | Inspect getCause and translate deliberately |
| CancellationException | This future was cancelled | Apply the caller's cancellation policy |
| TimeoutException from timed get | No result became available within this wait | Decide whether to abandon, cancel or reconcile |
| InterruptedException | The waiting thread was interrupted | Propagate it or restore interrupt status when translating |

Since Java 19, resultNow and exceptionNow support non-waiting inspection of a known completed outcome. They require the appropriate state. resultNow on a failed task is an error. They are useful after an explicit completion barrier. Ordinary get remains simpler when waiting and exception handling belong together.

**Visibility.** Actions before submission happen-before actions performed by the task. The task's actions in turn happen-before retrieval through the corresponding Future.get. Prepare the input before submission and avoid racing with the worker by mutating it afterward. A timed-out wait provides no evidence that the task completed.

### 3.3 Cancellation has several layers

1. **Queued task.** Successful cancellation before execution prevents its computation from running. A cancelled wrapper can still occupy a queue slot until dequeued or removed.
2. **Running FutureTask.** A successful cancel(true) can request interruption of the executing thread. It does not wait for the thread to finish its cleanup. cancel(false) can allow an already running computation to continue.
3. **CompletableFuture.** Cancellation is exceptional completion. On Java 25 the boolean argument to CompletableFuture.cancel does not control the running computation through interruption.
4. **External work.** A database or HTTP server may continue after the caller disconnects or its local task is cancelled. The transport, server and business transaction each have their own completion boundary.

A cooperating loop should check interruption at appropriate points and use interruptible operations or bounded waits. Thread.interrupted reads and clears the current thread's interrupt status. Thread.currentThread().isInterrupted reads it without clearing it. If a method can propagate InterruptedException, that is usually the clearest contract. When converting it to an unchecked domain exception, restore the status so higher layers can observe cancellation.

### 3.4 Which thread runs this code?

```java
// Illustrative dependency graph
CompletableFuture<Quote> quote =
    CompletableFuture.supplyAsync(() -> gateway.fetch(id), ioExecutor);
CompletableFuture<View> view =
    quote.thenApplyAsync(this::calculateView, cpuExecutor);
```

A non-async continuation such as thenApply can execute on the thread completing the previous stage. If the previous stage is already complete, the registering thread can do the work. Keep such callbacks short. Accidentally performing blocking I/O here can stall a request thread or a library's completion thread.

With ordinary CompletableFuture usage, asynchronous methods without an explicit executor typically use the common ForkJoinPool. An earlier supplyAsync call with a custom executor does not automatically make that executor the default for every later async stage. Pass an executor explicitly where placement matters. An executor can itself use an inline admission policy, so even an Async suffix is no universal guarantee of a different thread.

### 3.5 CompletionStage vocabulary

| Operation | Shape | Example |
|---|---|---|
| thenApply | T → U | Convert a price in cents into a display value |
| thenCompose | T → CompletionStage<U>, flattened to one stage | Look up a customer, then fetch that customer's terms |
| thenCombine | T and U → V after both succeed | Combine independent tax and shipping quotes |
| thenAccept | Consume a successful result, yielding Void | Publish a local measurement |
| thenRun | Run an action after success without consuming the value | Signal a completed refresh |
| exceptionally | Failure → replacement value | Substitute an explicitly allowed fallback |
| handle | Success or failure → new outcome | Translate either outcome into a response model |
| whenComplete | Observe either outcome | Record latency or failure without intentionally replacing the result |

If an asynchronous lookup returns CompletableFuture<Rate>, mapping it with thenApply produces a nested stage. thenCompose expresses the dependency and flattens it. thenCombine does not start either input. Start independent operations first if they should overlap.

A throwing whenComplete callback can turn an otherwise successful stage into a failed dependent stage. If the source already failed and the observer also fails, the source failure takes precedence under the CompletionStage contract. Keep monitoring callbacks reliable and observe the returned stage when its outcome matters.

## 4. Internal mechanics

### 4.1 How ThreadPoolExecutor admits a task

The following is the normal admission path, simplified to show the scheduling decisions. It assumes worker creation succeeds. Shutdown can race with submission, so the implementation also rechecks state after a queue insertion.

```text
execute(task)
   │
   ├─ fewer than core workers?  → start a worker for this task
   │
   ├─ running and queue accepts? → enqueue, recheck executor state
   │
   ├─ room below maximum?        → start another worker with this task
   │
   └─ otherwise                 → invoke the rejection handler
```

Assume core = 2, maximum = 4, queue capacity = 2, an initially empty pool, and no task can complete during admission.

| Submission | Result | Workers | Waiting in queue |
|---|---|---:|---:|
| A, B | Start the core workers | 2 | 0 |
| C, D | Enter the queue | 2 | 2 |
| E, F | The full queue prompts expansion | 4 | 2 |
| G | Maximum and queue both reached, invoke rejection policy | 4 | 2 |

E can start before C even when the queue is FIFO. E was handed directly to a new worker. FIFO constrains retrieval of elements already in the queue. It does not impose a total start or completion order on the entire executor.

Core threads normally start on demand. Extra idle workers can retire after keepAliveTime. Core thread timeout can also be enabled with a positive keep-alive value. Prestarting core threads can reduce the first task's startup cost, but consumes resources earlier.

### 4.2 Queue choice and factory methods

| Choice | Behavior | Failure mode to address |
|---|---|---|
| Executors.newFixedThreadPool(n) | At most n active platform workers and a shared unbounded queue | Large waiting backlog retains payloads and consumes deadlines |
| Executors.newSingleThreadExecutor() | Sequential task execution with an unbounded queue | One slow task delays every successor |
| Executors.newCachedThreadPool() | Reuses idle platform threads and can create many more on demand | Bursts can exhaust native threads or downstream capacity |
| ThreadPoolExecutor with ArrayBlockingQueue | Explicit queue bound and worker range | Requires an overload policy and observability |
| ThreadPoolExecutor with SynchronousQueue | No storage. A task needs a handoff or a new worker | Can reach the maximum quickly when all workers are busy |
| Executors.newVirtualThreadPerTaskExecutor() | One virtual thread per task, with no built-in admission limit | Waiting tasks can retain large contexts and overload dependencies |
| ScheduledThreadPoolExecutor | Core pool with a delayed work queue | Adding to maximumPoolSize generally does not fix delayed-work backlog |

An unbounded queue normally accepts every submission while the executor is running. Once the core count is reached there is little opportunity for maximumPoolSize to influence growth. Conversely, a fixed-size queue does not make execute wait until space appears. ThreadPoolExecutor normally attempts a non-waiting offer and follows the remaining admission path.

### 4.3 Rejection policies are part of the API contract

| Policy | When saturated | Consequence |
|---|---|---|
| AbortPolicy | Throws RejectedExecutionException | Caller can refuse or defer explicitly. This is the default. |
| CallerRunsPolicy | Submitting thread runs the task unless the pool is shut down | Can slow producers, occupy an event loop or run under unintended caller context |
| DiscardPolicy | Silently drops the rejected task | A returned Future from submit can remain incomplete forever |
| DiscardOldestPolicy | Removes the queue head and retries submission if running | The removed task may lose its only chance to complete. Queue head need not mean least valuable. |

Consider a service using submit with DiscardPolicy. The executor constructs a future wrapper and asks execute to schedule it. The rejection handler returns normally without running or cancelling the wrapper. The caller can receive a Future with no path to completion. CallerRunsPolicy can also discard after shutdown. Prefer visible rejection when the caller expects a result.

CallerRunsPolicy is especially risky as a resource limit. With a maximum of eight workers, additional submitting threads can run rejected calls themselves. If the provider cap is eight, use an independent shared limiter around every call path or reject excess work. Document what happens when even the fallback destination is unavailable.

### 4.4 Size from measurements

Use two independent estimates. The first concerns the CPU and waiting behavior of a platform-thread workload. The second concerns concurrency required at a particular arrival rate.

```text
Initial worker estimate ≈ available CPUs × target CPU utilization × (1 + wait / CPU time)
Average busy tasks      ≈ completed tasks per second × mean service time in seconds
```

The first is a heuristic. The second applies Little's law to a stable service stage using matching boundaries. Use service time excluding queue wait for busy tasks. Use end-to-end time including waiting when estimating all items in that system.

**Worked estimate.** A service has four effective CPUs after quotas, a 75% CPU target, 8 ms CPU per task and 32 ms waiting per task. The initial estimate is 4 × 0.75 × (1 + 32 / 8) = 15 workers. At 300 completed tasks/s and 40 ms mean service time, about 12 tasks are busy on average. CPU demand is 300 × 0.008 = 2.4 CPU-seconds per second, or 60% of four CPUs.

Now assume every task occupies a database connection for the entire 32 ms wait and this workload gets eight connections. Average connection demand at 300/s would be 9.6. The idealized connection ceiling is 8 / 0.032 = 250/s. Increasing the Java pool to 30 cannot achieve the desired steady throughput under those assumptions. Shorten the database work, reduce arrival rate, or revisit the shared database capacity before increasing concurrency.

**Queue estimate.** At a sustainable drain rate of 250/s, 25 tasks ahead of a new task imply roughly 100 ms of queued work under steady FIFO assumptions. An item with only 60 ms left might already be too late. A burst, a long-running query or work already executing can make the estimate worse. Do not use mean service time as a p99 guarantee.

For CPU-bound work, start near the effective CPU budget and account for other consumers such as GC. For virtual threads, size admission and the actual downstream resource instead of building a pool of reusable virtual threads. B06 covers that choice in depth.

### 4.5 One deadline across a graph

```text
300 ms endpoint budget
  ├─ 40 ms spent parsing and waiting for a worker
  ├─ two independent reads start with about 260 ms remaining
  │      inventory finishes after 100 ms
  │      shipping finishes after 180 ms
  └─ about 80 ms remains for dependent work and response handling
```

Use a monotonic clock for elapsed time within a JVM. For ordinary bounded durations, compute a deadline from System.nanoTime and subtract the current reading before each wait. If the result is nonpositive, handle expiry. A fresh 300 ms timeout on each of three sequential waits could consume roughly 900 ms. Reserve time for cleanup and response handling. A nanoTime reading has a process-local origin, so do not send the raw value to another service as a timestamp.

| Mechanism | What changes when time expires? | What may continue? |
|---|---|---|
| future.get(t, unit) | That wait throws TimeoutException | The original computation and any other waiters |
| cf.orTimeout(t, unit) | The same CompletableFuture can complete exceptionally with TimeoutException | Underlying supplier or remote call |
| cf.completeOnTimeout(value, t, unit) | The same CompletableFuture can complete normally with the fallback | Underlying supplier and external effects |
| Timed invokeAll | Returns after all finish or the budget expires, cancelling unfinished tasks | Work that does not cooperate with cancellation |
| Client or database timeout | Depends on the transport and server contract | A remote operation already accepted by the server |

Both CompletableFuture timeout methods mutate the receiver. If multiple callers share an in-flight lookup, apply the caller's deadline to `shared.copy().orTimeout(...)` on Java 25. Each caller can then time out independently. That isolates the result. It does not supply a policy for stopping a shared producer when every caller leaves.

### 4.6 Lifecycle and shutdown

- **shutdown** stops accepting new work while allowing previously submitted tasks to finish. It returns without waiting for termination.
- **awaitTermination** waits for termination after shutdown, for the timeout, or for interruption. Check the boolean return value.
- **shutdownNow** tries to interrupt active tasks and returns waiting tasks that never started. It does not forcibly stop arbitrary code. Have a policy for the returned work and its associated caller-visible futures.
- **close** on an ordinary owned ExecutorService initiates orderly shutdown and waits for termination. On interruption it attempts to stop outstanding work and restores interrupt status before returning after termination. There is no application-specific time bound on this close.

A Java 25 try-with-resources block is convenient for a finite, cooperative workload. It can surprise callers when a timed get is followed by an implicit close that still waits for a slow task. Request handlers should usually borrow an application-managed executor whose owner coordinates shutdown. Never close a shared executor after one request.

For a bounded service shutdown, stop new admissions, call shutdown, wait within a grace budget, then request shutdownNow if necessary. Record never-started tasks, reconcile pending results and await again with the remaining budget. Escalate operationally if tasks still refuse to exit. A hard process stop can leave external effects uncertain.

## 5. Implementation

Save each named Java block as a separate file in an empty directory. Each program includes checks that run without enabling assertions. The commands in section 10 compile all five. Latches control the important interleavings in the overload and cancellation examples.

### 5.1 Minimal program — FutureOutcome.java

Observe a normal result and a checked exception. The worker and caller communicate through the returned Future.

```java
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class FutureOutcome {
    public static void main(String[] args) throws Exception {
        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> success = pool.submit(() -> 6 * 7);
            Future<Integer> failure = pool.submit(() -> {
                throw new IOException("catalog unavailable");
            });
            int value = success.get(10, TimeUnit.SECONDS);
            if (value != 42 || success.state() != Future.State.SUCCESS ||
                    success.resultNow() != 42) throw new AssertionError();
            try {
                failure.get(10, TimeUnit.SECONDS);
                throw new AssertionError("failure lost");
            } catch (ExecutionException ex) {
                if (!(ex.getCause() instanceof IOException) ||
                        failure.state() != Future.State.FAILED ||
                        failure.exceptionNow() != ex.getCause()) throw ex;
                System.out.println(value + " / " + ex.getCause().getMessage());
            }
        }
    }
}
```

**Output** · `42 / catalog unavailable`. The lambda returning an integer is a Callable. The second task fails inside the executor. The caller sees an ExecutionException carrying the original IOException. Both futures are done. Only one succeeded. The identity comparison here checks how the standard FutureTask-backed submission retains the exception.

### 5.2 Enterprise example — CheckoutQuote.java

Fetch a product price and a shipping fee independently. A missing price must fail the quote. An explicitly identified shipping outage permits a provisional fee of 500 cents. A programming error must still propagate. All amounts are nonnegative cents in one currency.

```java
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class CheckoutQuote {
    record Shipping(long cents, boolean estimated) {}
    record Quote(long totalCents, boolean estimated) {}

    static final class ShippingUnavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static Quote combine(long price, Shipping shipping) {
        if (price < 0 || shipping.cents() < 0)
            throw new IllegalArgumentException("negative amount");
        return new Quote(Math.addExact(price, shipping.cents()), shipping.estimated());
    }

    static CompletableFuture<Quote> quote(Executor io, boolean missingPrice,
                                           boolean shippingDown) {
        var price = CompletableFuture.supplyAsync(() -> {
            if (missingPrice) throw new IllegalStateException("missing price");
            return 2500L;
        }, io);
        var fee = CompletableFuture.supplyAsync(() -> {
            if (shippingDown) throw new ShippingUnavailable();
            return new Shipping(200, false);
        }, io).exceptionally(error -> {
            Throwable cause = error instanceof CompletionException
                    ? error.getCause() : error;
            if (cause instanceof ShippingUnavailable) return new Shipping(500, true);
            throw new CompletionException(cause);
        });
        return price.thenCombine(fee, CheckoutQuote::combine);
    }

    public static void main(String[] args) throws Exception {
        try (var io = Executors.newFixedThreadPool(2)) {
            Quote normal = quote(io, false, false).get(10, TimeUnit.SECONDS);
            Quote fallback = quote(io, false, true).get(10, TimeUnit.SECONDS);
            if (!normal.equals(new Quote(2700, false)) ||
                !fallback.equals(new Quote(3000, true))) throw new AssertionError();
            try {
                quote(io, true, true).get(10, TimeUnit.SECONDS);
                throw new AssertionError("invented price");
            } catch (ExecutionException ex) {
                if (!(ex.getCause() instanceof IllegalStateException) ||
                        !"missing price".equals(ex.getCause().getMessage())) throw ex;
            }
            System.out.println(normal);
            System.out.println(fallback);
        }
    }
}
```

**Walkthrough.** Both suppliers are submitted before waiting for either. With a healthy provider the total is 2,500 + 200 = 2,700 cents. A shipping outage yields a clearly marked estimate of 3,000 cents. When the price is missing, the shipping fallback cannot rescue the quote. The combining function runs only on two successful inputs.

**Why place recovery on the shipping branch?** A catch-all fallback after thenCombine could hide a missing price or arithmetic error. Restrict recovery to the dependency and failure class for which the business approved it. A provisional quote must be revalidated before any binding charge.

**Production boundary.** The program has two local stubs and at most two outstanding tasks per invocation. A shared endpoint needs explicit admission limits, downstream timeouts and a response budget. If the second submission is rejected synchronously, the first may already be running. Define who owns its cleanup. Do not infer that an exceptional combined stage cancels its siblings.

## 6. Alternatives and trade-offs

| Requirement | Starting choice | Trade-off |
|---|---|---|
| Submit one operation and collect its result later | ExecutorService.submit and Future.get | Straightforward cancellation handle, manual dependency management |
| Combine independent values and dependent lookups | CompletableFuture graph | Expressive composition, explicit failure and executor policies required |
| Wait for every task and preserve input ordering | invokeAll | Returns futures in input order. Inspect each for individual failures. |
| Use the first normally completed result | invokeAny | Unfinished tasks are cancelled on return. Define whether a normal value is actually acceptable. |
| Process results as they finish | ExecutorCompletionService | Avoids waiting behind a slow first submission. Retain handles for cancellation. |
| Run many blocking operations with straightforward control flow | Virtual thread per task | Admission and downstream limits remain separate responsibilities |
| Run periodic maintenance | ScheduledExecutorService | Watch for suppressed later executions when a periodic task throws |

**allOf and anyOf.** CompletableFuture.allOf returns a CompletableFuture<Void> that completes when every input completes. It fails if any input failed and does not collect individual values. To build an ordered list of successful results, retain the input futures and read them after a successful allOf. If every error matters, translate each input with handle into an explicit result before aggregation. allOf is not a fail-fast sibling-cancellation mechanism.

anyOf completes with an outcome from a completing input, including a failure. It does not search for the first success. An empty allOf is already normally complete, whereas an empty anyOf remains incomplete unless completed separately. Validate empty input before racing candidates.

**get versus join.** Both may block. get exposes checked InterruptedException and ExecutionException. Its timed overload also reports TimeoutException. CompletableFuture.join surfaces exceptional completion through unchecked CompletionException and does not offer an interruptible checked-wait contract. Direct cancellation can throw CancellationException. A dependent stage can instead fail with a CompletionException caused by cancellation. Choose the form that fits the boundary and avoid repeatedly wrapping the same failure.

**Periodic work.** scheduleAtFixedRate targets a cadence based on scheduled start times. scheduleWithFixedDelay waits for the previous execution to end and then applies the delay. A periodic task does not overlap itself in ScheduledThreadPoolExecutor. If one run throws, later executions of that periodic task are suppressed. Observe the scheduled future, report failure and explicitly decide which recoverable cases should allow future runs.

## 7. Production considerations

### 7.1 Avoid pool starvation

```java
// Illustrative failure. Assume a single-worker executor.
Future<String> outer = pool.submit(() -> {
    Future<String> inner = pool.submit(() -> "done");
    return inner.get();
});
```

The only worker is occupied by outer. It waits for inner, which is queued behind it. No monitor cycle is necessary. With a larger pool, the same failure can happen when all workers run parents waiting for children. Increasing the pool can move the failure threshold.

Prefer expressing the dependency without a blocking wait on the same constrained executor. For example, use thenCompose for an asynchronous child, run a trivial child directly or let a supervising thread outside the pool await the result. Inspect thread stacks, active workers and pending task age together.

### 7.2 Keep admission, retention and deadlines connected

An accepted task can retain a decoded request, security context, buffer and callback graph. A queue holding 5,000 captured payloads of 100 KiB each retains roughly 488 MiB in payload alone. The queue nodes and other references cost more. A large queue can turn overload into delayed memory pressure and waste work on expired requests.

Record submission time. Before executing expensive work, determine whether the result still has a useful budget. Cancelling a Future is not a universal guarantee that its queue entry vanishes immediately. ThreadPoolExecutor provides remove and purge for suitable queue maintenance. In ScheduledThreadPoolExecutor, setRemoveOnCancelPolicy(true) can prevent cancelled delayed tasks from remaining queued until their delay elapses.

**Important distinction.** A waiting caller can time out even while its task remains queued. In a system that uses request deadlines, make an expired task harmless at the worker boundary as well as the caller boundary. Do not discard a durable business commitment merely because an HTTP client disconnected.

### 7.3 Context and transactions

A submitting thread's ThreadLocal information is not automatically copied into an arbitrary pool worker. Capture only the context that the operation needs. Install and restore it in a finally block or use a framework-supported context mechanism. Avoid moving mutable request objects or open persistence sessions between workers.

A transaction bound to the original thread does not automatically surround a task on a different executor. If committed database state must lead to an asynchronous effect, define when the work becomes durable. A transactional outbox and idempotent consumer are options when a crash between commit and submission would lose required work.

### 7.4 Observe the entire path

| Signal | What to compare | Likely next investigation |
|---|---|---|
| Queue depth and oldest queued age rising | Offered load versus completions | Overload, downstream slowdown or stalled workers |
| Workers busy, CPU low | Thread stacks, database waits, connection acquisition | Excess blocking or nested waits |
| CPU saturated, queue growing | Allocation profile, hot methods, effective CPU quota | Excess CPU demand or oversubscription |
| Response timeouts rising while downstream calls continue | Time in queue, client timeouts, cancellation outcomes | Deadline propagation and orphaned work |
| Task failures absent from logs | How submitted futures and dependent stages are observed | Discarded Future or ignored exceptional stage |
| Rejections rise after deployment | Pool lifecycle, shutdown state and queue capacity | Saturation versus accidental shutdown |

Measure submission-to-start delay, execution duration and end-to-end request time separately. Include rejected, cancelled and late completions in telemetry. Avoid recording unbounded customer IDs as labels. A low average execution time is little comfort when the oldest item has already missed its deadline.

### 7.5 Java 8 through Java 25

Java 8 includes ExecutorService, ThreadPoolExecutor, ExecutorCompletionService and the core CompletableFuture composition methods. Java 9 added orTimeout, completeOnTimeout and copy. Java 19 added Future.state, resultNow and exceptionNow, and made ExecutorService usable with try-with-resources. Java 21 finalized virtual threads and the virtual-thread-per-task executor. Java 25 still treats structured concurrency as a preview API. None of the runnable programs uses it.

On Java 8, own shutdown explicitly in finally. For a caller-specific timeout, use timed get or a separate result completed by a scheduled timeout with careful cancellation of the timer. Keep the deadline distinct from the action that stops an underlying operation.

## 8. Interview questions and answers

### 1. Why is maximumPoolSize ignored in my service?

Check the work queue first. Once core workers exist, ThreadPoolExecutor normally prefers to enqueue. If the queue is effectively unbounded, it rarely refuses admission, so expansion toward the maximum is rarely triggered. Determine whether a bounded queue, a different core count or explicit refusal fits the service.

### 2. Can a rejected task leave a Future that never completes?

Yes. A silent rejection handler can discard a wrapper created by submit without running or cancelling it. The method can return that wrapper to the caller. AbortPolicy makes rejection explicit. If a custom handler transfers or cancels work, test the caller-visible outcome during both overload and shutdown.

### 3. Does submit propagate the task exception immediately?

An exception from the submitted computation normally appears through Future.get as an ExecutionException with a cause. A submission failure such as rejection can occur immediately on the submitting thread. Catching around submit alone misses asynchronous task failures.

### 4. What is the difference between thenApply and thenCompose?

thenApply converts a completed value into another value. If the function itself returns a stage, the result becomes nested. thenCompose uses the returned stage as the next dependency. It is useful when the second asynchronous operation needs the first operation's result.

### 5. Does thenCombine make two operations parallel?

It expresses a dependency on two successful results. The operations have to be started separately and their executors must have capacity for overlap. A single-worker executor can execute both suppliers sequentially while the same combination code remains correct.

### 6. Does orTimeout stop a slow database call?

It can complete the receiving CompletableFuture exceptionally when the budget expires. It has no general authority to interrupt a database driver or statement. Use the driver's timeout or cancellation mechanism, maintain a caller deadline and reconcile the result if the operation has side effects.

### 7. How do you stop one caller's timeout from failing a shared lookup?

Give each caller a separate dependent result such as shared.copy and apply the timeout to that copy. Decide separately whether to cancel the shared producer when nobody is interested. This distinction matters for request coalescing and in-flight caches.

### 8. What happens when allOf has one failure and one task that never finishes?

The aggregate waits for all inputs. One failed input does not guarantee prompt completion while another remains unfinished. Bound the waits, observe each failure if needed and implement explicit sibling cancellation when the business operation cannot proceed.

### 9. How would you size an executor for a database-heavy endpoint?

Measure CPU demand, connection hold time, queue wait and target throughput. Estimate average concurrent demand, compare it with the actual connection allocation and reserve capacity for other traffic. A larger pool can simply move the queue into connection acquisition. Validate the result under sustained load and bursts.

### 10. Does try-with-resources make an executor timeout-safe?

It helps ensure orderly shutdown for an owned executor. close can still wait for an uncooperative task after the caller's timed wait has expired. Keep request deadlines independent from shared executor ownership and use bounded downstream operations.

## 9. Production scenarios

### 1. A retry produces two confirmed reservations

**Assumption.** The original HTTP client timed out and the provider later accepted the operation. Correlate requests with a stable operation key. Query the provider for the original result before issuing another reservation. Store the decision durably and distinguish unknown outcome from confirmed failure. Interruption alone cannot reverse a remote commit.

### 2. A price endpoint sometimes blocks an event-loop thread

**Assumption.** A bounded pool uses CallerRunsPolicy and receives submissions from the event loop. Check rejection metrics and thread names in blocking spans. Switch to a visible refusal or a supported non-blocking admission mechanism. Keep the event loop available and verify behavior under deliberate saturation.

### 3. A slow recommendation branch delays the entire product page

**Assumption.** The product, price and recommendations are combined with allOf. Recommendations are optional but prices are mandatory. Apply a short, caller-specific deadline and an explicit degraded response to the optional branch. Preserve price failures. Cancel outstanding work where supported and monitor late completions and fallback frequency.

### 4. A rolling deployment loses accepted in-memory jobs

**Assumption.** The API reports success when a local task is queued. The platform kills the process when its shutdown grace expires. Decide whether the business promise requires durability. For recoverable jobs, persist before acknowledgement and resume from durable ownership. For best-effort work, document loss semantics and count discarded jobs. Align shutdown waits with the platform grace period.

## 10. Solved problems

### Problem 1 — Predict and verify saturation

**Requirement.** Configure one core worker, a maximum of two and one waiting slot. Prove that A and C can occupy the two workers while B waits. Reject D explicitly. Then release the workers and verify that all admitted tasks finish.

**Approach.** Hold the running tasks behind a latch. Wait until A is running before submitting B. Because the core count has been reached, B queues. C arrives when the queue is full and becomes the first task of a second worker. No worker can drain the queue until the test releases the gate.

**Complete program — Saturation.java**

```java
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class Saturation {
    static Callable<String> hold(String name, CountDownLatch entered,
                                 CountDownLatch release) {
        return () -> {
            entered.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError("gate");
            return name;
        };
    }

    public static void main(String[] args) throws Exception {
        var aStarted = new CountDownLatch(1);
        var cStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = new ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.AbortPolicy())) {
            var a = pool.submit(hold("A", aStarted, release));
            try {
                if (!aStarted.await(5, TimeUnit.SECONDS)) throw new AssertionError("A");
                var b = pool.submit(() -> "B");
                var c = pool.submit(hold("C", cStarted, release));
                if (!cStarted.await(5, TimeUnit.SECONDS)) throw new AssertionError("C");
                if (b.isDone() || pool.getQueue().size() != 1)
                    throw new AssertionError("B must still be waiting");
                try {
                    pool.submit(() -> "D");
                    throw new AssertionError("D accepted");
                } catch (RejectedExecutionException expected) {
                    System.out.println("A and C active, B queued, D rejected");
                }
                release.countDown();
                String all = a.get(5, TimeUnit.SECONDS) + b.get(5, TimeUnit.SECONDS)
                        + c.get(5, TimeUnit.SECONDS);
                if (!all.equals("ABC")) throw new AssertionError(all);
            } finally {
                release.countDown();
            }
        }
    }
}
```

**Walkthrough.** The queue's capacity is one, but the executor can hold three unfinished tasks in this setup. C bypasses the waiting B because the newly created worker receives C directly. The concatenation ABC follows the order of the three get calls. It says nothing about completion order. The second countDown in finally is harmless once the latch is open and protects the failure path.

**Edge cases and cost.** With an unbounded queue C would wait behind B, and the test's C-started check would time out. With CallerRunsPolicy, D could run on the test thread. The example uses constant space. In a general pool with W workers and Q queue slots, at most W + Q tasks are executing on pool workers or waiting in that queue under this rejection policy. External retries and caller-owned buffers are additional.

### Problem 2 — Separate a wait timeout, cancellation and actual task exit

**Requirement.** Show three outcomes. A timed get must leave the task running. Cancelling a normal submitted task should interrupt its cooperative blocking operation. Timing out a private view of a shared CompletableFuture must leave another caller able to obtain the original result.

**Approach.** Use a latch so the task cannot finish normally during the timed get. Use a separate signal from the worker's finally block to establish cleanup. Give the shared result a private copy for the short-deadline caller. The checks never use a guessed sleep interval as evidence of task exit.

**Complete program — DeadlineIsolation.java**

```java
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public class DeadlineIsolation {
    public static void main(String[] args) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cleaned = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        try (var pool = Executors.newSingleThreadExecutor()) {
            var task = pool.submit(() -> {
                started.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS))
                        throw new AssertionError("test guard expired");
                    return "completed";
                } catch (InterruptedException ex) {
                    interrupted.set(true);
                    throw ex;
                } finally {
                    cleaned.countDown();
                }
            });
            try {
                if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError();
                try {
                    task.get(10, TimeUnit.MILLISECONDS);
                    throw new AssertionError("unexpected result");
                } catch (TimeoutException expected) {
                    if (task.isDone()) throw new AssertionError("timeout stopped task");
                }
                if (!task.cancel(true) || !task.isCancelled())
                    throw new AssertionError("cancel failed");
                if (!cleaned.await(5, TimeUnit.SECONDS) || !interrupted.get())
                    throw new AssertionError("cleanup not observed");
            } finally {
                release.countDown();
            }
        }

        var shared = new CompletableFuture<String>();
        var impatient = shared.copy().orTimeout(10, TimeUnit.MILLISECONDS);
        try {
            impatient.get(5, TimeUnit.SECONDS);
            throw new AssertionError("private view completed normally");
        } catch (ExecutionException ex) {
            if (!(ex.getCause() instanceof TimeoutException)) throw ex;
        }
        if (shared.isDone()) throw new AssertionError("shared result changed");
        shared.complete("ready");
        if (!shared.join().equals("ready") || !impatient.isCompletedExceptionally())
            throw new AssertionError();
        System.out.println("wait expired, worker interrupted, shared=ready");
    }
}
```

**Walkthrough.** The first TimeoutException comes directly from get. The task is still waiting. A successful cancel changes the future's state. The cleanup latch provides independent evidence that the worker reached finally, and closing the owned pool waits for termination. The second timeout arrives as the cause of ExecutionException because orTimeout completed the private future exceptionally before its five-second get deadline. The shared future can still complete successfully.

**Limits and cost.** The test has one worker, a constant number of handles and no remote operation. Interrupting CountDownLatch.await is well-defined. An uncooperative native call or an external provider may behave differently. In a real request-coalescing system each waiting client can add a dependent stage and timer. Limit clients and define a lifetime for the shared entry.

### Problem 3 — Take the first acceptable result within one deadline

**Requirement.** Several read-only replicas can answer a lookup. One can fail, one can return an empty result and one can provide useful data. Return the first nonblank answer observed in completion order. Reject empty input. Report when all candidates are unusable. Stop waiting at one shared deadline and request cancellation of outstanding tasks.

**Why not just use anyOf or invokeAny?** anyOf can finish on a failed result. invokeAny can return a successful blank value. If each candidate converts an unacceptable value into a failure, timed invokeAny is a reasonable simpler alternative. Here we want a separate acceptance rule and a summary of individual failures.

**Complete program — FirstUsable.java**

```java
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class FirstUsable {
    static String lookup(ExecutorService pool, List<Callable<String>> replicas,
                         Duration budget) throws InterruptedException, TimeoutException {
        if (replicas.isEmpty() || budget.isNegative())
            throw new IllegalArgumentException("replicas or budget");
        long deadline = System.nanoTime() + budget.toNanos();
        var completions = new ExecutorCompletionService<String>(pool);
        var handles = new ArrayList<Future<String>>();
        var failed = new IllegalStateException("no usable answer");
        try {
            for (var replica : replicas) {
                if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
                handles.add(completions.submit(replica));
            }
            for (int i = 0; i < handles.size(); i++) {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new TimeoutException();
                var done = completions.poll(left, TimeUnit.NANOSECONDS);
                if (done == null) throw new TimeoutException();
                try {
                    String answer = done.get();
                    if (answer != null && !answer.isBlank()) return answer;
                    failed.addSuppressed(new IllegalArgumentException("empty answer"));
                } catch (ExecutionException ex) {
                    failed.addSuppressed(ex.getCause());
                } catch (CancellationException ex) {
                    failed.addSuppressed(ex);
                }
            }
            throw failed;
        } finally {
            for (var handle : handles) handle.cancel(true);
        }
    }

    public static void main(String[] args) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var slowStarted = new CountDownLatch(1);
            var slowExited = new CountDownLatch(1);
            var block = new CountDownLatch(1);
            Callable<String> slow = () -> {
                slowStarted.countDown();
                try {
                    block.await();
                    return "late";
                } finally {
                    slowExited.countDown();
                }
            };
            Callable<String> broken = () -> { throw new IOException("offline"); };
            Callable<String> blank = () -> " ";
            Callable<String> valid = () -> {
                if (!slowStarted.await(5, TimeUnit.SECONDS)) throw new AssertionError();
                return "replica-B";
            };
            String answer;
            try {
                answer = lookup(pool, List.of(slow, broken, blank, valid),
                                Duration.ofSeconds(10));
                if (!answer.equals("replica-B") || !slowExited.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("loser still running");
                try {
                    lookup(pool, List.of(broken, blank), Duration.ofSeconds(5));
                    throw new AssertionError("all invalid");
                } catch (IllegalStateException expected) {
                    if (expected.getSuppressed().length != 2) throw expected;
                }
                try {
                    lookup(pool, List.of(slow), Duration.ofMillis(20));
                    throw new AssertionError("deadline ignored");
                } catch (TimeoutException expected) {
                    System.out.println(answer + " / all failed / timed out");
                }
            } finally {
                block.countDown();
            }
        }
    }
}
```

**Walkthrough.** The slow task is submitted first and cannot finish normally while the gate is closed. The successful candidate waits for that task to start. The supervisor takes completed futures rather than calling get on the first submitted future. Failure and blank results cannot win. Returning the useful answer still executes finally, which requests cancellation of the slow task. The test then confirms the slow task reached its cleanup block. The all-invalid run exercises both rejection reasons independently of completion order.

**Failure handling.** The method borrows its pool. Its finally cancels only the tasks it submitted, including those accepted before a later submission failure. Interruption propagates. If the deadline wins, the caller receives TimeoutException. The all-invalid exception contains the observed causes as suppressed exceptions. Classify fatal failures separately when applying this pattern to a service. Do not send raw exception details to clients.

**Complexity and limits.** For n bounded candidates, task tracking and result inspection cost O(n) plus the cost of validating returned strings. Handles and collected failures occupy O(n) space. The sample assumes a small trusted candidate set and prompt, non-inline submission. A blocking submission policy can itself consume the deadline. The timeout bounds waiting, not remote cleanup or hard real-time return. Concurrent reads multiply load, so cap fan-out and use this approach only when the latency benefit justifies the additional work. Never race non-idempotent writes without a separate correctness protocol.

### Compile and run on Java 25

```powershell
javac --release 25 -Xlint:all -Werror FutureOutcome.java CheckoutQuote.java Saturation.java DeadlineIsolation.java FirstUsable.java
java FutureOutcome
java CheckoutQuote
java Saturation
java DeadlineIsolation
java FirstUsable
```

Expected output in execution order

```text
42 / catalog unavailable
Quote[totalCents=2700, estimated=false]
Quote[totalCents=3000, estimated=true]
A and C active, B queued, D rejected
wait expired, worker interrupted, shared=ready
replica-B / all failed / timed out
```

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| Pool growth | Core workers, queue offer, growth toward maximum, rejection |
| Unbounded queue | The backlog can grow while maximumPoolSize has little effect. |
| execute vs submit | Decide how a worker failure will be observed. |
| CallerRunsPolicy | The submitter can become an extra worker. Check its thread role. |
| CompletableFuture placement | An earlier executor choice does not automatically apply to every continuation. |
| thenCompose vs thenCombine | Dependent asynchronous work versus two independently obtained inputs |
| get timeout | The caller stops waiting. The computation can continue. |
| orTimeout | Changes the receiving future. Isolate shared callers with a copy. |
| cancel(true) | FutureTask can request interruption. CompletableFuture does not use this flag to interrupt its producer. |
| Shutdown | Stop admission, account for queued tasks, request cancellation and verify termination. |

**Interview-ready answer to the opening incident**

“I would trace the reservation using its operation ID. A timeout on Future.get tells me that the response missed the caller's budget. The provider may already have committed the reservation. Before retrying I would reconcile the outcome and reuse the idempotency key. I would also measure queue delay, pass the remaining budget to the client call, bound the executor backlog and make cancellation observable.”

## 12. References

- [ExecutorService](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ExecutorService.html), [ThreadPoolExecutor](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html) and [Executors](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html) define lifecycle, admission and factory behavior. See also [CallerRunsPolicy](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.CallerRunsPolicy.html) and [DiscardOldestPolicy](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.DiscardOldestPolicy.html).
- [Future](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Future.html) and [FutureTask](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/FutureTask.html) specify task outcomes, cancellation and result retrieval.
- [CompletableFuture](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CompletableFuture.html) and [CompletionStage](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CompletionStage.html) describe executor selection, chaining, recovery, exceptional completion and timeout behavior.
- [ExecutorCompletionService](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ExecutorCompletionService.html) covers completion-order retrieval. [ScheduledThreadPoolExecutor](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ScheduledThreadPoolExecutor.html) explains periodic execution and cancelled-task retention. The [Java 25 preview API list](https://docs.oracle.com/en/java/javase/25/docs/api/preview-list.html) identifies the status of structured concurrency.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B04 — Concurrent collections and synchronization](B04-concurrent-collections-and-synchronization.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B05 generated.** Continue to [B06 — Virtual threads and concurrency choices](B06-virtual-threads-and-concurrency-choices.md) (P0). Reading progress is tracked independently.

**Verification.** All five programs extracted from this chapter compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror`. Each produced the expected output in ten separate JVM runs. The tests exercise local task coordination, rejection, timeout, interruption and failure paths. They do not cover every schedule. No remote provider, database or production load benchmark was used.
