# B07 — Performance investigation

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P1 · Java 25 LTS**

- **Background** · B01–B06 explain JVM memory, garbage collection, synchronization, executors and virtual threads. The diagnostic rules needed here are restated.
- **Environment** · A full JDK 25 with HotSpot tools. The standalone labs use permanent JDK APIs. The optional microbenchmark uses JMH 1.37 and Maven to resolve dependencies.
- **Audience** · Senior backend developers, technical leads and architects diagnosing slow or stalled services.

By the end, you should be able to choose a diagnostic artifact based on a symptom, interpret thread and heap evidence, record and inspect JFR events, calculate tail latency, design a load test and explain what would falsify a proposed fix.

[Metrics](#3-fundamentals) · [Diagnostic tools](#4-internal-mechanics) · [Live JVM lab](#5-implementation) · [Production](#7-production-investigation) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A checkout release doubles p99 latency from 180 ms to 360 ms. Median latency stays around 40 ms. CPU averages 35%. The team proposes doubling the worker pool.

Before changing the pool, ask **where the extra 180 ms went for the slow requests**. A request can spend time waiting for admission, an executor, a lock, a database connection, a remote operation or CPU. Each points to a different remedy. Average CPU across replicas can also hide one saturated instance.

Suppose traces for a slow request show 6 ms of queueing, 265 ms of connection acquisition, 65 ms of database execution and 24 ms of other sequential work. These add to 360 ms for that request. Increasing workers could send more callers into the same connection queue. Inspect connection hold times and concurrency before changing the thread pool.

The figures are illustrative. A single request can show one mechanism. To explain a percentile regression, establish how often the mechanism occurs, compare with a healthy baseline and verify that removing it improves the affected population.

```text
Symptom → define the affected population → collect time-aligned evidence
        → propose a mechanism → predict an observable change
        → test one intervention → verify under load or roll back
```

## 3. Fundamentals

### 3.1 Define the measurement boundary

| Quantity | Definition | Easy mistake |
|---|---|---|
| Offered rate | Attempts scheduled per unit time | Counting only arrivals the generator managed to send |
| Admitted rate | Work accepted by the service | Ignoring rejected or shed requests |
| Successful throughput | Correctly completed operations per unit time | Counting retries as additional business success |
| Queue delay | Time from enqueue to start of execution | Measuring only the handler body |
| Service time | Elapsed time within a defined processing stage | Treating it as pure CPU time |
| End-to-end latency | Time from the chosen client start point to its observed outcome | Reporting server time as user experience |
| Saturation | Work waiting because a resource cannot serve it immediately | Assuming low CPU rules out saturation |

Use System.nanoTime for elapsed time within a JVM. Its origin is arbitrary. Subtract two readings in the same process. For cross-service investigation, use trace relationships and wall-clock timestamps with awareness of clock skew. A trace ID links spans. It does not make wall clocks perfectly synchronized.

**Critical path.** If two independent calls overlap for 80 ms and 120 ms, a caller waiting for both can spend about 120 ms plus coordination overhead. Adding their durations gives 200 ms of downstream work, not necessarily 200 ms of request latency. Check the actual start and end times.

### 3.2 Percentiles and failure accounting

A p99 of 300 ms means that approximately 99% of the observations in the defined population completed within that threshold, subject to the chosen estimator. It is not the average of the slowest 1%. It does not tell you the worst case.

For the nearest-rank method, sort n observations. For percentile p expressed from 0 to 100, take the one-based position ceiling(p × n / 100). If 99 observations are 20 ms and one is 2,000 ms, nearest-rank p99 is 20 ms and the maximum is 2,000 ms. With only 100 observations a single value can change the reported tail dramatically.

**Do not average replica percentiles.** If one replica serves 10,000 fast requests and another serves ten slow requests, giving both p99 values equal weight invents a distribution. Weighting by request count still cannot recover the missing distributions. Merge raw observations or aggregate compatible histogram bucket counts over the same interval, then estimate the quantile. Explicit bucket boundaries around a service objective also let you count requests within the threshold directly.

**Timeouts are outcomes.** Suppose 950 of 1,000 attempts succeed within 100 ms and 50 time out after a second. A success-only p99 can look excellent while 5% of users fail. Report the failure fraction and timeout budget beside the successful distribution. The client observed a timeout at one second. The actual server completion time may remain unknown.

### 3.3 A capacity sanity check

For a stable system with matching boundaries, Little's law relates average in-flight work L, average arrival rate λ and mean time W in the system.

```text
L = λ × W
500 requests/s × 0.080 s = 40 requests in progress on average
```

Replacing the mean with p99 does not give a valid average concurrency estimate. If arrivals exceed completions and the queue keeps growing, the steady-state assumption fails. During such an interval, count the increase in outstanding work and monitor the oldest request's age.

A second simple calculation limits the benefit of local optimization. If JSON parsing takes 20 ms of a sequential 100 ms request and becomes twice as fast, total time falls to 90 ms. That is a 10% latency reduction and about a 1.11× speedup. If the real bottleneck is connection waiting, a parser benchmark alone cannot establish an endpoint improvement.

### 3.4 Choose evidence by symptom

| Symptom | Start with | Follow-up that can confirm or disprove the hypothesis |
|---|---|---|
| High CPU and stable throughput | CPU samples, effective CPU quota, throttling | Identify hot application, GC or compiler stacks and compare CPU per successful request |
| High latency and low CPU | Traces, repeated thread dumps, queue and pool waits | Confirm where slow requests wait and which resource controls admission |
| Rising post-collection heap occupancy | Comparable live-set trends and class histograms | Inspect dominators and strong root paths for the growing population |
| Stable heap but rising process memory | Native tracking, thread counts, direct buffers and OS metrics | Compare changes over a controlled interval, including untracked native libraries |
| Sudden loss of progress | Lock owners, future dependencies, executor and connection pools | Draw the wait-for graph and test whether any participant can proceed |
| Only startup is slow | Startup recording, class loading, compilation and dependency timing | Compare cold and warmed instances under the same admission policy |

## 4. Internal mechanics

### 4.1 Thread dumps and the wait-for graph

A thread dump is a point-in-time observation of execution stacks and related thread information. A blocked stack shows where a thread is waiting. The most valuable stack can be the owner preventing it from continuing.

| Java state | Interpret carefully |
|---|---|
| RUNNABLE | Eligible for execution or executing, potentially inside a native operation. The label alone cannot establish CPU consumption. |
| BLOCKED | Waiting to enter or re-enter an intrinsic monitor |
| WAITING | Waiting indefinitely for an action such as notification, join or unpark |
| TIMED_WAITING | Waiting with a timeout, including sleep and many timed parking operations |
| NEW / TERMINATED | The thread has not started or has finished |

Consider this simplified platform-thread evidence. The hex values are illustrative monitor identities within one observation.

```text
checkout-A    owns <0x10>      waiting to lock <0x20>
checkout-B    owns <0x20>      waiting to lock <0x10>
```

Follow a waiter to the owner of its requested resource. A → B → A forms a circular dependency. With exclusive monitors, no timeout and no independent release path, neither participant can progress. A consistent acquisition order can prevent the cycle. Moving an unknown callback outside the protected region may also remove a hidden acquisition.

Compare that with 30 workers waiting for one monitor while its owner is reading a slow HTTP response. This is contention with a potential external stall. If the owner can complete the read and release the lock, the evidence does not show a lock cycle.

Collect multiple snapshots across the slow interval. A thread parked on an empty work queue can be healthy. A busy worker repeatedly found on the same frame may be looping, or the operation may simply be frequent. Correlate with CPU samples, request completions and queue growth. Prefer a stable logical identifier such as a worker name and thread ID. Do not assume object addresses survive moving collections across snapshots.

**Platform and virtual threads.** Thread.print with lock details and ThreadMXBean are useful for platform-thread diagnosis. ThreadMXBean.findDeadlockedThreads can detect cycles involving monitors and supported ownable synchronizers among platform threads. It cannot establish that a virtual-thread service is free of deadlock. Use Thread.dump_to_file for virtual-thread-aware stacks and correlate with application resource ownership. The newer dump format does not supply every lock detail of a traditional thread dump.

### 4.2 Heap histograms, dumps and retained ownership

A class histogram groups objects by class and reports counts and aggregate shallow bytes. A heap dump captures objects and their reference relationships for offline analysis. These are different levels of evidence.

- **Shallow size** is the memory occupied by an object itself, including its own fields or array storage.
- **Retained size** estimates the memory that would become unreachable if the selected object disappeared, according to the analyzed graph and root rules.
- **Dominator** means every root path to another object passes through this object.
- **Path to a GC root** explains why a particular object remains reachable. Inspect strong paths and account for how the analyzer handles reference objects.

```text
Live registry → export cache → report → byte[8 MiB]
                                ↑
Live worker  → active request ──┘
```

The cache points at the report, but deleting the cache entry alone cannot reclaim the shared report while the worker still references it. After the request finishes, the cache may become the sole owner. This is why retained sizes and root paths must be interpreted in the workload phase in which the dump was captured.

**Investigation sequence.** Establish whether comparable post-reclamation occupancy rises. Compare class populations at equivalent workload points. Inspect large dominators, then sample several growing instances and follow paths to long-lived owners. Form a concrete lifecycle hypothesis such as a listener remaining registered after a tenant is removed. Reproduce the lifecycle, fix the release path and verify stabilization across repeated cycles.

A heap dump cannot directly measure the full native allocation behind a direct buffer. It can reveal the Java wrapper and the owner retaining it. For rising RSS with stable heap, combine B01's native tracking workflow with platform and library evidence.

### 4.3 Java Flight Recorder and profiling

JFR records timestamped events and samples in a binary recording. Depending on its settings, a recording can include execution samples, monitor contention, thread parks, socket activity, allocations, garbage collection and custom application events. The jfr command inspects a recording offline. JDK Mission Control can help correlate timelines visually.

| Evidence | Question it addresses | Limitation |
|---|---|---|
| `jdk.ExecutionSample` | Which Java stacks occur frequently while sampled? | Sample counts are estimates. Short operations may be missed. |
| `jdk.JavaMonitorEnter` | Where did a thread contend for an intrinsic monitor? | Thresholds and recording settings determine which events appear. |
| `jdk.ThreadPark` | Where did threads park, for example on synchronizers? | Waiting may be intentional. Inspect the stack and owner. |
| `jdk.SocketRead` | Which network reads took time? | A long read does not identify the remote service's internal cause. |
| `jdk.ObjectAllocationSample` | Which allocation sites account for significant sampled allocation? | Consider sample weights. Event count alone is not an exact object count. |
| `jdk.GarbageCollection` and pause events | Which collection activity overlaps a slow period? | Concurrent cycle duration and application stop time differ. |

A CPU profile answers where execution time is spent while running. A wall-clock profile can include time waiting, sleeping and parked. An allocation profile points to creation sites. A heap dump shows surviving owners. Choose the question first.

In a flame graph, width usually represents the selected sample weight accumulated beneath a frame. Height represents stack depth. The horizontal position of a conventional aggregated flame graph does not represent chronology. A wide parent can delegate all of its expensive work to descendants. Compare inclusive and self cost before editing the parent method.

**Recording policy.** Use a bounded time window and a suitable event configuration. The profile configuration generally collects more detail than default. Check the actual settings and overhead on the target build. Missing events may mean the threshold excluded them, the event was disabled, a sample missed the operation or the observation window was wrong.

### 4.4 jcmd as an investigation tool

Use the JDK tools associated with the target runtime and the correct process namespace. Verify access and permissions. The commands below are examples for an authorized local JVM. Replace 12345 with the selected process ID. PowerShell reserves `$PID` for its own process.

```powershell
jcmd -l
$javaProcessId = 12345
jcmd $javaProcessId VM.version
jcmd $javaProcessId VM.flags
jcmd $javaProcessId GC.heap_info
jcmd $javaProcessId help Thread.print
jcmd $javaProcessId Thread.print -l
jcmd $javaProcessId Thread.dump_to_file -format=json threads.json
jcmd $javaProcessId JFR.check
```

For a live incident where a recording is already active, inspect JFR.check before starting another one. Dump an appropriate window if the existing recording retains the interval. Starting a new recording after the incident cannot recover past events that were never captured.

```powershell
# Illustrative bounded recording. Use a writable path visible to the target JVM.
jcmd $javaProcessId JFR.start name=checkout settings=profile duration=60s filename=checkout.jfr
# After the recording finishes
jfr summary checkout.jfr
jfr print --events jdk.JavaMonitorEnter,jdk.ThreadPark checkout.jfr
jfr view types checkout.jfr
```

**High-impact operations.** The following are reference commands for a planned capture. Do not run them as an automatic first response to elevated latency.

```powershell
jcmd $javaProcessId help GC.class_histogram
jcmd $javaProcessId help GC.heap_dump
# Only after evaluating impact, access, space and retention
jcmd $javaProcessId GC.class_histogram
jcmd $javaProcessId GC.heap_dump checkout.hprof
```

On HotSpot 25, GC.heap_dump normally requests a full GC unless the -all option is used. Including unreachable objects changes the population and can increase output size. It does not make capture inexpensive. A histogram can also cause substantial disruption. Estimate space on the target file system, assess pause impact, prefer an isolated replica when possible and protect diagnostic files as sensitive data. Dumps can contain tokens, customer payloads and credentials. Never include production dumps in this handbook repository.

## 5. Implementation

Each named Java file in this section uses only the standard JDK. Use an empty directory for the lab so diagnostic artifacts remain separate from the handbook. Run the commands with the JDK 25 bin directory on PATH.

### 5.1 Minimal lab — CheckoutStall.java

**Goal.** Catch one platform thread waiting to enter a monitor while the owner is waiting for an unrelated signal. After release, inspect the corresponding JFR event. This is a deliberately slow local fixture with a bounded lifetime.

```java
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class CheckoutStall {
    public static void main(String[] args) throws Exception {
        var guard = new Object();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        var owner = Thread.ofPlatform().name("checkout-owner").start(() -> {
            synchronized (guard) {
                entered.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        try {
            if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("owner");
            var waiter = Thread.ofPlatform().name("checkout-waiter").start(() -> {
                synchronized (guard) { completed.countDown(); }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (waiter.getState() != Thread.State.BLOCKED) {
                if (System.nanoTime() - deadline >= 0) throw new AssertionError("waiter");
                Thread.sleep(10);
            }
            System.out.println("pid=" + ProcessHandle.current().pid() + " waiter=BLOCKED");
            Thread.sleep(15_000);
            release.countDown();
            if (!completed.await(5, TimeUnit.SECONDS)) throw new AssertionError("stalled");
            waiter.join();
        } finally {
            release.countDown();
            owner.join();
        }
        System.out.println("completed");
    }
}
```

Open two PowerShell windows in the same lab directory. Run the following in the first window.

```powershell
javac --release 25 -Xlint:all -Werror CheckoutStall.java
java -Xmx64m '-XX:StartFlightRecording=filename=stall.jfr,settings=profile,dumponexit=true' CheckoutStall
```

In the second, use the printed PID during the 15-second observation window. If the window expires, relaunch the fixture and use its new PID.

```powershell
$javaProcessId = 12345
jcmd $javaProcessId Thread.print -l | Select-String 'checkout-owner|checkout-waiter' -Context 0,14
jcmd $javaProcessId JFR.check
```

After the first process prints completed and exits, inspect the finished recording.

```powershell
jfr summary stall.jfr
jfr print --events jdk.JavaMonitorEnter stall.jfr | Select-String 'checkout-waiter' -Context 6,6
```

**Expected evidence.** The owner is in a timed latch wait while still holding guard. The waiter is BLOCKED on monitor entry. CountDownLatch.await does not release the unrelated monitor. Main can release the latch independently, so the dependency chain eventually clears. The monitor-enter duration event becomes available after acquisition finishes. A recording stopped too early can miss that completed event.

**Observed in the lab.** Thread.print showed checkout-owner in TIMED_WAITING and checkout-waiter in BLOCKED. JFR recorded one JavaMonitorEnter event lasting 15.0 s, with checkout-owner as previousOwner and checkout-waiter as eventThread. This connects the waiter's snapshot to the duration and the thread that previously owned the monitor.

**Repair.** For a real cache refresh, obtain slow independent data outside the critical section. Acquire the lock only to validate the current version and install the replacement. If the operation requires exclusive access to a non-thread-safe client, preserve that invariant and investigate a pool of independent clients instead. The fixture's 15 seconds are deliberate observation time.

### 5.2 Enterprise instrumentation — QuoteRecording.java

**Goal.** Measure a business operation that has a meaningful name even if the underlying library methods are shared across many endpoints. Attach a small outcome category to each event. Capture successful and failed invocations, then read the recording programmatically.

```java
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

public class QuoteRecording {
    @Name("study.QuoteLookup")
    @Label("Quote lookup")
    @Category("Handbook")
    static final class QuoteEvent extends Event {
        @Label("Outcome") String outcome;
    }

    static int lookup(boolean unavailable) {
        var event = new QuoteEvent();
        event.begin();
        try {
            if (unavailable) throw new IllegalStateException("provider unavailable");
            event.outcome = "success";
            return 2500;
        } finally {
            event.end();
            if (event.shouldCommit()) {
                if (event.outcome == null) event.outcome = "failure";
                event.commit();
            }
        }
    }

    static Map<String, Integer> read(Path file) throws Exception {
        var counts = new HashMap<String, Integer>();
        try (var events = new RecordingFile(file)) {
            while (events.hasMoreEvents()) {
                var event = events.readEvent();
                if (event.getEventType().getName().equals("study.QuoteLookup"))
                    counts.merge(event.getString("outcome"), 1, Integer::sum);
            }
        }
        return counts;
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("quote-lab-", ".jfr");
        try {
            try (var recording = new Recording()) {
                recording.enable(QuoteEvent.class).withThreshold(Duration.ZERO)
                         .withoutStackTrace();
                recording.start();
                if (lookup(false) != 2500) throw new AssertionError();
                try {
                    lookup(true);
                    throw new AssertionError("missing failure");
                } catch (IllegalStateException expected) {
                    if (!"provider unavailable".equals(expected.getMessage())) throw expected;
                }
                recording.stop();
                recording.dump(file);
            }
            var counts = read(file);
            if (!counts.equals(Map.of("success", 1, "failure", 1)))
                throw new AssertionError(counts);
            System.out.println("success=1 failure=1");
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
```

**Walkthrough.** begin and end delimit the operation. The finally block covers both exits. shouldCommit checks whether the event qualifies under the recording settings before the program adds optional details and commits. The failure still propagates to the caller. The reader consumes events incrementally and the program removes only its own temporary recording.

**Production adaptation.** The zero threshold deliberately keeps both tiny fixture calls. Recording every request at high volume can be expensive. Set thresholds or sampling according to the diagnostic question. If only slow events are recorded, their distribution is conditional on that threshold. It cannot provide an unbiased p99 for all requests. Keep identifiers, payment data and raw exception messages out of custom event fields.

## 6. Alternatives and trade-offs

| Technique | Good fit | Limitation to state in an interview |
|---|---|---|
| Metrics and histograms | Detect regression and show population impact | Aggregates lose individual request paths |
| Distributed traces | Locate queueing, dependencies and overlap in a request | Sampling and missing spans can bias conclusions |
| Repeated thread dumps | Identify persistent waits and lock ownership | Individual snapshots have no cumulative timing |
| JFR | Correlate JVM events, samples and application events | Thresholds, sampling and recording windows affect visibility |
| Heap dump | Recover object relationships and retained ownership | Sensitive, potentially disruptive and tied to a moment |
| JMH microbenchmark | Compare a narrowly defined operation under controlled JVM conditions | Does not model a service's queueing, transport or traffic |
| Service load test | Evaluate end-to-end behavior and recovery under offered demand | Requires representative data, dependencies and a capable generator |

### 6.1 Open and closed load models

A closed model maintains a population of clients. Each typically issues the next operation after the previous one completes, possibly after think time. When the server slows, the clients may generate fewer arrivals. This is appropriate for some interactive user populations.

An open model schedules arrivals independently of response completion. It fits an externally driven arrival target such as 500 incoming events per second. The generator must have sufficient concurrency and CPU. Count scheduled, actually started, dropped and completed operations separately.

**Coordinated omission** occurs when a measurement process fails to record the waiting experienced by work that would have arrived during a stall. A closed test is not inherently wrong. The mistake is using its reduced arrival rate to claim the service handled an independent fixed arrival rate. Problem 2 shows the difference numerically.

### 6.2 JMH and load tests answer different questions

JMH runs benchmark methods in a generated harness. Warm-up lets runtime profiles and compilation develop. Measurement iterations sample the chosen metric. Forks use independent JVM processes to reduce dependence on one execution history. State scopes control sharing among benchmark workers.

A hand-written nanoTime loop can accidentally time constant folding, dead-code elimination, setup, class loading or one unusually favorable CPU interval. Returning a computed result or consuming it through a JMH Blackhole makes the result observable to the harness. Vary representative inputs and keep setup outside the timed method unless setup is part of the question. Confirm equivalent behavior before comparing speed.

## 7. Production investigation

### 7.1 A repeatable incident workflow

1. **Define the symptom.** Identify the operation, deployment version, region, traffic mix, error rate, service objective and affected interval. Separate user-facing actions from internal retries.
2. **Contain harm.** If a new release is strongly implicated and a safe rollback exists, prioritize service recovery. Preserve enough diagnostic evidence without delaying mitigation for an expensive capture.
3. **Check the comparison.** Look for changed payloads, node placement, CPU quota, cache warmth, thread counts, connection limits and downstream latency. Compare healthy and affected instances at similar traffic.
4. **Locate time.** Split slow traces into queue time, CPU work, lock waits and dependencies. Correlate with GC pauses, safepoints, scheduler pressure and operating-system metrics.
5. **State a falsifiable hypothesis.** For example, a database connection is held during a 200 ms provider call. Removing that overlap should reduce connection hold and acquisition times at constant demand.
6. **Apply one change.** Preserve transaction semantics. If moving the call changes consistency, evaluate a different design instead of silently weakening the guarantee.
7. **Verify and close.** Repeat the same traffic profile. Check errors, business outcomes, CPU, memory, tail latency and recovery. Record the root mechanism, evidence, intervention, remaining risks and rollback point.

### 7.2 Design a useful load test

Use an authorized test environment with representative synthetic data. Keep the service build, JVM settings, dataset, machine limits and dependency behavior stable between runs. Example phases for a checkout service follow. The numbers illustrate test design and are not universal targets.

| Phase | Example workload | Question |
|---|---|---|
| Smoke | A few valid and invalid requests | Is correctness observable, including failures? |
| Warm-up | Gradual traffic until compilation and caches stabilize | Are cold and steady-state behavior separated? |
| Baseline | 300 scheduled requests/s for 10 minutes | Does the healthy build meet the objective? |
| Target | 500 scheduled requests/s for 15 minutes | Can the candidate sustain the required load? |
| Burst | 750 scheduled requests/s for 30 seconds | Is admission bounded and refusal explicit? |
| Recovery | Return to 300/s | Does the backlog drain without persistent degradation? |
| Soak | Representative load across several lifecycle cycles | Do retained memory, connections and background jobs stabilize? |

Record request mix and payload sizes, cache hit rates, retries, generator CPU, dropped iterations and the number of usable samples. Include unsuccessful operations in reporting. Check business invariants such as one reservation per accepted operation ID. A faster implementation that lost writes failed the experiment.

**Illustrative acceptance rule.** At 500 offered requests/s, at least 99% of all attempts must succeed within 200 ms, the error fraction must stay below 0.5%, and the backlog must return to baseline within 60 seconds after a burst. These are three separate conditions. A low p99 computed only over successes cannot establish all three.

### 7.3 Avoid common measurement mistakes

- **Sampling bias.** A trace sampler that preferentially captures errors is good for error diagnosis. Its captured durations alone may not represent normal traffic.
- **Averages across machines.** Compare hot replicas individually before combining results. A single overloaded partition can dominate the tail while most hosts are idle.
- **Profiler overhead.** Record a baseline without the additional profiler and compare application behavior. Reduce event detail or duration if observation changes the symptom.
- **Cache effects.** Separate cold-cache, warm-cache and invalidation tests. Repeatedly querying one product can hide database access and skew branch profiles.
- **Multiple changes.** If a release changes heap size, SQL, pool size and serialization together, an improvement does not identify which change helped.

## 8. Interview questions and answers

### 1. How do you start investigating a slow Java service?

I first define what became slow, for which requests and during which interval. I compare successful throughput, failures, latency distribution and offered traffic against a healthy version. Next I locate time in slow traces and choose a matching diagnostic tool. For example, connection acquisition delay calls for pool and ownership evidence before CPU tuning.

### 2. What is the practical difference between a thread dump and a heap dump?

A thread dump captures execution and waiting relationships at a moment. It helps explain lack of progress. A heap dump captures object relationships and supports retained-memory analysis. It can be much more disruptive and sensitive. A JFR recording adds a timeline of selected events, which helps decide whether either dump is warranted.

### 3. Does a large number of BLOCKED threads prove deadlock?

No. Many threads can wait for one owner that is still capable of completing. Follow the requested monitors to their owners. A cycle of indefinitely waiting exclusive owners supports a deadlock diagnosis. One slow owner with many dependents suggests contention. Compare repeated samples with completion metrics.

### 4. Why can a JVM report no deadlocked threads while requests never finish?

A saturated executor can contain workers waiting on futures whose tasks remain queued. A cross-service dependency cycle may involve a remote lock. ThreadMXBean also excludes virtual threads. Inspect task submissions, executor queues, resource ownership and trace dependencies alongside JVM lock detection.

### 5. What is the difference between allocation pressure and a memory leak?

Allocation pressure is a rate. Retention concerns objects that remain reachable. High allocation with stable post-collection occupancy can indicate temporary churn. A growing population retained beyond its intended lifetime suggests a leak. Use allocation samples for creation sites and heap paths for ownership.

### 6. Why can a low average latency hide a serious regression?

A small population of requests can become much slower while the majority remain fast. Segment by operation, outcome and relevant workload dimensions. Show sample counts, p50, p95, p99, maximum and timeout rate. Check whether the new version excludes failed requests from the chart.

### 7. Why use JFR instead of adding a timer to every method?

JFR can correlate JVM, scheduling and application events without maintaining intrusive timing code throughout the application. Focused business events are useful when library stacks lack domain meaning. Sampling and thresholds limit what can be inferred, so important service objectives still need complete metrics.

### 8. What is coordinated omission?

A test client that waits for the server before generating more requests may stop issuing work during a stall. If real arrivals would have continued, the test misses their queueing delay. Use a suitable arrival model, measure intended start versus actual start and account for dropped or delayed iterations.

### 9. Why does a JMH result differ from application performance?

A benchmark measures a specified operation with a particular state, input distribution, JVM and resource context. A service includes networking, contention, serialization and queueing. Confirm that the operation is material in the real profile, then measure the same endpoint under controlled traffic before claiming customer impact.

### 10. When is a performance change ready for release?

When it meets a predeclared objective over repeated comparable runs, preserves business correctness, stays within resource limits and recovers from overload. I would canary it with measurable rollback criteria. A single favorable benchmark or an improved average with more errors is insufficient.

## 9. Production scenarios

### 1. One endpoint slows after a database driver upgrade

**Assumption.** The database reports unchanged query execution time. Compare connection acquisition, client-side result decoding, row count and transaction hold duration for old and new versions. Capture a representative trace and JFR window. If the driver changes fetching behavior, reproduce with equal results and data size. Reject a faster implementation that silently truncates rows.

### 2. Platform threads appear idle while virtual requests pile up

**Assumption.** The team looked only at Thread.print. Inspect a virtual-thread-aware dump, connection acquisition time, permit waits, active logical requests and scheduler estimates. A free carrier cannot create a database connection. Check whether requests wait for the same saturated pool. Test admission limits and verify that expired work does not continue to accumulate.

### 3. A cache dominates a heap dump taken during an export

**Assumption.** An export deliberately materializes a large temporary index. Check whether the index should exist during that phase and whether its root path disappears after completion. Compare equivalent post-export observations over repeated runs. If a parent registry retains old indexes, remove those references. If peak use alone exceeds the budget, redesign the export around bounded pages.

### 4. CPU improves but p99 and failures get worse

**Assumption.** A change added a concurrency limiter. Count offered requests, successful completions, rejection rate, permit wait and timeout distribution. Lower CPU may simply reflect less completed work. Compare outcomes at equal offered demand. If the limit protects a failing dependency, preserve that safety goal and adjust the admission response or capacity plan explicitly.

## 10. Solved problems

### Problem 1 — Recover a fleet percentile and an honest success fraction

**Requirement.** Replica A has 100 successful requests taking 10 ms each. Replica B has one successful request taking 1,000 ms. Four other attempts timed out. Compute nearest-rank p99 over successes and the fraction of all attempts that succeeded within 200 ms. Explain why averaging the replica p99 values is wrong.

**Approach.** Merge the raw successful samples for this small exercise. Clone before sorting so the input order is preserved. Use integer ceiling arithmetic for the rank. Count timeouts in the total number of attempts. Reject invalid durations and leave the percentile undefined when there are no successes.

**Complete program — LatencyReport.java**

```java
import java.util.Arrays;
import java.util.Locale;
import java.util.OptionalLong;

public class LatencyReport {
    static OptionalLong percentile(long[] observations, int p) {
        if (p < 1 || p > 100) throw new IllegalArgumentException("percentile");
        if (observations.length == 0) return OptionalLong.empty();
        long[] copy = observations.clone();
        for (long value : copy)
            if (value < 0) throw new IllegalArgumentException("duration");
        Arrays.sort(copy);
        int rank = (int) ((p * (long) copy.length + 99) / 100);
        return OptionalLong.of(copy[rank - 1]);
    }

    static double goodFraction(long[] successes, int failures, long threshold) {
        if (failures < 0 || threshold < 0) throw new IllegalArgumentException();
        long attempts = (long) successes.length + failures;
        if (attempts == 0) throw new IllegalArgumentException("no attempts");
        long good = 0;
        for (long ms : successes) {
            if (ms < 0) throw new IllegalArgumentException("duration");
            if (ms <= threshold) good++;
        }
        return (double) good / attempts;
    }

    public static void main(String[] args) {
        long[] all = new long[101];
        Arrays.fill(all, 10);
        all[0] = 1000;
        long p99 = percentile(all, 99).orElseThrow();
        double good = goodFraction(all, 4, 200);
        if (p99 != 10 || percentile(all, 100).orElseThrow() != 1000 ||
            all[0] != 1000 || Math.abs(good - 100.0 / 105) > 1e-12)
            throw new AssertionError();
        if (percentile(new long[0], 99).isPresent() ||
            goodFraction(new long[0], 3, 200) != 0 ||
            goodFraction(new long[]{200}, 0, 200) != 1)
            throw new AssertionError();
        System.out.printf(Locale.ROOT, "success p99=%d ms, good attempts=%.2f%%%n",
                          p99, 100 * good);
    }
}
```

**Walkthrough.** The position is ceiling(0.99 × 101) = 100. The first 100 sorted observations are 10 ms. The slow successful request occupies position 101. Averaging the two replica p99 values gives 505 ms, which describes neither the fleet percentile nor an observed latency. The successful-within-threshold count is 100 out of 105 attempts, or 95.24%. The 99% service objective fails despite a successful-request p99 of 10 ms.

**Cost and limits.** Sorting takes O(n log n) time and the copy takes O(n) space. Counting good attempts is O(n) time and O(1) extra space. For continuous telemetry, use mergeable histogram counts and a defined window. Bucket interpolation and discrete nearest-rank arithmetic can yield different estimates. State which convention generated the reported number.

### Problem 2 — Expose latency hidden by the load generator

**Requirement.** One FIFO worker normally completes a job in 10 ms. The first job takes 110 ms. Model ten operations. Compare an open schedule issuing one every 10 ms with a single closed client sending the next request immediately after the previous reply.

**Approach.** Use a deterministic event simulation instead of sleeps. For an open arrival i, the scheduled time is i × 10. Service starts at the later of arrival and worker availability. For a closed client, arrival equals the previous completion. Measure from the respective arrival time.

**Complete program — ArrivalModel.java**

```java
import java.util.Arrays;

public class ArrivalModel {
    static long[] simulate(long[] service, long interval, boolean open) {
        if (interval <= 0) throw new IllegalArgumentException("interval");
        long[] latency = new long[service.length];
        long freeAt = 0;
        for (int i = 0; i < service.length; i++) {
            if (service[i] < 0) throw new IllegalArgumentException("service");
            long arrival = open ? Math.multiplyExact((long) i, interval) : freeAt;
            long start = Math.max(arrival, freeAt);
            freeAt = Math.addExact(start, service[i]);
            latency[i] = freeAt - arrival;
        }
        return latency;
    }

    public static void main(String[] args) {
        long[] service = {110, 10, 10, 10, 10, 10, 10, 10, 10, 10};
        long[] open = simulate(service, 10, true);
        long[] closed = simulate(service, 10, false);
        if (Arrays.stream(open).anyMatch(t -> t != 110) ||
            !Arrays.equals(closed, service)) throw new AssertionError();
        if (simulate(new long[0], 10, true).length != 0 ||
            !Arrays.equals(simulate(new long[]{15, 1, 1}, 10, true),
                           new long[]{15, 6, 1})) throw new AssertionError();
        System.out.println("open mean=" + Arrays.stream(open).average().orElseThrow());
        System.out.println("closed mean=" + Arrays.stream(closed).average().orElseThrow());
    }
}
```

**Walkthrough.** The first job finishes at 110 ms. The second open arrival occurs at 10 ms, waits 100 ms, then executes for 10 ms. It finishes at 120 ms with a latency of 110 ms. Every later job sees the same delay because after the stall, the worker only matches the arrival rate. There is no spare capacity to drain the backlog.

The closed client sends its second request at 110 ms. It observes 10 ms for each remaining request. Its mean is (110 + 9 × 10) / 10 = 20 ms. The open model's mean is 110 ms. Both execute the same service durations, but the arrival schedules differ. A faster generator alone cannot fix a mismatch between the test model and the real workload.

**Cost and limits.** O(n) time and O(n) output space. A running mean would need only O(1) extra space. This single-worker model excludes retries, network delay, concurrency limits and refusals. It illustrates a measurement mechanism, not a service benchmark.

### Problem 3 — Benchmark two equivalent tenant-prefix parsers with JMH

**Requirement.** For a non-null string, return the portion before the first literal pipe. If the delimiter is absent return the original value. A leading pipe gives the empty string. Compare an existing regular-expression split with a direct search. The question concerns the first field only, without quoting or escaping.

**Approach.** Validate equivalent results in setup. Parameterize three inputs and return the computed value so the harness can consume it. Use separate JVM forks, warm-up and measurement iterations. Include the GC profiler to compare allocation per operation.

**File layout** · Create a separate scratch directory containing pom.xml and study/TenantPrefix.java. This small lab uses Maven only to resolve dependencies. The JDK 25 compiler runs the JMH annotation processor explicitly. No changes to the handbook repository are required.

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>study</groupId>
  <artifactId>performance-lab</artifactId>
  <version>1.0</version>
  <dependencies>
    <dependency>
      <groupId>org.openjdk.jmh</groupId>
      <artifactId>jmh-core</artifactId>
      <version>1.37</version>
    </dependency>
    <dependency>
      <groupId>org.openjdk.jmh</groupId>
      <artifactId>jmh-generator-annprocess</artifactId>
      <version>1.37</version>
    </dependency>
  </dependencies>
</project>
```

**Complete benchmark — study/TenantPrefix.java**

```java
package study;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class TenantPrefix {
    @Param({"T7|paid", "merchant-12345|paid|US", "unqualified"})
    public String input;

    static String split(String s) {
        return s.split("[|]", 2)[0];
    }

    static String scan(String s) {
        int cut = s.indexOf('|');
        return cut < 0 ? s : s.substring(0, cut);
    }

    @Setup
    public void validate() {
        for (String s : new String[]{input, "", "|x", "x|", "x||y", "x", "é|x"}) {
            if (!split(s).equals(scan(s))) throw new AssertionError(s);
        }
    }

    @Benchmark public String splitPrefix() { return split(input); }
    @Benchmark public String scanPrefix() { return scan(input); }
}
```

**PowerShell commands** · Use Maven 3.9.x and JDK 25. On Linux or macOS use a colon instead of the Windows semicolon between classpath entries.

```powershell
mvn -B -q org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies '-DoutputDirectory=lib'
New-Item -ItemType Directory -Path classes -Force
javac --release 25 -encoding UTF-8 -cp 'lib/*' -processor org.openjdk.jmh.generators.BenchmarkProcessor -d classes study/TenantPrefix.java
java -cp 'classes;lib/*' org.openjdk.jmh.Main 'study.TenantPrefix' -prof gc -foe true
```

For a quick wiring check, append `-f 1 -wi 1 -i 1 -w 100ms -r 100ms` to the java command. Do not report those short-run scores as the measured comparison. The full configuration runs two methods × three inputs × two forks, each with three warm-up iterations and five measured iterations. Allow time for JVM startup and harness overhead.

**Walkthrough.** For `merchant-12345|paid|US`, both methods produce `merchant-12345`. The split path requests a maximum of two fields and discards the second. The direct path searches for the literal separator and constructs only the needed prefix. For `unqualified`, scan can return the input reference. The setup also covers empty strings, trailing separators, adjacent separators and a non-ASCII prefix.

**Interpretation.** Compare AverageTime in ns/op and gc.alloc.rate.norm in B/op for the same input. A lower nanoseconds-per-operation score is better for this mode. Check variability across forks and inspect generated code or profiles if the outcome looks implausible. The GC profiler estimates allocation, not retained heap. JMH 1.37 can emit a Java 25 warning about its internal use of sun.misc.Unsafe. The warning was visible during verification.

**Measured example.** One local Temurin 25.0.5.1+2 run used the full annotations above and the GC profiler. Each timing shows the JMH score and reported error across ten measured iterations. Allocation is rounded to the nearest byte per operation.

| Input case | Scan ns/op | Split ns/op | Scan B/op | Split B/op |
|---|---:|---:|---:|---:|
| Short prefix T7 | 18.25 ± 2.10 | 240.08 ± 35.28 | 48 | 1,080 |
| Longer prefix merchant-12345 | 19.81 ± 2.83 | 302.47 ± 52.92 | 56 | 1,088 |
| No delimiter | 7.97 ± 2.02 | 158.15 ± 28.07 | ≈0 | 848 |

The direct scan used less time and allocation for all three fixtures. The no-delimiter scan returned the input directly. Before changing an endpoint, check how often the parser runs and how much of the request it accounts for. At one parse per request, even a 300 ns saving is only 0.0003 ms.

**Complexity and limits.** For an input of length n, the direct scan is O(n) worst case, with up to O(n) storage for a copied prefix. The simple delimiter split also scales linearly for this pattern, with different allocation and setup costs. This comparison says nothing about every regex or every String.split implementation path. Production traffic includes a distribution of input lengths, delimiters and character encodings. Test that mix before generalizing.

### Run the remaining standalone examples

```powershell
javac --release 25 -Xlint:all -Werror QuoteRecording.java LatencyReport.java ArrivalModel.java
java QuoteRecording
java LatencyReport
java ArrivalModel
```

Expected output

```text
success=1 failure=1
success p99=10 ms, good attempts=95.24%
open mean=110.0
closed mean=20.0
```

The live monitor lab in §5.1 and the JMH benchmark in problem 3 have separate run commands.

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| p99 rises | Identify affected requests, sample count, error rate and what is being timed. |
| Low CPU, slow service | Check queue age, connection waits, lock owners and downstream spans. |
| Persistent BLOCKED threads | Draw the wait-for graph and inspect the owner's ability to progress. |
| Heap growth | Compare equivalent workload phases and find retained paths to long-lived owners. |
| JFR | Match event settings, timestamps and thresholds to the question. |
| Wide flame-graph frame | Check sample type and inclusive versus self cost. |
| Multiple replicas | Merge compatible distributions before calculating percentiles. |
| Load generation | Compare offered, started, completed and dropped work. |
| JMH | Validate semantics, consume results, warm up, fork and test representative inputs. |
| Release decision | Check correctness, steady state, overload behavior and recovery against predeclared criteria. |

**Interview-ready answer to the opening incident**

“I would identify slow traces from the affected release and separate queueing, connection acquisition, execution and downstream time. The example points to connection waits, so I would compare active connections and transaction hold times before adding workers. I would test whether shortening an unnecessarily long connection hold reduces acquisition latency at equal traffic. I would verify the tail, errors and business outcomes, then canary the change with a rollback threshold.”

**Java 8 comparison.** Java 8 has jcmd on supported JDK distributions, but available commands and JFR packaging vary by vendor and update. Verify the installed tools rather than copying Java 25 flags. The standard jdk.jfr API used by QuoteRecording arrived with JDK 11. Virtual-thread-aware diagnosis applies to modern JDKs. The percentile, workload and experiment-design principles apply across releases.

## 12. References

- The Java 25 [jcmd manual](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jcmd.html) documents command syntax, impact and heap capture options. The [jfr manual](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jfr.html) describes summary, print and view.
- [Event](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/Event.html) and [RecordingFile](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/consumer/RecordingFile.html) specify custom event recording and offline consumption. [ThreadMXBean](https://docs.oracle.com/en/java/javase/25/docs/api/java.management/java/lang/management/ThreadMXBean.html) and the [virtual threads guide](https://docs.oracle.com/en/java/javase/25/core/virtual-threads.html) explain monitoring scope and modern thread dumps.
- The [Java 25 memory leak troubleshooting guide](https://docs.oracle.com/en/java/javase/25/troubleshoot/troubleshooting-memory-leaks.html) covers memory investigation and heap evidence.
- The [OpenJDK JMH project](https://github.com/openjdk/jmh) explains benchmark generation and execution. Its examples cover [dead-code elimination](https://raw.githubusercontent.com/openjdk/jmh/master/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_08_DeadCode.java) and [constant folding](https://raw.githubusercontent.com/openjdk/jmh/master/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_10_ConstantFold.java).
- [Prometheus histogram guidance](https://prometheus.io/docs/practices/histograms/) discusses quantile aggregation. The [Grafana k6 guide to open and closed workloads](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/) explains how response time can influence the actual arrival rate.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B06 — Virtual threads and concurrency choices](B06-virtual-threads-and-concurrency-choices.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B07 completes generation of Volume B.** Next is **C01 — Complexity, arrays and hashing** (P0). Use `NEXT` to generate C01 or `READ AND NEXT` to confirm B07 as read and generate C01.

**Verification.** The four standalone programs compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror` and passed their checks. The disposable JVM lab used Thread.print, Thread.dump_to_file, GC.heap_info and JFR.check. The finished recording was inspected with jfr summary, print and view. JMH 1.37 ran both methods for all three inputs with two forks each. Heap capture commands are illustrative. The arrival model is a simulation. No production JVM or remote load target was used.
