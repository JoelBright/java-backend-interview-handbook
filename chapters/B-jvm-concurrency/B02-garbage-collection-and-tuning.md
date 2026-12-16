# B02 — Garbage collection and tuning

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · B01 introduced JVM memory areas, reachability and process memory. This chapter restates the concepts needed to reason about collection.
- **Environment** · JDK 25 with HotSpot. All five named programs are standalone and use permanent Java APIs. Collector flags and log formats are implementation-specific.
- **Audience** · Senior backend developers, technical leads and architects making latency, capacity and reliability decisions.

By the end, you should be able to trace an object through a collection, compare G1, Parallel GC and ZGC, interpret a pause log, estimate heap headroom and test a tuning hypothesis without confusing correlation with causation.

[Fundamentals](#3-fundamentals) · [Collectors](#4-internal-mechanics) · [Logging lab](#5-implementation) · [Investigation](#7-production-tuning) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A checkout service has a 200 ms p99 latency objective. During a sale, p99 reaches 420 ms. A dashboard shows a 380 ms G1 concurrent mark cycle. A teammate concludes that GC stopped the service for almost the entire slow request.

**What does that number measure?** A concurrent cycle includes time when the application can run. To establish a direct stop, look for pause intervals or safepoint evidence that overlap the request. If the longest pause was 8 ms, investigate CPU competition, allocation stalls, queue buildup and downstream latency as well. A brief pause can start a backlog that lasts longer than the pause itself.

Garbage collection automatically reclaims storage that the application can no longer reach. It costs CPU time, memory bandwidth and working space. Some collectors concentrate more work into pauses. Others perform more alongside the application. The right comparison is whether a configuration meets the service objective **at the required traffic level and resource budget**.

The incident numbers are illustrative. The lab below produces real logs on the reader's own machine.

## 3. Fundamentals

### 3.1 Roots, reachability and object lifetime

Think of the heap as a directed graph. Objects are vertices. References are edges. A tracing collector starts with roots and follows relevant edges to discover live objects. Examples include references still needed by executing threads, references held through live classes and strong JNI handles.

```text
Conceptual strong-reference graph during a request

worker frame ──→ request ──→ decoded payload
                    │
                    └──────→ customer ←── active session cache

detached node A ←────→ detached node B
```

If the request finishes and nothing else retains it, the request and payload become eligible for collection. The customer remains reachable through the cache. A and B can be reclaimed even though they point to each other. A local variable's textual scope alone does not guarantee continued reachability if its value is no longer needed.

A collector can keep objects alive longer than the application needs them. Conversely, it cannot infer that a reachable cache entry is obsolete. A memory leak in managed code is often an ownership error. Ask which path should have disappeared and who was responsible for removing it.

| Reference strength | Consequence for reclamation |
|---|---|
| Strong | A live strong path keeps the referent reachable. |
| Soft | The collector has discretion to clear softly reachable objects in response to memory demand. Predictable cache sizing requires an explicit policy. |
| Weak | Weak references do not keep an otherwise weakly reachable object alive. Queue notification can arrive later than clearing. |
| Phantom | The referent cannot be retrieved through get. A reference queue supports cleanup bookkeeping after the appropriate reachability transition. |

The collector does not promise a deadline for releasing resources. Close sockets, files and database connections explicitly. Calling System.gc requests collection. The JVM may ignore the request or handle it differently under different flags and collectors. Tests that require a weak reference to clear within a fixed sleep interval are unreliable.

### 3.2 Why generations help

Many service allocations are short-lived. A request may create thousands of parsing and mapping objects while only a few entries survive in a cache. This observation is the **weak generational hypothesis**. It motivates frequent collection of younger objects and less frequent processing of longer-lived data.

```text
Typical G1 path for an ordinary small allocation

allocation → Eden ── young pause ──┬── dead → space reusable
                                   └── live → survivor region
                                                  │
                                later collections ├── dead
                                                  └── promoted → old region
```

This is a conceptual G1 path. Survival thresholds and available space affect promotion. A survivor can move to old storage sooner than expected. G1 humongous objects take a different path. The diagram does not describe a mandatory layout for every Java collector.

**The old-to-young problem.** Suppose a long-lived shopping cart acquires a new line item. The cart may be the only reference to that young object. A young collection cannot ignore this edge. A write barrier is code associated with a reference update that lets the collector record useful information. G1 uses card tracking and remembered sets to help find references entering the regions being collected. The collector can inspect relevant locations rather than rescan the entire old generation on every young pause.

A GC write barrier and a Java Memory Model happens-before relationship serve different purposes. The first supports collector bookkeeping. The second determines what application threads may observe. A GC barrier does not make a shared ArrayList safe for concurrent writes.

### 3.3 Allocation rate, survival and promotion

| Quantity | How to estimate it | What it helps explain |
|---|---|---|
| Allocation rate | Allocated bytes over a measured interval divided by elapsed time | How quickly allocation space is consumed |
| Survival | Live bytes carried out of a collection relative to the relevant input population | How much data needs copying or continued tracking |
| Promotion rate | Bytes entering old storage through promotion per unit time | How quickly longer-lived occupancy grows |
| Live set | Reachable data estimated after comparable reclamation cycles | The minimum workload-dependent memory floor |
| Pause fraction | Sum of non-overlapping GC stop intervals divided by observation time | Direct wall-clock interruption in that window |

A service allocating 600 MiB/s with a stable live set may have temporary object churn. A second service allocating just 15 MiB/s can still exhaust its heap if it permanently retains 5 MiB/s. At a sustained 5 MiB/s, 600 MiB of free space disappears in roughly two minutes before allowing for other changes.

Do not infer allocated bytes from the difference between two heap-used samples. If an application allocates 500 MiB while the collector reclaims 490 MiB, the net change is only 10 MiB. Likewise, a rise in old occupancy can include direct old allocations as well as promotions. Use allocation profiles, collector-specific counters and aligned time windows.

### 3.4 Vocabulary that changes the diagnosis

- **Stop-the-world (STW)** means application threads must stop for a VM operation. The time needed to reach a safepoint can contribute to the disruption. Safepoints also occur for reasons unrelated to GC.
- **Parallel** means multiple workers cooperate on an operation. A parallel GC phase may still stop the application.
- **Concurrent** means collector work overlaps application execution. The work can still compete for CPU and memory bandwidth.
- **Evacuation** copies live objects out of selected regions so those regions can be reused. It needs destination space and reference updates.
- **Compaction** brings live data together to reduce fragmentation. A heap can have enough free bytes in total yet lack a sufficiently large contiguous allocation area.
- **Allocation stall** means an allocating thread has to wait for space. A service can experience this delay even when global pauses are short.

Avoid using minor, major and full as universal synonyms across collectors. Start with the collector name and the actual event label.

## 4. Internal mechanics

### 4.1 The allocation fast path

For many ordinary HotSpot allocations, a thread allocates from a thread-local allocation buffer (TLAB) inside the heap. When enough space remains, the operation can advance a pointer and initialize the new object. A TLAB refill is not automatically a garbage collection. The VM can supply another allocation area if sufficient space is available.

Large objects can follow other paths. JIT escape analysis may also eliminate a source-level allocation entirely. In a profiler, look at allocated bytes and representative allocation sites. Counting occurrences of new in source code misses arrays created by libraries and allocations removed by optimization.

### 4.2 G1 — predict the cost of collecting regions

G1 is the default on most HotSpot server configurations. Confirm the actual choice in the startup log. G1 divides the heap into equal-sized regions whose roles can change over time. A young collection normally evacuates Eden and survivor regions. A mixed collection also includes selected old regions.

```text
Illustrative G1 cycle, simplified

young pauses → Concurrent Start pause → concurrent marking
                                             │
                             young pauses can still occur
                                             ↓
                               Remark → Cleanup
                                             ↓
                       Prepare Mixed → mixed pauses → young-only phase
```

1. **Young collection.** Trace incoming references, evacuate surviving objects and reclaim the selected regions. How much survives often matters more than how much dies.
2. **Concurrent start and marking.** A young pause can start a marking cycle. G1 uses a snapshot-at-the-beginning approach. A pre-write barrier can preserve an old reference when the application overwrites it during marking. Objects that die during the cycle can remain counted live until later.
3. **Remark and cleanup.** Short stop phases complete marking and help prepare reclamation. Candidate old regions are assessed for reclaimable space and expected cost.
4. **Mixed collections.** G1 adds selected old regions to young collections over multiple pauses. An entirely live region offers little benefit for the cost of moving its objects.
5. **Failure path.** If there is insufficient destination space, evacuation can fail. If reclamation cannot keep up, a stop-the-world Full GC may follow. Find the cause in the preceding events before changing flags.

**Pause budgeting.** `-XX:MaxGCPauseMillis=100` expresses a goal in milliseconds. It is neither an individual pause guarantee nor an endpoint latency SLA. G1 adjusts the collection set and young-generation sizing to balance competing goals. Forcing a fixed young size with `-Xmn` can deprive G1 of a major control. Start with a justified heap and defaults, then test one change at a time.

**Initiating heap occupancy.** Adaptive IHOP uses observations such as marking duration and old-generation allocation to decide when to start marking. If old space fills before a cycle can complete, inspect the allocation burst, marking time, CPU quota and available headroom. Do not copy a fixed occupancy percentage from an unrelated application.

**Humongous objects.** In G1, objects at least half a region in size are humongous. They use a contiguous run of old regions. Object headers and alignment count. With 2 MiB regions, an array with a 1 MiB payload already crosses the threshold once its header is included. The tail of the final region may be unusable for other objects. Inspect humongous region counts and payload distributions. Chunking large operations can help when the data model allows it. Changing region size also changes collection granularity.

### 4.3 Parallel GC — optimize completed work

Select Parallel GC with `-XX:+UseParallelGC`. It uses parallel workers during stop-the-world collections. Young collection copies surviving objects, and old-generation collection can compact live data. Application threads generally wait while the collector performs this work.

This can be a good fit for a nightly settlement batch with several cores and a completion deadline. Spending more time in one pause can be acceptable if the entire job finishes faster. Compare rows processed per second, wall time, CPU consumption and peak memory. Timeouts on external connections can still make long pauses costly even for a batch.

Parallel GC's adaptive sizing considers pause, throughput and footprint objectives. A tighter pause goal may reduce generation size and increase frequency. For its throughput goal, `-XX:GCTimeRatio=99` corresponds to a target GC fraction of 1 / (1 + 99), or 1%. A target can be infeasible. It does not cap actual GC time.

### 4.4 Generational ZGC — move more work out of pauses

Select ZGC on Java 25 with `-XX:+UseZGC`. ZGC performs much of marking and relocation concurrently. Colored references carry collector metadata. Load and store barriers help the runtime maintain correct references as objects move and help track intergenerational references. The collector can process young and old generations at different frequencies.

Very short global pauses are valuable for latency-sensitive services. The trade-off is concurrent CPU work, barrier overhead and enough free capacity to keep allocating while reclamation proceeds. **Short GC pauses do not rule out allocation stalls.** Check whether allocation bursts outpace reclamation or CPU throttling slows concurrent workers.

`-XX:SoftMaxHeapSize` gives ZGC a preferred heap target below or equal to the hard maximum. For example, with `-Xmx2g -XX:SoftMaxHeapSize=1536m`, ZGC can exceed 1536 MiB up to the 2 GiB maximum to cope with pressure. Plan container headroom against the hard limit and other memory uses. A soft target provides no container-level enforcement.

| Release | Relevant change |
|---|---|
| Java 8 | Parallel GC was a typical server-class default. Many older examples use PrintGCDetails and Xloggc. |
| Java 9 | G1 became the default on server-class configurations. Unified GC logging uses -Xlog. |
| Java 21 | Generational ZGC was opt-in with UseZGC and ZGenerational. |
| Java 23 | Generational mode became the ZGC default. |
| Java 24–25 | Non-generational ZGC was removed in 24. Use UseZGC alone for the Java 25 lab. |

The exact collector set depends on the build and platform. Serial GC can be a reasonable baseline for very small heaps or limited CPUs. This chapter concentrates on the three collectors in the syllabus.

## 5. Implementation

Use an empty working directory and a JDK 25 shell. Each named Java block is a complete source file. The first program tests reference behavior without relying on collector timing. The second creates a repeatable, bounded amount of allocation pressure. The remaining three are worked solutions in section 10.

### 5.1 Minimal program — ReferenceQueueDemo.java

A common test drops a reference, calls System.gc and sleeps. It can pass on one JVM and fail on another. Test queue handling deterministically by explicitly clearing and enqueuing reference objects. This demonstrates the API contract separately from a collector's scheduling policy.

```java
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

public class ReferenceQueueDemo {
    public static void main(String[] args) {
        var queue = new ReferenceQueue<Object>();
        Object key = new Object();
        var cleared = new WeakReference<>(key, queue);
        cleared.clear();
        if (cleared.get() != null || queue.poll() != null)
            throw new AssertionError("clear must not enqueue");

        var queued = new WeakReference<>(key, queue);
        if (!queued.enqueue() || queued.get() != null)
            throw new AssertionError("explicit enqueue");
        if (queue.poll() != queued || queue.poll() != null)
            throw new AssertionError("queue identity");
        Reference.reachabilityFence(key);
        System.out.println("cleared separately, one notification consumed");
    }
}
```

The strong key is deliberately kept alive through the checks. On Java 25 explicit enqueue clears the reference and attempts to append it to its registered queue. The application obtains the reference wrapper from poll. No collection is required. A real cleanup mechanism must keep the wrappers reachable while awaiting events and must handle delayed processing.

### 5.2 Service simulation — AllocationReplay.java

A settlement consumer decodes fixed-size message bodies and retains a bounded number of recent bodies. Compare two retention windows using the same payload count. This lets us vary lifetime while holding total payload allocation constant.

```java
import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.util.Locale;

public class AllocationReplay {
    static final int SIZE = 16 * 1024;
    static final int MESSAGES = 16_384;

    public static void main(String[] args) {
        int slots = args.length == 0 ? 32 : Integer.parseInt(args[0]);
        if (slots < 1 || slots > 1024) throw new IllegalArgumentException("slots");
        byte[][] recent = new byte[slots][];
        long checksum = 0;
        for (int i = 0; i < MESSAGES; i++) {
            byte[] body = new byte[SIZE];
            body[0] = (byte) i;
            body[SIZE - 1] = (byte) (i >>> 8);
            recent[i % slots] = body;
            checksum += Byte.toUnsignedInt(body[0]);
        }
        if (checksum != 2_088_960L) throw new AssertionError(checksum);
        for (int i = MESSAGES - slots; i < MESSAGES; i++) {
            byte[] body = recent[i % slots];
            if (body[0] != (byte) i || body[SIZE - 1] != (byte) (i >>> 8))
                throw new AssertionError("bad retained body");
        }
        System.out.printf(Locale.ROOT, "payloadMiB=%d retainedKiB=%d checksum=%d%n",
                (long) MESSAGES * SIZE / (1024 * 1024), slots * SIZE / 1024, checksum);
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans())
            System.out.printf("%s count=%d timeMs=%d%n",
                    gc.getName(), gc.getCollectionCount(), gc.getCollectionTime());
        Reference.reachabilityFence(recent);
    }
}
```

The application creates 16,384 payload arrays of 16 KiB each, or 256 MiB of payload over the run. With 32 slots it holds 512 KiB of final payload. With 1,024 slots it holds 16 MiB. Headers, the outer array, temporary allocations and runtime activity are additional. Total bytes allocated over time can greatly exceed the maximum heap because space is reused.

The printed management counters are collector-specific, can be approximate and can report −1 when undefined. Some collectors expose separate cycle and pause beans. Summing all their elapsed times can count overlapping work. Use individual log events for the pause exercise.

### 5.3 Run the same input under three collectors

```powershell
javac --release 25 -Xlint:all -Werror ReferenceQueueDemo.java AllocationReplay.java
java ReferenceQueueDemo
java -Xms64m -Xmx128m -XX:+UseG1GC '-Xlog:gc*,safepoint:file=g1.log:uptime,level,tags' AllocationReplay 32
java -Xms64m -Xmx128m -XX:+UseG1GC '-Xlog:gc*,safepoint:file=g1-long.log:uptime,level,tags' AllocationReplay 1024
java -Xms64m -Xmx128m -XX:+UseParallelGC '-Xlog:gc*,safepoint:file=parallel.log:uptime,level,tags' AllocationReplay 32
java -Xms64m -Xmx128m -XX:+UseZGC '-Xlog:gc*,safepoint:file=zgc.log:uptime,level,tags' AllocationReplay 32
Select-String -Path g1.log -Pattern 'Using G1|Pause Young|Pause Full|Humongous regions'
Select-String -Path zgc.log -Pattern 'Pause|Concurrent|Allocation Stall'
```

Expected application summaries, excluding variable collector counters

```text
cleared separately, one notification consumed
payloadMiB=256 retainedKiB=512 checksum=2088960
payloadMiB=256 retainedKiB=16384 checksum=2088960
payloadMiB=256 retainedKiB=512 checksum=2088960
payloadMiB=256 retainedKiB=512 checksum=2088960
```

The small heaps are intentional lab settings. The short run includes startup, compilation and management initialization. Treat the experiment as a way to learn the logs. It cannot rank collectors for a production workload. At fixed 32 slots each collector should finish the same business work. Changing only G1's slot count separately tests the effect of retention.

### 5.4 How to read a G1 event

The following shortened, illustrative lines use deliberately round figures. Spaces in the tag columns can vary.

```text
[3.100s][info][gc,start] GC(12) Pause Young (Normal) (G1 Evacuation Pause)
[3.106s][info][gc,heap ] GC(12) Old regions: 20->22
[3.106s][info][gc,heap ] GC(12) Humongous regions: 3->3
[3.106s][info][gc      ] GC(12) Pause Young (Normal) (G1 Evacuation Pause) 80M->30M(128M) 6.000ms
[3.110s][info][gc      ] GC(13) Concurrent Mark Cycle
[3.490s][info][gc      ] GC(13) Concurrent Mark Cycle 380.000ms
```

- GC(12) ties the start, heap details and completion together. Count the completed pause once. The safepoint covering the same pause can also appear in the log.
- The last field of the completed young event gives 6 ms. The before/after figures show an approximate 50 MiB drop in heap occupancy. The parenthesized 128M is the reported heap capacity at that point. It need not equal the configured maximum.
- Old region count increased by two. Two more regions in use do not imply precisely two full regions of promotion. Occupancy within each region can differ.
- The humongous region count stayed at three. These are regions, not necessarily three separate objects.
- The concurrent cycle's 380 ms is elapsed cycle time. Inspect actual pause entries within that interval separately. A concurrent cycle can overlap other events.

For wall-clock correlation with distributed traces, include a wall-clock decorator as well as uptime. An illustrative bounded logging configuration is `-Xlog:gc*,safepoint:file=gc-%p.log:time,uptime,level,tags:filecount=5,filesize=20M`. Check writable storage, rotation, ingestion and retention on the target platform. Rotate separately for each process and avoid publicly accessible diagnostic directories.

## 6. Alternatives and trade-offs

| Collector | Starting hypothesis | Main risk to test | Useful evidence |
|---|---|---|---|
| G1 | Mixed service workload needing a balance between pauses and throughput | High survival, late marking, evacuation failure, humongous allocation | Pause distribution, phase times, old occupancy, evacuation and region logs |
| Parallel GC | CPU-rich batch processing where elapsed job time dominates | Long individual pauses and connection timeouts | Completed records/s, total job time, pause maximum and resource cost |
| Generational ZGC | Strict tail-latency objective with room for concurrent work | CPU contention or allocation stalls despite short pauses | Application latency, stall events, allocation rate, CPU quota and free capacity |
| Serial GC | Small workloads with a small CPU or memory budget | Single-worker collection pauses grow with workload | Memory footprint, startup cost and maximum acceptable interruption |

**Example decision.** An API with a tight tail objective and high allocation may merit a ZGC trial. If the container is already CPU-throttled, first measure whether concurrent work can finish. A G1 service that meets its objectives under sustained peak load has no inherent need to switch. A batch processor should be compared on successful job completion time under the same correctness and resource constraints.

## 7. Production tuning

### 7.1 Size the heap against two constraints

The process must fit its environment, and the heap must support the workload. Treat both as estimates to validate.

```text
Container-side ceiling ≈ container limit − peak non-heap allowance − safety margin
Workload-side need     ≈ comparable live set + allocation runway + working reserve
```

Consider a hypothetical container limited to 2,048 MiB. Measurements suggest 480 MiB for non-heap and other applicable container costs, plus a separate 256 MiB safety margin. That leaves a planning ceiling of 1,312 MiB for the heap. If the live set is 800 MiB, peak allocation is 300 MiB/s for a 1.2 second interval without useful reclamation, and 200 MiB is reserved for other collector needs, the estimate becomes 800 + 360 + 200 = 1,360 MiB. This exceeds the ceiling by 48 MiB.

This model assumes no reclaim during the interval and non-overlapping allowances. Some allocations will die and be reclaimed sooner. Other bursts may last longer. Avoid double-counting bytes already included in a measured peak. The calculation is a way to expose incompatible assumptions, not a formula for a universal Xmx.

**Response.** Reduce retention, bound concurrency or batch size, reduce allocation per request, provide more CPU to finish concurrent work sooner, or revise the container budget. Validate the chosen change with the original traffic pattern. A selected Xmx of 1,360 MiB would violate the stated safety budget.

### 7.2 Decide what to change first

| Observation | First investigation | Candidate experiment |
|---|---|---|
| Frequent brief young pauses, stable old occupancy | Allocation sites and request rate | Remove one redundant payload copy and compare bytes per completed request |
| Long G1 object-copy phases | Survivor volume, in-flight batches and worker CPU | Reduce the number of simultaneously live records |
| Repeated G1 Full GC | Preceding evacuation failures, humongous regions, explicit requests, marking progress | Correct the observed cause before changing pause goals |
| ZGC allocation stalls | Peak allocation, free space and CPU throttling during concurrent cycles | Give measured headroom or restrict admitted work |
| Rising post-cycle occupancy at comparable load | Retained classes and paths to live owners | Bound caches, clear queues or fix obsolete registrations |
| Latency spikes without matching pauses | CPU limits, non-GC safepoints, locks, network and queue time | Correlate per-request spans with the system timeline |

### 7.3 Conduct a controlled experiment

1. State the objective in service terms. For example, sustain 1,500 successful requests/s with p99 below 200 ms, unchanged error rate and sufficient memory margin. These figures are sample acceptance criteria.
2. Capture JDK build, collector, flags, heap range, container limits, traffic mix, payload distribution, cache warm-up and downstream behavior. Establish the actual collector from logs.
3. Use a warm-up and a measured period long enough to observe relevant cycles. Include steady traffic, a burst, a slow consumer and recovery. Record the offered load as well as successful throughput. A load generator that waits for every response before sending more work can hide queueing under overload.
4. Change one variable. If switching collectors, start with comparable resource budgets and avoid carrying collector-specific flags into the other configuration.
5. Compare repeated trials. Report request p50, p95, p99, errors, throughput, CPU, memory headroom, allocation rate, pause distribution and stalls. Do not average per-instance p99 values into a fleet p99. Merge compatible histograms or use the underlying samples.
6. Canary the candidate with rollback criteria. Restore the previous JDK and flags if latency, failure rate or memory margin regresses. Keep the data needed to reproduce the comparison.

### 7.4 Flags that deserve a reason

`-Xms` supplies the initial and minimum heap sizing choice, while `-Xmx` caps the heap. Equal values can reduce resizing variability at the cost of flexibility. A fixed heap does not mean every page is immediately resident. Pre-touching memory changes startup behavior and should be evaluated against deployment deadlines.

Avoid treating a larger heap, a lower pause goal or more GC workers as automatic improvements. Extra workers on a CPU-limited container can increase contention. Disabling explicit GC blindly can also affect libraries that use explicit collection requests. Identify the caller and its resource contract first.

Heap dumps, detailed allocation profiles and diagnostic artifacts can contain application data or consume substantial disk. Use appropriate access controls and collection windows. For service telemetry, prefer aggregate labels such as operation and collector type over request IDs.

## 8. Interview questions and answers

### 1. Why can a tracing collector reclaim a circular linked list?

The objects can reference each other without any live root path reaching them. A tracing collector follows reachable edges from roots. A disconnected cycle can be reclaimed. A single reachable listener or static registry pointing into the cycle changes the answer.

### 2. Why can a young collection take a long time when most objects die young?

The total number of dead objects is a poor standalone pause predictor. Look at surviving bytes, references entering the collection set, root scanning, reference processing and the CPU the collector actually receives. A burst that keeps a batch live across several pauses can increase copying and promotion.

### 3. Does a G1 mixed collection collect the entire old generation?

No. It includes selected old regions alongside young regions. G1 spreads old-region reclamation across pauses according to estimated cost and reclaimable space. A Full GC is a different event. Check the actual event labels and preceding causes.

### 4. How does a remembered set differ from a GC root?

A root is a starting reference for reachability analysis. A remembered set summarizes potential incoming references so a partial collection can discover edges from outside its collection set. It can include conservative entries that need scanning. It is a mechanism for finding relevant edges efficiently.

### 5. Can a 100 ms G1 pause goal guarantee 100 ms response times?

No. The pause goal is an input to GC ergonomics. Individual pauses can exceed it. A request can also experience multiple interruptions, CPU scheduling, queueing and remote calls. Measure end-to-end latency and correlate it with actual pause intervals.

### 6. When is Parallel GC preferable to a concurrent collector?

Consider it when total completion time dominates individual pause length and the job has adequate CPU. Compare the full job, including any timeouts or retries caused by the pauses. The answer depends on the workload and resource constraints.

### 7. How can ZGC experience memory pressure while pause charts look excellent?

Concurrent marking and relocation need time and available space. A burst can consume the remaining allocation runway before the collector returns enough capacity. Some allocating threads may stall while global pauses remain brief. Inspect stall duration, allocation rate, CPU throttling and available heap together.

### 8. What would convince you that a leak is present?

Look for sustained growth in comparable post-reclamation occupancy after warm-up, correlated with a repeatable operation. Then identify a growing retained population and a strong owner path inconsistent with the intended lifetime. A growing cache that reaches a documented bound may be normal. Verify the repair across repeated cycles.

### 9. Is a larger heap always better for latency?

A larger heap can absorb bursts and reduce collection frequency. It can also increase the amount of live data a collector must handle, delay detection of retention defects or reduce native headroom. Compare application latency, pause distribution, memory cost and recovery under representative load.

### 10. Why might GC time from a management dashboard disagree with pause logs?

The dashboard may combine several collector beans, include elapsed concurrent work, round small events to milliseconds or aggregate across replicas. Pause logs describe particular events for one process. Align the definitions and observation window before treating the difference as a defect.

## 9. Production scenarios

### 1. A payment service's p99 rises but individual pauses stay short

**Assumption.** CPU is capped and request volume increased. Correlate slow traces with pauses, allocation stalls, request queue depth and throttled time. If concurrent GC work consumes scarce CPU, compare a controlled increase in CPU with an allocation reduction. Keep offered load constant. Downgrade the GC hypothesis if the slow spans are concentrated in a remote dependency.

### 2. A file import starts producing humongous G1 allocations

**Assumption.** Code reads entire files into byte arrays and converts them to strings before parsing. Check actual region size and histogram of input sizes. Follow humongous region occupancy across cycles and identify allocation sites. Replace whole-file buffering with bounded streaming where possible. Test malformed rows, a slow sink and retry behavior before comparing GC metrics.

### 3. Parallel GC finishes the job faster but a remote lease expires

**Assumption.** A worker must renew a lease regularly while running a batch. Compare renewal timestamps with long pauses and scheduler delays. Evaluate a collector with shorter pauses or a safer lease design, including how stale workers are prevented from committing results. Reject a configuration that achieves higher throughput by risking duplicate work.

### 4. A memory limit is reached without a Java heap error

**Assumption.** The process dies abruptly and the orchestrator reports a memory-limit termination. Check the container's accounting, peak resident usage, heap commitment, direct buffers, platform threads, Metaspace and other processes. Revisit B01's native memory lab. Increasing Xmx can further reduce safety margin. Restore a configuration with adequate headroom while isolating the growth.

## 10. Solved problems

### Problem 1 — Count completed pauses without counting concurrent cycles

**Requirement.** Read a single Java 25 G1 or Parallel GC log produced by section 5. Report count, total, maximum and nearest-rank p95 for completed top-level pause summaries. Ignore start markers, detailed phases, concurrent cycles and safepoint records. Handle an empty log.

**Approach.** Match the exact top-level gc tag, require a GC event number, a label starting with Pause and a final duration in milliseconds. Collect timings and sort them. The log contract is intentionally narrow. Counting every line containing Pause would double-count the start and end of an event.

**Complete program — PauseSummary.java**

```java
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class PauseSummary {
    private static final Pattern PAUSE = Pattern.compile(
        "\\[gc\\s*\\]\\s+GC\\(\\d+\\)\\s+Pause\\s+.*?([0-9]+(?:\\.[0-9]+)?)ms\\s*$");

    static String summarize(Stream<String> lines) {
        var values = new ArrayList<Double>();
        var it = lines.iterator();
        while (it.hasNext()) {
            var match = PAUSE.matcher(it.next());
            if (match.find()) values.add(Double.parseDouble(match.group(1)));
        }
        if (values.isEmpty()) return "count=0 p95=n/a";
        values.sort(Double::compare);
        int n = values.size();
        int rank = (int) Math.ceil(0.95 * n);
        double sum = values.stream().mapToDouble(Double::doubleValue).sum();
        return String.format(Locale.ROOT,
            "count=%d total=%.3fms max=%.3fms p95=%.3fms",
            n, sum, values.getLast(), values.get(rank - 1));
    }

    public static void main(String[] args) throws IOException {
        var fixture = List.of(
            "[0.1s][info][gc,start] GC(1) Pause Young",
            "[0.2s][info][gc   ] GC(1) Pause Young 80M->30M(128M) 6.000ms",
            "[0.3s][info][gc,phases] GC(1) Pause Detail 4.000ms",
            "[0.4s][info][gc] GC(2) Concurrent Mark Cycle 380.000ms",
            "[0.5s][info][gc] GC(3) Pause Remark 2.000ms");
        String sample = summarize(fixture.stream());
        if (!sample.equals("count=2 total=8.000ms max=6.000ms p95=6.000ms"))
            throw new AssertionError(sample);
        if (!summarize(Stream.empty()).equals("count=0 p95=n/a"))
            throw new AssertionError();
        if (args.length == 0) {
            System.out.println(sample);
        } else {
            try (var lines = Files.lines(Path.of(args[0]))) {
                System.out.println(summarize(lines));
            }
        }
    }
}
```

**Walkthrough.** Only 6 ms and 2 ms pass the filter. The sorted list is [2, 6]. The nearest-rank p95 position is ceiling(0.95 × 2) = 2, giving 6 ms. A two-event p95 is useful for testing arithmetic and weak evidence for a production tail. With 8 ms of disjoint pauses in a 1,000 ms window the direct pause fraction is 0.8%.

**Limits and cost.** For bounded-length lines, L lines and p completed pauses, time is O(L + p log p) and timing storage O(p). For continuous ingestion use a bounded histogram. The program does not support every unified logging configuration, deduplicate overlapping rotated files or parse ZGC's detailed phase layout. A zero match count can mean the format is wrong. Inspect representative lines first.

### Problem 2 — Check whether a proposed heap fits

**Requirement.** Given a container limit, non-heap allowance, safety margin, live set, allocation rate, interval without useful reclamation and collector reserve, calculate the planning ceiling and minimum estimate from §7.1. Reject negative inputs and detect arithmetic overflow. Round fractional MiB of runway up.

**Approach.** Express memory in integer MiB, rate in MiB/s and elapsed time in milliseconds. Use checked integer arithmetic and ceiling division. Separate a physically impossible budget from a workload estimate that exceeds an otherwise valid budget.

**Complete program — HeapBudget.java**

```java
public class HeapBudget {
    record Plan(long ceiling, long need) {
        long margin() { return ceiling - need; }
    }

    static Plan estimate(long limit, long other, long safety, long live,
                         long rate, long millis, long reserve) {
        if (limit <= 0 || other < 0 || safety < 0 || live < 0 ||
                rate < 0 || millis < 0 || reserve < 0)
            throw new IllegalArgumentException("invalid input");
        long overhead = Math.addExact(other, safety);
        if (overhead >= limit) throw new IllegalArgumentException("no heap budget");
        long runway = Math.ceilDiv(Math.multiplyExact(rate, millis), 1000L);
        long need = Math.addExact(Math.addExact(live, runway), reserve);
        return new Plan(limit - overhead, need);
    }

    public static void main(String[] args) {
        Plan p = estimate(2048, 480, 256, 800, 300, 1200, 200);
        if (p.ceiling() != 1312 || p.need() != 1360 || p.margin() != -48)
            throw new AssertionError(p);
        if (estimate(100, 0, 0, 99, 1, 1, 0).margin() != 0)
            throw new AssertionError("rounding");
        try {
            estimate(100, 80, 20, 1, 1, 1, 1);
            throw new AssertionError("no heap space");
        } catch (IllegalArgumentException expected) {
            if (!"no heap budget".equals(expected.getMessage())) throw expected;
        }
        try {
            estimate(100, 0, 0, 1, Long.MAX_VALUE, 2, 0);
            throw new AssertionError("overflow");
        } catch (ArithmeticException expected) {
            System.out.println(p + " marginMiB=" + p.margin());
        }
    }
}
```

**Walkthrough.** The original estimate misses by 48 MiB. If measurement shows a change reduces peak allocation to 200 MiB/s, the new runway is 240 MiB and the estimated need drops to 1,240 MiB. The estimated margin becomes 72 MiB. Verify the reduction under peak traffic. A positive model margin alone does not prove that the collector can succeed.

**Limits and cost.** Constant time and space. The calculation fails closed if an intermediate product overflows. Real allocation rate and cycle duration vary together. Use observations from the same high-pressure period, with units converted consistently.

### Problem 3 — Reduce temporary allocation without losing data

**Requirement.** A batch importer computes a CRC32 for each incoming binary body. The old code reads the entire body into a new byte array. Compute the same checksum with one reusable 8 KiB buffer per sequential worker. Reject a body over its configured byte limit, including when reads return only a few bytes.

**Approach.** Take the stream and buffer from the caller. Update the checksum using only the bytes just read. Never expose the scratch array to asynchronous consumers. Probe at most one byte past the limit so a stream of exactly the maximum size can still succeed.

**Complete program — BoundedChecksum.java**

```java
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

public class BoundedChecksum {
    static long checksum(InputStream input, byte[] scratch, long limit)
            throws IOException {
        if (scratch.length == 0 || limit < 0)
            throw new IllegalArgumentException("invalid buffer or limit");
        CRC32 crc = new CRC32();
        long remaining = limit;
        while (true) {
            int requested = remaining >= scratch.length
                    ? scratch.length : (int) remaining + 1;
            int n = input.read(scratch, 0, requested);
            if (n == -1) return crc.getValue();
            if (n > remaining) throw new IOException("body too large");
            crc.update(scratch, 0, n);
            remaining -= n;
        }
    }

    public static void main(String[] args) throws IOException {
        byte[] scratch = new byte[8192];
        byte[] body = "123456789".getBytes(StandardCharsets.US_ASCII);
        try (var shortReads = new ByteArrayInputStream(body) {
            @Override public int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 2));
            }
        }) {
            long value = checksum(shortReads, scratch, body.length);
            if (value != 0xCBF43926L) throw new AssertionError(value);
            System.out.printf("crc=%08X%n", value);
        }
        try (var empty = InputStream.nullInputStream()) {
            if (checksum(empty, scratch, 0) != 0) throw new AssertionError();
        }
        try (var oversized = new ByteArrayInputStream(body)) {
            checksum(oversized, scratch, 8);
            throw new AssertionError("oversized input accepted");
        } catch (IOException expected) {
            if (!"body too large".equals(expected.getMessage())) throw expected;
        }
    }
}
```

**Walkthrough.** The fixture returns chunks of 2, 2, 2, 2 and 1 bytes. Updating all 8 KiB would include stale bytes. Updating just n produces the known CRC32 value CBF43926. The caller closes the stream. On a limit violation the extra byte has been consumed, so reject the framed body rather than attempting to continue at an assumed boundary.

**Limits and cost.** O(n) time for n accepted bytes and O(b) scratch space per active worker for a buffer of size b. The test fixture already owns an array. The saving applies when a real stream replaces a full-body allocation. At 100 concurrent workers an 8 KiB scratch buffer per worker accounts for 800 KiB of payload capacity. Do not give every unbounded task a permanently retained buffer. CRC32 detects accidental corruption and provides no authentication. Verify allocation savings with profiling and check throughput before adopting the change.

### Run the three solutions

```powershell
javac --release 25 -Xlint:all -Werror PauseSummary.java HeapBudget.java BoundedChecksum.java
java PauseSummary
java HeapBudget
java BoundedChecksum
java PauseSummary g1.log
java PauseSummary g1-long.log
java PauseSummary parallel.log
```

Expected output for the first three runs

```text
count=2 total=8.000ms max=6.000ms p95=6.000ms
Plan[ceiling=1312, need=1360] marginMiB=-48
crc=CBF43926
```

The final three commands read the lab files from §5. Compare event counts and distributions, then verify a sample of the parsed events in the raw logs. Do not interpret a single short run as a stability or capacity test.

**One observed Java 25 run.** These are sample measurements from the verification run, not expected timing assertions.

| Log | Completed pauses | Total pause time | First young pause, before → after |
|---|---:|---:|---|
| g1.log | 7 | 6.930 ms | 35M → 1M |
| g1-long.log | 27 | 72.357 ms | 35M → 17M |
| parallel.log | 8 | 9.181 ms | 17M → 1M |

The two G1 runs allocated the same payload volume. The larger retention window kept about 16 MiB more data alive at the first young pause. This gives a concrete reason to investigate survival before changing a pause target. The 27 completed pauses include more than just young collections. The young-generation management bean reported 19 collections in that run. Different event definitions explain why those counts need not match.

## 11. Quick revision

| Cue | First point to make |
|---|---|
| GC roots | A disconnected cycle can die. A live owner can retain an obsolete graph. |
| Young collection | Old-to-young edges must be discovered. Surviving data needs work. |
| G1 mixed pause | Young regions plus selected old regions, with a pause goal. |
| Parallel GC | Compare successful work per second and the cost of long pauses. |
| ZGC on Java 25 | Generational, concurrent, still needs CPU and allocation headroom. |
| High latency | Correlate actual pause intervals, stalls, queueing and dependency spans. |
| Stable occupancy | Allocation churn can be high despite little net growth. |
| Heap sizing | Budget both the process ceiling and the workload's working space. |
| Tuning | Change one variable, compare at equal offered load and verify rollback criteria. |

**Interview-ready answer to the opening incident**

“I would check whether the 380 ms event is a concurrent cycle or an actual pause. I would align request traces with individual pause and safepoint intervals, then check allocation stalls, CPU throttling and queue depth. If most time is in a downstream call, changing the collector is unlikely to fix the incident. If retention or allocation is driving pressure, I would test one change against the same arrival rate and compare p99, throughput, errors and memory headroom.”

## 12. References

- The Java 25 HotSpot guide explains [generational collection](https://docs.oracle.com/en/java/javase/25/gctuning/garbage-collector-implementation.html), [available collectors](https://docs.oracle.com/en/java/javase/25/gctuning/available-collectors.html) and [ergonomic sizing decisions](https://docs.oracle.com/en/java/javase/25/gctuning/ergonomics.html). The [reference package](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ref/package-summary.html) defines reachability levels and queue notifications.
- [G1 internals](https://docs.oracle.com/en/java/javase/25/gctuning/garbage-first-g1-garbage-collector1.html) and [G1 tuning](https://docs.oracle.com/en/java/javase/25/gctuning/garbage-first-garbage-collector-tuning.html) cover region roles, marking, humongous objects, evacuation failures and adaptive sizing.
- [Parallel GC](https://docs.oracle.com/en/java/javase/25/gctuning/parallel-collector1.html) describes throughput and pause goals. [ZGC](https://docs.oracle.com/en/java/javase/25/gctuning/z-garbage-collector1.html) explains allocation headroom and soft heap limits. The [JDK 24 migration notes](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html) document removal of non-generational ZGC.
- The [java launcher manual](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html) documents unified logging and VM options. [GarbageCollectorMXBean](https://docs.oracle.com/en/java/javase/25/docs/api/java.management/java/lang/management/GarbageCollectorMXBean.html) describes the limits of collection counts and elapsed times.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B01 — JVM architecture and memory](B01-jvm-architecture-and-memory.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B02 generated.** Continue to [B03 — Java Memory Model and thread safety](B03-java-memory-model-and-thread-safety.md) (P0). Reading progress is tracked independently.

**Verification.** All five programs extracted from the chapter compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror` and passed their checks. The allocation replay ran under G1 with both retention windows, Parallel GC and ZGC. PauseSummary counts matched a separate count of completed top-level pause lines in all three supported logs. No production benchmark or forced out-of-memory test was performed.
