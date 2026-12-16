# B01 — JVM architecture and memory

## 1. Metadata and learning objectives

**Volume B · JVM, concurrency and performance · P0 · Java 25 LTS**

- **Background** · A01 covers execution and initialization, A05 covers collections, and A08 introduces reflective access. This chapter restates the rules needed for the examples.
- **Environment** · JDK 25, standard library only. HotSpot-specific observations and commands are labeled. The five standalone programs require no preview flags.
- **Audience** · Senior backend developers, technical leads and architects responsible for Java services.

By the end, you should be able to trace a class from bytes to its first active use, explain where a service spends memory, evaluate a claim about JIT allocation removal, and identify the reference that keeps obsolete data alive.

[Runtime areas](#3-fundamentals) · [Loading and JIT](#4-internal-mechanics) · [Programs](#5-implementation) · [Diagnostics](#7-production-investigation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A checkout service runs with a 1 GiB heap limit in a 2 GiB container. After several deployments its process resident memory rises from 1.1 to 1.8 GiB. Heap usage after comparable collection cycles stays around 550 MiB. An engineer proposes increasing the heap limit.

**What would you measure first?** Establish what the process and container measurements include. Then compare live heap, committed heap, loaded classes, thread counts, direct buffers and native allocations over the same interval. A stable live set can coexist with more committed heap pages, additional class metadata or a growing pool of native buffers. Raising the heap limit could leave less room for the actual growth.

The figures are illustrative. The important distinction is between three different questions.

1. **Allocation** — How quickly does the application create data?
2. **Retention** — What still has a path to that data after its useful life?
3. **Residency** — Which memory pages currently occupy physical memory?

A high allocation rate can coexist with a stable live set. A small forgotten reference can retain a large graph. A process can hit its memory limit without the JVM ever reporting a full Java heap.

## 3. Fundamentals

### 3.1 What the JVM specifies and what HotSpot chooses

The JVM specification describes an abstract machine. It defines runtime data areas, bytecode behavior, loading and linking rules. Implementations choose layouts, collectors and compilation strategies. HotSpot is the implementation assumed by the diagnostic examples.

```text
Conceptual execution model

class files → defining loader → verify and prepare → resolve references as needed
                                      │
                                initialize on active use
                                      │
                           interpreter / compiled methods
                                      │
               ┌──────────────────────┴────────────────────────┐
               │                                               │
       Per executing thread                         Shared across threads
       program counter                              heap objects and arrays
       frames, locals, operand stacks                method area, runtime constants
       native call support                          HotSpot metadata and code cache
```

The diagram groups responsibilities. It is not an address map. A JIT compiler may inline several Java calls into one compiled method. The observable behavior still has to respect Java semantics.

| Area | Scope and job | Common interview mistake |
|---|---|---|
| Program counter | Each JVM thread tracks execution of its current non-native instruction. Its value is undefined during a native method. | Treating it as a global counter for the process |
| JVM stack | Each thread has frames for active method invocations | Assuming every local has a permanent physical stack slot |
| Frame | Local variables, operand stack and a reference to the current class's runtime constant pool | Confusing the operand stack with the entire call stack |
| Heap | Shared logical allocation area for instances and arrays | Equating heap size with process memory |
| Method area | Shared logical area for per-class structures, method information and code | Treating one HotSpot counter as the entire specification concept |
| Runtime constant pool | Per-class or per-interface representation of constants and symbolic references | Equating it with the pool of interned strings |
| Native method stacks | Implementation support for non-Java execution where needed | Assuming a separate fixed physical stack for every abstract area |

Consider `long fee(Order order) { return order.cents() / 100L; }`. Conceptually, a frame holds the reference parameter. The referenced Order may also be reachable from a queue or cache. A call to cents obtains a long, which is divided and returned. When the frame exits, the queue can still keep the order alive. Inlining can change the machine instructions without changing the arithmetic or observable exception behavior.

### 3.2 HotSpot memory outside the live Java heap

| Component | What it contains | Useful evidence |
|---|---|---|
| Metaspace | Native storage for class metadata, including a separate compressed class space when enabled | Class-loader counts, loaded and unloaded classes, metadata usage |
| Code cache | Compiled machine code and other generated code | Compiler.codecache and compilation activity |
| Platform thread stacks | Native stack space associated with platform threads | Thread count, configured stack size, native tracking |
| Direct buffers | Buffer objects on the heap can refer to storage outside it | BufferPoolMXBean counts, capacities and estimated usage |
| VM and external native allocations | GC structures, JIT work areas, runtime bookkeeping, native libraries | Native Memory Tracking where covered, plus OS-level evidence |

HotSpot moved class metadata out of permanent generation in **Java 8**. A Java 25 service still has class metadata costs. The Class object visible to Java is a heap object. A static field can hold a reference to an ordinary heap graph. For example, a static map containing customer profiles does not place those profiles inside Metaspace.

In HotSpot, `-Xmx` controls the maximum Java heap. `-Xss` is a thread stack sizing option for platform threads. Multiplying the number of platform threads by a nominal stack size is at best a rough reservation estimate. Pages can be committed and made resident on demand. Java 21 and 25 virtual threads can store suspended stack chunks on the heap. A million virtual threads do not imply a million dedicated native stacks. They can still retain a million request contexts.

### 3.3 Used, committed, reserved and resident

- **Used** is the amount currently reported in use by a particular memory pool. Heap used can include unreachable objects awaiting collection.
- **Committed** is capacity made available for use by the JVM. A pool can commit more than it currently uses.
- **Maximum** is an upper bound when defined. The management API can report −1 when a maximum is undefined.
- **Reserved** describes virtual address space set aside for possible use. A large reservation alone does not demonstrate a leak.
- **Resident** describes pages currently in physical memory under the operating system's accounting rules. Shared mappings complicate attribution.

Never add heap used to heap committed. Used is already included. Do not add process RSS to Native Memory Tracking totals either. Those are different views of overlapping resources. A container can also account for file cache and other processes. Match units, scope and timestamps before comparing graphs.

### 3.4 Reachability and reference strength

A reachability analysis starts from roots such as live thread references, reachable classes' static state and JNI handles. Following ordinary strong references discovers the objects that must remain available. An isolated cycle can be collected. A single live path into that cycle can keep the whole graph alive.

```text
Live worker → ThreadLocal map → context → decoded request → large byte array
                                      └→ tenant metadata

Removing the worker's binding cuts this path.
Another path through a cache or queue could still retain the same request.
```

| Reference | Semantics | Appropriate use and limitation |
|---|---|---|
| Strong | An ordinary reachable reference keeps its referent available | Explicit ownership. Long-lived owners need a release policy. |
| SoftReference | The collector can clear softly reachable objects in response to memory demand | Recomputable values where unpredictable retention is acceptable. Poor basis for a predictable cache budget. |
| WeakReference | Once only weak reachability remains, the collector can clear the reference during reachability processing | Associations that should not keep a key alive. Timing is not deterministic. |
| PhantomReference | get always returns null. A registered queue can signal phantom reachability. | Specialized cleanup bookkeeping. The cleanup state must avoid retaining the referent. |

A ReferenceQueue receives **reference objects**. Keep those reference objects reachable while awaiting notifications. Calling get twice on a weak reference can produce different results. Read once into a strong local and check it for null. A queue notification does not specify when native resources become available to another client.

A WeakHashMap holds keys weakly and values strongly. If a value points back to its key, the map can retain the key through that value. In particular, a cache from Class to a reflective Method can form this cycle because a Method knows its declaring class. Prefer a lifecycle-owned cache or ClassValue for suitable per-class associations.

Use try-with-resources for files, sockets and other closeable resources. For specialized native wrappers, Reference.reachabilityFence can keep a Java owner strongly reachable through a final operation when early cleanup would be unsafe. It cannot order arbitrary threads or replace close.

## 4. Internal mechanics

### 4.1 Loading and class identity

A class loader obtains a binary representation and defines a runtime type. For ordinary named classes, identity depends on the **binary name and defining loader**. The loader that requested a class may delegate and receive one defined by a different loader.

In a typical Java 25 application, the application loader delegates through the platform loader toward bootstrap facilities. The usual ClassLoader.loadClass path checks previously loaded classes, asks its parent or bootstrap facilities, then calls findClass if needed. Custom loaders can implement different policies. Java 8 terminology often mentions the extension loader. Since the module-system transition the built-in arrangement uses the platform loader.

A plugin architecture should usually share its API through a common parent and isolate implementation dependencies below it. If two plugins each define their own copy of the API, identical source code and matching names still do not establish assignment compatibility. Problem 1 proves it using the same class bytes twice.

### 4.2 Linking and initialization

| Stage | What happens | Failure example |
|---|---|---|
| Loading | Obtain bytes and create the runtime type | Missing class on an explicit lookup |
| Verification | Check class-file and bytecode constraints, including operand type consistency | VerifyError for invalid bytecode |
| Preparation | Allocate static storage and establish default values | Insufficient memory while preparing runtime structures |
| Resolution | Turn symbolic references into concrete runtime targets and check access | NoSuchMethodError when a dependency changed |
| Initialization | Apply constant-variable initialization and execute class initialization logic in the required order | A failing static initializer leaves the class erroneous |

Resolution can be lazy. The first call to an infrequently used method may expose an incompatible dependency long after the service started. Linking does not run arbitrary application field initializers during preparation.

**Active use** includes creating an instance, invoking a declared static method or accessing a nonconstant static field declared by the type. A class literal alone does not initialize the represented class. Reading a compile-time constant can use an inlined value without initializing the declaring class. A public constant changed in a library can therefore leave older compiled clients observing its previous value.

Initialization of a class first ensures the relevant superclass and qualifying superinterfaces declaring default methods are initialized. Ordinary static field initializers and static blocks then execute in textual order within the class. Initializing an interface does not generally initialize all its parents. Instance constructors run separately for each new instance.

**Concurrency.** Initialization uses a per-class initialization protocol. Competing threads wait while one thread initializes the class. Recursive use by the initializing thread can observe incompletely initialized state. Two classes with circular initialization dependencies across threads can deadlock. Avoid network calls, locks spanning unrelated services and application startup orchestration inside static initializers.

If an initializer throws a non-Error exception, the first active use typically sees ExceptionInInitializerError. An Error can propagate directly. Subsequent active uses of that erroneous class under the same defining loader can fail with NoClassDefFoundError. Look for the earliest cause before diagnosing a missing JAR.

### 4.3 Interpretation, profiling and JIT compilation

HotSpot can interpret bytecode, collect profiles and compile hot methods or loops. With tiered compilation, lower-cost compilation can produce code quickly and collect more profiles. Higher optimization tiers can spend additional time on frequently executed paths. C1 and C2 are common HotSpot compiler names. Exact transitions depend on runtime policy.

```text
bytecode → interpretation and profiling → compiled code
                         ↑                     │
                         └─ deoptimization if an assumption fails
```

Suppose virtually every call to a pricing interface reaches one implementation. The optimizer may inline the common target with a guard or a dependency on class hierarchy assumptions. Loading another implementation or encountering an unexpected receiver can lead to a fallback or deoptimization. HotSpot reconstructs an execution state consistent with the original Java behavior. This is normal adaptive execution.

**On-stack replacement** lets a long-running loop transition into compiled code while an invocation is already active. A method can therefore become worth compiling even when called only a few times.

**Java 25 update.** JDK 24 introduced ahead-of-time class loading and linking caches. JDK 25 adds simpler cache creation and ahead-of-time method profiling. A representative training run can help startup, but an unrepresentative profile can be less useful. Measure readiness time, first-request latency and steady-state throughput separately. These caches do not turn a normal Java service into a standalone native executable.

### 4.4 Escape analysis and scalar replacement

```java
// Illustrative. The result is observable but the Pair identity is unused.
record Pair(int x, int y) {}
static int score(int a, int b) {
    Pair p = new Pair(a, b);
    return p.x() + p.y();
}
```

The source creates a Pair. After inlining, the compiler may prove that its identity never becomes observable outside the optimized region. Scalar replacement can express the result directly using a and b, eliminating the allocation altogether. Some locks on proven thread-local objects can also be removed.

Contrast that with storing p in a shared history list. Other code can later retrieve it, inspect it and compare its identity. Materialization may now be necessary. Returning an object from a method alone is inconclusive because the caller can be inlined into the same optimization scope.

**Interview trap.** Escape analysis does not guarantee that every non-escaping object moves to the native stack. HotSpot can eliminate an allocation, leave it in place or make a different decision after recompilation. Bytecode containing new proves a source-level allocation operation. It does not prove a heap allocation on every optimized execution. Use allocation profiling and a well-designed benchmark with observable results.

### 4.5 Class unloading and leaks

For ordinary named classes, unloading requires the defining loader to be eligible for reclamation. A live instance, a cached Class object, a registered callback or a worker's context class loader can keep an old plugin loader reachable. Closing a URLClassLoader releases associated resources but cannot break every external reference.

A cycle confined entirely to the obsolete loader and its classes can become unreachable together. The critical question is which longer-lived owner still points into it. When unloading becomes possible, collection and release of committed memory still follow VM policy. A falling live class count need not produce an immediate equal drop in RSS.

## 5. Implementation

Save each named program in a separate file in the same directory. Section 10 includes the compile and run commands. All domains and incident figures are illustrative. The checks deliberately avoid assumptions about GC timing, thread scheduling and machine-specific memory totals.

### 5.1 Minimal program — InitTrace.java

Which operation initializes the class? What happens if the first attempt fails?

```java
public class InitTrace {
    static int starts;
    static int failures;

    static final class Rates {
        static final int SCALE = 100;
        static final int LIVE = load();
        static int load() { starts++; return 7; }
    }

    static final class Broken {
        static final int VALUE = load();
        static int load() {
            failures++;
            throw new IllegalStateException("missing rates");
        }
    }

    public static void main(String[] args) throws ClassNotFoundException {
        Class<?> type = Rates.class;
        Class.forName(type.getName(), false, type.getClassLoader());
        if (Rates.SCALE != 100 || starts != 0) throw new AssertionError();
        System.out.println("before=" + starts);
        int first = Rates.LIVE;
        int second = Rates.LIVE;
        if (first != 7 || second != 7 || starts != 1) throw new AssertionError();
        System.out.println("after=" + starts);

        try {
            System.out.println(Broken.VALUE);
            throw new AssertionError("expected initialization failure");
        } catch (ExceptionInInitializerError ex) {
            if (!(ex.getCause() instanceof IllegalStateException)) throw ex;
            System.out.println(ex.getCause().getMessage());
        }
        try {
            System.out.println(Broken.VALUE);
            throw new AssertionError("expected erroneous class");
        } catch (NoClassDefFoundError ex) {
            if (failures != 1) throw new AssertionError();
            System.out.println("attempts=" + failures);
        }
    }
}
```

The class literal, lookup with initialize set to false and constant read leave starts at zero. Reading LIVE invokes load once because a method call is not a constant expression. Broken fails once and stays erroneous. The program catches specific linkage errors solely to demonstrate this behavior. A production service should surface the underlying startup failure.

After compiling, run `javap -c -p InitTrace` and inspect the two getstatic instructions for LIVE. The literal comparison involving SCALE may disappear entirely. In PowerShell, `javap -c -p 'InitTrace$Rates'` exposes the generated class initialization method as `static {}`.

### 5.2 Enterprise diagnostic example — MemorySnapshot.java

An operator wants comparable observations from a checkout service. Read the VM's existing counters. Do not trigger a collection to produce a tidier dashboard. The example holds one direct buffer across a sample to illustrate the difference between its Java wrapper and its backing storage.

```java
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;

public class MemorySnapshot {
    static void sample(String phase) {
        var memory = ManagementFactory.getMemoryMXBean();
        var heap = memory.getHeapMemoryUsage();
        var classes = ManagementFactory.getClassLoadingMXBean();
        var threads = ManagementFactory.getThreadMXBean();
        if (heap.getUsed() > heap.getCommitted()) throw new AssertionError();
        System.out.printf("%s heapUsed=%d heapCommitted=%d heapMax=%d%n",
                phase, heap.getUsed(), heap.getCommitted(), heap.getMax());
        System.out.printf("loaded=%d unloadedTotal=%d platformThreads=%d%n",
                classes.getLoadedClassCount(), classes.getUnloadedClassCount(),
                threads.getThreadCount());
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            var usage = pool.getUsage();
            if (usage != null)
                System.out.printf("pool=%s used=%d%n", pool.getName(), usage.getUsed());
        }
        for (var pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class))
            System.out.printf("buffer=%s count=%d capacity=%d used=%d%n",
                    pool.getName(), pool.getCount(), pool.getTotalCapacity(),
                    pool.getMemoryUsed());
    }

    public static void main(String[] args) throws InterruptedException {
        sample("before");
        var buffer = ByteBuffer.allocateDirect(1024 * 1024);
        buffer.putInt(0, 42);
        sample("during");
        if (buffer.getInt(0) != 42) throw new AssertionError();
        if (args.length == 1 && args[0].equals("hold")) {
            System.out.println("pid=" + ProcessHandle.current().pid());
            Thread.sleep(60_000);
        }
        Reference.reachabilityFence(buffer);
    }
}
```

**Expected shape.** Two snapshots labeled before and during print byte counts, class counts, platform thread counts and available pools. On the tested HotSpot build the direct pool's total capacity rose by 1,048,576 bytes. Avoid asserting an exact process RSS change. Pool names vary, instrumentation can itself load classes, and the counters are sampled at different moments. ThreadMXBean counts platform threads, so it cannot reveal a virtual-thread backlog by itself.

**Production adaptation.** Export aggregate low-cardinality measurements at a sensible interval. Compare changes against workload and deployment markers. A cumulative unloaded-class counter increasing does not show how many classes remain loaded. Pair it with the current loaded count. Do not sum all memory pools and add them again to the heap total.

## 6. Alternatives and trade-offs

| Question | Start with | What it cannot establish alone |
|---|---|---|
| Which code allocates rapidly? | Allocation profiling with JFR and representative traffic | Whether objects survive |
| Which objects dominate retained heap? | Heap dump and dominator analysis | Which call originally allocated every object |
| Is class metadata accumulating? | Loaded classes, loader statistics, Metaspace usage and unload events | Which external object keeps a loader alive |
| Is native memory growing? | OS metrics, direct buffer pools and HotSpot NMT deltas | All allocations made by third-party native code |
| Is startup slow? | Class initialization logs and startup recording | Long-run latency under load |
| Must a cache stay within a budget? | Explicit count or weight limits with eviction metrics | An exact heap cap when weights are estimates |

A class histogram groups objects by type and reports shallow size totals. A heap graph adds ownership paths. A dominator is an object through which every root path to another object passes. Retained size estimates the memory that would become unreachable if that dominator disappeared. A small map node can dominate a very large payload. Several independent references can prevent any one owner from dominating it.

## 7. Production investigation

### 7.1 Revisit the opening incident

1. **Classify the failure.** Check service logs, container termination reason and operating-system events. A process killed by a memory limit may have no Java exception or heap dump.
2. **Align the evidence.** Compare replicas with the same JDK, flags, deployment age and request mix. Separate post-collection occupancy from peak heap use and committed capacity.
3. **Choose a branch.** If the comparable live set grows, inspect retained types and owner paths. If it stays stable, compare class loaders, platform thread counts, buffer pools and native categories. A flat heap can still contain one growing component offset by another shrinking component.
4. **Test a specific hypothesis.** If every plugin refresh adds approximately one loader and a reproducible number of classes, inspect callbacks and registries held by the parent application. If direct capacity tracks queue depth, inspect buffer ownership and backpressure.
5. **Verify recovery.** Repeat the same workload and refresh cycles. Check that counts stabilize after warm-up, performance remains acceptable and memory headroom is sufficient. A restart alone only resets the observation window.

### 7.2 HotSpot diagnostic lab

Use a disposable local process. Compile the programs first. In one PowerShell window run the following command.

```powershell
java -XX:NativeMemoryTracking=summary MemorySnapshot hold
```

In another window substitute the printed process ID for 12345. Use a separate variable because PowerShell reserves `$PID` for its own process.

```powershell
$javaProcessId = 12345
jcmd $javaProcessId VM.flags
jcmd $javaProcessId GC.heap_info
jcmd $javaProcessId VM.classloader_stats
jcmd $javaProcessId Compiler.codecache
jcmd $javaProcessId VM.native_memory baseline
jcmd $javaProcessId VM.native_memory summary.diff scale=KB
```

The example holds the buffer for 60 seconds. The baseline here is taken **after** allocation. The diff shows subsequent changes, so do not expect a 1 MiB rise in that diff. The before/during pool readings are the evidence for the allocation. For an incident, establish the baseline before the suspected operation, repeat the operation, then compare.

Native Memory Tracking must be enabled at startup for this workflow and adds overhead. It primarily covers HotSpot allocations. A flat NMT report cannot exclude growth in external native libraries. Attach commands require suitable permissions and access to the correct process namespace. Review the command's impact using `jcmd $javaProcessId help` before applying it to a busy service.

### 7.3 Diagnose by symptom

| Signal | Plausible cause | First check |
|---|---|---|
| OutOfMemoryError with Java heap space | Excess retention, temporary burst or a single oversized request | Live-set trend, payload sizes and allocation site |
| OutOfMemoryError with Metaspace | Many generated classes, retained loaders or a restrictive metadata cap | Loader counts, unload trend and VM flags |
| Direct buffer allocation failure | Outstanding buffers, slow consumers or a direct memory limit | Buffer capacity, queue age and release policy |
| Unable to create native thread | Platform thread growth, native memory or OS task limits | Thread count, process limits and native capacity |
| StackOverflowError | Deep recursion or an unexpectedly deep call chain | Repeating stack frames and input depth |
| Process terminated without Java error | External termination, container limit or native crash | Termination evidence, OS events and crash logs |

A heap dump can pause a service, consume substantial disk and contain secrets or customer data. Capture it only with an appropriate operational plan, restricted storage and a retention policy. A heap dump is rarely the first choice when investigating a native-only trend.

## 8. Interview questions and answers

### 1. Does loading a class run its static block?

Loading creates the runtime type. Initialization executes the static initialization logic. A class literal or Class.forName with initialization disabled can obtain a Class object without running the block. A later active use can trigger initialization, unless another path already did so.

### 2. How can NoClassDefFoundError occur when the class is in the JAR?

An earlier initialization attempt may have failed. A later caller then observes the erroneous class state. Find the earliest failure and inspect its cause. Other possibilities include a missing transitive dependency or the wrong loader, so do not infer the reason from the error name alone.

### 3. Can two classes with identical bytecode fail a cast?

Yes. Different defining loaders can give the same binary name different identities. Log each Class object's loader and compare the shared API types. In plugin systems, load common interfaces once through a shared parent.

### 4. Where do local variables and objects live?

The specification models locals in stack frames and instances on the heap. A local reference can point to a shared object. Optimized machine code may keep values in registers or eliminate the allocation. The logical model explains behavior without predicting a fixed physical location.

### 5. Is Metaspace the same as the method area?

The method area is a JVM specification concept. Metaspace is HotSpot native storage for class metadata. Compiled code has a code cache, Java Class objects live on the heap, and static references can retain heap data. Investigate the relevant component separately.

### 6. Why might a method get slower after looking fast during warm-up?

A profile-dependent optimization might cease to apply when new receiver types appear. Other possibilities include different traffic, GC activity, contention or CPU throttling. Compare compilation and deoptimization evidence against the workload before blaming the JIT.

### 7. Does escape analysis let me avoid every allocation in a hot loop?

No. Escape analysis informs optimizations such as scalar replacement. Inlining, observable identity, control flow and compiler limits affect the decision. Measure allocation in the representative compiled workload and keep the result observable so dead-code elimination cannot invalidate the experiment.

### 8. Can Java leak memory even with garbage collection?

Yes. The collector can preserve a graph exactly as required by reachability even when the business no longer needs it. A forgotten listener, unbounded index or request context on a long-lived worker can keep it reachable. Locate the owner and correct its release policy.

### 9. Would you replace an unbounded cache with soft references?

For a predictable service budget I would prefer an explicit bound, a defensible weight function and eviction metrics. Soft references can disappear in groups under memory pressure and trigger a burst of recomputation. They also do not automatically remove the cache's keys and reference wrappers.

### 10. What does a successful garbage collection prove about process memory?

It establishes that a collection occurred. Compare the before and after occupancy, collection scope and concurrent allocation to understand reclamation. The JVM can retain committed pages for reuse. A drop in heap use need not cause a corresponding drop in operating-system RSS.

## 9. Production scenarios

### 1. Redeployments gradually exhaust Metaspace

**Assumption.** A long-lived host loads a fresh plugin class loader per deployment. Compare loader statistics across refreshes. Inspect a retained old loader for paths through parent-owned callback lists, executor context loaders or thread-local values. Stop work, unregister callbacks and close owned resources. Repeat the refresh test and allow for asynchronous unloading. A higher metadata cap can buy time but leaves the faulty ownership path intact.

### 2. Heap stays low but native thread creation fails

**Assumption.** Each client creates an unbounded platform thread pool. Correlate worker counts with client creation and inspect native stack reservations and OS task limits. Share appropriately bounded executors, define shutdown ownership and reject or defer work at capacity. Virtual threads may fit blocking workloads, but remote concurrency and retained request state still need limits.

### 3. A cold deployment misses its readiness deadline

**Assumption.** The first request initializes a static registry and loads provider metadata. Capture startup class initialization events and time the provider call independently. Move fallible I/O to an explicit startup phase with deadlines and a readiness decision. Consider an AOT cache only after identifying class loading or compilation as a meaningful cost.

### 4. A nightly export spikes heap while steady traffic looks healthy

**Assumption.** The export reads every row, builds a second formatted copy and queues all results before writing. Compare heap during the export with the baseline after completion. A transient peak can still exhaust the heap. Page input, stream output and bound the queue. Test a slow consumer and verify that the producer stops accumulating work.

## 10. Solved problems

### Problem 1 — Prove why a plugin cast fails

**Requirement.** Load the same compiled message class with two different defining loaders. Show that the names match, the runtime types differ and a cast fails. Demonstrate how the host could still communicate through a shared interface.

**Approach.** Compile one package-private message class beside the test. Read its class file from the application class path. Call defineClass in two separate loaders for this one trusted class. The public nested interface is delegated to the common application loader.

**Complete program — LoaderIdentity.java**

```java
import java.io.IOException;
import java.io.InputStream;

public class LoaderIdentity {
    public interface Message { String text(); }

    static final class PluginLoader extends ClassLoader {
        PluginLoader() { super(LoaderIdentity.class.getClassLoader()); }
        Class<?> defineMessage(byte[] data) {
            return defineClass("PluginMessage", data, 0, data.length);
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException, IOException {
        byte[] bytes;
        try (InputStream in = LoaderIdentity.class.getResourceAsStream("/PluginMessage.class")) {
            if (in == null) throw new IOException("compile LoaderIdentity.java first");
            bytes = in.readAllBytes();
        }
        Class<?> left = new PluginLoader().defineMessage(bytes);
        Class<?> right = new PluginLoader().defineMessage(bytes);
        if (left == right || !left.getName().equals(right.getName()))
            throw new AssertionError("unexpected identity");
        var constructor = left.getDeclaredConstructor();
        if (!constructor.trySetAccessible()) throw new IllegalAccessException();
        Object value = constructor.newInstance();
        if (!(value instanceof Message message) || !message.text().equals("ok"))
            throw new AssertionError("shared API unavailable");
        try {
            right.cast(value);
            throw new AssertionError("cross-loader cast succeeded");
        } catch (ClassCastException expected) {
            System.out.println("same name, different types, shared API=" + message.text());
        }
    }
}

final class PluginMessage implements LoaderIdentity.Message {
    public String text() { return "ok"; }
}
```

**Walkthrough.** Both classes have the binary name PluginMessage. Each loader defines its own class, but both resolve LoaderIdentity.Message through the parent. The shared interface call works. The specific cast fails. The constructor needs reflective access because a package-private class in a different defining loader is in a different runtime package. This example uses the ordinary class path and unnamed modules.

**Limits and cost.** Compile before launching so the class file exists as a resource. This controlled demonstration intentionally bypasses normal parent delegation for the implementation only. Never feed arbitrary uploaded bytecode into it. Reading a class file of b bytes takes O(b) input and buffer space. VM verification, linking and metadata costs are additional. Reusing a single loader to define the same name twice would instead cause a linkage failure.

### Problem 2 — Prevent a worker from retaining the previous request

**Requirement.** A single-worker executor handles tenant A and then tenant B. A fails midway. Prove that the next task sees no previous context. Also restore the outer context after a nested operation.

**Approach.** Install the value for the dynamic extent of the call. In finally, restore a previous non-null binding or remove the entry. This particular contract forbids a null context, so a null result from get means no prior application value.

**Complete program — WorkerContext.java**

```java
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

public class WorkerContext {
    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();

    static <T> T within(String tenant, Supplier<T> work) {
        Objects.requireNonNull(tenant);
        String previous = TENANT.get();
        TENANT.set(tenant);
        try {
            return work.get();
        } finally {
            if (previous == null) TENANT.remove();
            else TENANT.set(previous);
        }
    }

    public static void main(String[] args) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var failed = executor.submit(() -> within("A", () -> {
                if (!"A".equals(TENANT.get())) throw new AssertionError();
                throw new IllegalStateException("provider failed");
            }));
            try {
                failed.get();
                throw new AssertionError("expected provider failure");
            } catch (ExecutionException ex) {
                if (!(ex.getCause() instanceof IllegalStateException)) throw ex;
            }
            var result = executor.submit(() -> {
                if (TENANT.get() != null) throw new AssertionError("A leaked");
                String value = within("B", () -> {
                    String nested = within("C", TENANT::get);
                    return nested + " then " + TENANT.get();
                });
                if (TENANT.get() != null) throw new AssertionError("B leaked");
                TENANT.remove();
                return value;
            }).get();
            if (!"C then B".equals(result)) throw new AssertionError(result);
            System.out.println(result);
        }
    }
}
```

**Walkthrough.** A is removed during exception unwinding. Future.get reports the error without requiring the worker to die. B sees a clean worker. C temporarily replaces B. The inner finally restores B and the outer finally removes it. The resulting text is `C then B`.

**Why the leak matters.** In HotSpot's usual ThreadLocal map implementation, the key is weak and the value is held strongly. A static key can remain live indefinitely. Even if an abandoned key is cleared, stale values can remain until cleanup. Missing cleanup on one fixed key can retain the last large request per worker and expose cross-tenant state, even if memory eventually plateaus.

**Alternatives and cost.** Prefer an explicit parameter or Java 25 ScopedValue for read-only context where appropriate. Neither this helper nor ordinary ThreadLocal automatically transfers a binding to unrelated submitted work. Per call the helper stores one prior reference with expected constant-time map operations. Nesting depth d retains O(d) previous references. The try-with-resources executor lifecycle here uses a modern JDK. On Java 8 arrange explicit shutdown.

### Problem 3 — Bound a cache by retained payload bytes

**Requirement.** Cache immutable report payloads by ID. Keep at most five payload bytes in the example. A and B initially hold two bytes each. Reading A makes B the least recently used. Adding C with three bytes should evict B and retain A. Reject an oversized replacement without losing the old entry.

**Approach.** Use an access-ordered LinkedHashMap. Remove a replaced value from the accounting, evict eldest entries until the new value fits, then store a defensive copy. Require nonempty payloads so a zero-byte entry cannot evade this particular budget.

**Complete program — PayloadCache.java**

```java
import java.util.LinkedHashMap;
import java.util.Objects;

public class PayloadCache {
    private final long budget;
    private long used;
    private final LinkedHashMap<String, byte[]> entries =
            new LinkedHashMap<>(16, 0.75f, true);

    PayloadCache(long budget) {
        if (budget < 0) throw new IllegalArgumentException("negative budget");
        this.budget = budget;
    }

    synchronized boolean put(String key, byte[] bytes) {
        Objects.requireNonNull(key);
        if (bytes.length == 0 || bytes.length > budget) return false;
        byte[] copy = bytes.clone();
        byte[] old = entries.remove(key);
        if (old != null) used -= old.length;
        while (used > budget - copy.length) {
            used -= entries.pollFirstEntry().getValue().length;
        }
        entries.put(key, copy);
        used += copy.length;
        return true;
    }

    synchronized byte[] get(String key) {
        byte[] value = entries.get(key);
        return value == null ? null : value.clone();
    }

    public static void main(String[] args) {
        var cache = new PayloadCache(5);
        byte[] original = {1, 2};
        cache.put("A", original);
        original[0] = 9;
        cache.put("B", new byte[2]);
        byte[] read = cache.get("A");
        if (read[0] != 1) throw new AssertionError("input alias");
        read[0] = 8;
        cache.put("C", new byte[3]);
        if (cache.get("B") != null || cache.used != 5)
            throw new AssertionError("wrong eviction");
        if (cache.put("A", new byte[6]) || cache.get("A")[0] != 1)
            throw new AssertionError("replacement or output alias");
        cache.put("A", new byte[1]);
        if (cache.used != 4 || new PayloadCache(0).put("X", new byte[1]))
            throw new AssertionError("budget");
        System.out.println("retained payload=" + cache.used);
    }
}
```

**Walkthrough.** Reading A changes the order from A,B to B,A. C needs three bytes and only one is free. Evicting B frees two more. The oversized replacement is rejected before changing the map. Shrinking A to one byte leaves four bytes across A and C. The subtraction in the loop avoids overflowing a sum when checking the bound.

**Cost and limits.** Copying a payload of length m costs O(m). With bounded keys and good hashes, a put evicting e entries takes expected O(m + e) time apart from resizing. The stored payload budget excludes keys, object headers, map nodes, backing arrays, transient copies and client-owned results. In production, bound key sizes and entry count as well. Both get and put synchronize because a successful access changes order. Copying large values under one lock may hurt concurrency. A dedicated weighted cache can be appropriate after measuring contention.

### Compile and run on Java 25

```powershell
javac --release 25 -Xlint:all -Werror InitTrace.java MemorySnapshot.java LoaderIdentity.java WorkerContext.java PayloadCache.java
java InitTrace
java MemorySnapshot
java LoaderIdentity
java WorkerContext
java PayloadCache
```

Expected fixed output, omitting MemorySnapshot's machine-dependent counters

```text
before=0
after=1
missing rates
attempts=1
same name, different types, shared API=ok
C then B
retained payload=4
```

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| Class identity | Binary name plus defining loader for ordinary named classes |
| Static initialization | Active use matters. Look for inlined constants and the earliest failure. |
| Heap vs process | Compare used, committed, resident and container measurements separately. |
| Metaspace | Check loader lifetime and dynamic class generation. |
| JIT allocation | Scalar replacement can remove an allocation. Source syntax alone cannot establish allocation rate. |
| Weak keys | Check whether a strong value points back to its key. |
| Memory leak | Identify the live owner, retained graph and missing release condition. |
| Worker reuse | Clean bindings in finally and restore nested state. |
| Cache budget | Define the unit, enforce eviction and account for overhead separately. |

**A concise answer to the opening incident**

“I would keep the heap limit unchanged while checking the container termination reason and comparing memory metrics over the same time range. Stable post-collection heap usage makes me look at heap commitment, loader counts, direct buffers and platform threads. I would compare native memory snapshots across a controlled workload, then trace the growing category to an owner. I would verify the fix across repeated cycles and measure both headroom and request latency.”

## 12. References

- [JVM Specification §2.5 and §2.6](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-2.html#jvms-2.5) defines runtime areas and frames. [JVM Specification chapter 5](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-5.html) covers loading, linking and initialization. [JLS chapter 12](https://docs.oracle.com/javase/specs/jls/se25/html/jls-12.html) gives active-use rules, initialization failure and unloading conditions.
- [ClassLoader](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ClassLoader.html), [reference strengths](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ref/package-summary.html), [Reference](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ref/Reference.html), [WeakHashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/WeakHashMap.html) and [ThreadLocal](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ThreadLocal.html) describe the ownership mechanisms used in the examples.
- [HotSpot performance enhancements](https://docs.oracle.com/en/java/javase/25/vm/java-hotspot-virtual-machine-performance-enhancements.html) explains tiered compilation and escape analysis. [JDK 25 changes](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-25.html) describes startup caches and method profiles.
- [MemoryUsage](https://docs.oracle.com/en/java/javase/25/docs/api/java.management/java/lang/management/MemoryUsage.html), [Native Memory Tracking](https://docs.oracle.com/en/java/javase/25/vm/native-memory-tracking.html), [jcmd](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jcmd.html) and [troubleshooting memory leaks](https://docs.oracle.com/en/java/javase/25/troubleshoot/troubleshooting-memory-leaks.html) document the diagnostic model and its limits.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · A08 — Reflection, annotations and I/O](../A-core-java/A08-reflection-annotations-and-io.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**B01 generated.** Next is **B02 — Garbage collection and tuning** (P0). Use `NEXT` to generate B02 or `READ AND NEXT` to confirm B01 as read and generate B02.

**Verification.** All five programs extracted from this chapter compiled on Temurin 25.0.5.1+2 with `--release 25 -Xlint:all -Werror` and passed their checks. Bytecode inspection confirmed the LIVE reads and class initializer. All six diagnostic commands ran against a temporary HotSpot process with NMT enabled outside the restricted sandbox. Memory counters are environment-specific. No production workload, forced out-of-memory event or JIT performance benchmark was used.
