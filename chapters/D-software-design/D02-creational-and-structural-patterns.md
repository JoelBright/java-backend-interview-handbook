# D02 — Creational and structural patterns

## 1. Metadata and learning objectives

**Volume D · Software design and low-level design · P0 · Java 25 LTS**

- **Background** · D01 introduces behavioral contracts and dependency ownership. B03 covers memory visibility. This chapter restates the guarantees used in the examples.
- **Environment** · JDK 25, UTF-8 source, standard library only, no preview features. Six Java listings share one directory. All report data and integrations are simulated in memory.
- **Goals** · Distinguish factory variants, build immutable requests, explain safe singleton publication, and choose among Adapter, Decorator, Facade and Proxy by tracing their observable behavior.

[Pattern guide](#3-fundamentals) · [Execution traces](#4-internal-mechanics) · [Java implementation](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A team adds a counter around an export service. Two requests arrive. The first is allowed and reaches storage. The second is denied. The dashboard reports one request. Another developer moves the counter one line in the wiring code. Now the dashboard reports two. Both callers receive exactly the same results as before.

```text
Count attempts       Counter → Access check → Storage       2 counted
Count storage calls  Access check → Counter → Storage       1 counted
```

Which version is correct? The answer depends on the metric's definition. Both wrappers expose the same interface. One adds measurement and the other controls whether the call proceeds. Changing their order changes the system's behavior.

**Creational patterns** organize how objects are selected, assembled and shared. **Structural patterns** organize how objects collaborate behind an interface. A pattern name is useful when it tells the next developer which decision belongs at a boundary and which behavior must survive a change.

| Requirement | Candidate pattern | Decision it localizes |
|---|---|---|
| Choose a report writer by format | Simple Factory | Map a requested format to a product |
| Let a specialized export workflow supply its writer | Factory Method | A subclass chooses one product inside an inherited workflow |
| Keep a writer and reader compatible | Abstract Factory | Select a related family of products |
| Assemble a request with optional settings | Builder | Validate and snapshot a complete configuration |
| Share one immutable catalog within a defined scope | Singleton | Define identity, initialization and lifetime |
| Connect a legacy file API to the application's storage interface | Adapter | Translate parameters, results and failures |
| Count calls to any storage implementation | Decorator | Add behavior around a compatible delegate |
| Offer one export operation over rendering and storage | Facade | Give the caller a smaller workflow API |
| Check access before invoking storage | Proxy | Mediate access to a target |

The worked examples are separate design decisions. The export service does not need all nine rows of this table installed at once.

## 3. Fundamentals

### 3.1 Factory is an overloaded word

A **product** is the object a creation mechanism supplies. A **creator** decides how or when to supply it. Ask who controls the choice.

| Term | Typical call | Where selection happens |
|---|---|---|
| Static factory method | `ReportRequest.forTenant("north")` | A named method creates or returns an instance. It may validate, cache or choose a subtype |
| Simple Factory | `Writers.forFormat(format)` | One function or collaborator chooses a concrete writer from input |
| Factory Method | `job.export(rows)` calls an overridable `createWriter()` | A subclass supplies the writer while the base workflow controls its use |
| Abstract Factory | `family.writer()` and `family.reader()` | One chosen factory supplies multiple compatible roles |

A static factory can also implement a simple selection policy. Capitalized Factory Method refers here to the design pattern based on an overridable creation operation. A Java static method is resolved without instance overriding. A method named create is insufficient evidence that the pattern is present.

**Interview test.** If you remove the subclass hierarchy and pass a writer into a constructor, what capability do you lose? If the caller already knows the writer and no inherited workflow needs a creation hook, constructor injection is often the clearest answer. If a fresh writer is needed for each export, a Supplier can express that requirement without a subclass per format. Document whether the supplier actually returns a fresh instance.

### 3.2 Abstract Factory and the two directions of change

Imagine two report formats. Each needs a writer and a reader. A single family selection keeps the components paired.

| Family | Writer | Reader |
|---|---|---|
| Decimal | Emit base-10 identifiers | Parse base-10 identifiers |
| Hexadecimal | Emit base-16 identifiers | Parse base-16 identifiers |

Adding a third format can be localized to a new family. Adding a checksum verifier to the factory contract creates work for every family. Abstract Factory suits a stable set of product roles with several interchangeable families.

An untyped factory alone cannot stop a caller from taking the writer from one family and the reader from another. Encapsulate family selection inside the workflow, tag the serialized representation, or use types that express compatibility. Section 10.2 demonstrates a concrete failure where a mismatch produces a plausible but incorrect number.

### 3.3 Builder and value objects

A builder is useful when a construction process has several optional decisions, repeated components or invariants spanning multiple fields. The client should be able to tell which arguments are required, which have defaults and when validation occurs.

- Put essential inputs in a constructor or named entry point.
- Let builder methods collect optional settings. Check final cross-field constraints in the product constructor so direct construction cannot bypass them.
- Copy mutable collections before publishing the product. A record makes its component references final. It does not recursively freeze their contents.
- Document whether the builder supports reuse. A reusable builder must leave earlier products unchanged. Keep mutable builders confined to one caller unless synchronization is part of the design.

For two required arguments with obvious meanings, a constructor may be sufficient. A fluent API describes how calls are written. It becomes a builder when those calls assemble a product with a defined completion step.

### 3.4 Singleton requires a scope and a publication argument

“One instance” is incomplete. A static field belongs to a particular loaded class. Two defining class loaders can load distinct copies. Separate application processes have separate heaps. In Spring, singleton scope normally means one shared instance per bean definition per container. Two bean definitions of the same class can produce two singleton beans.

| Technique | Initialization | Main trade-off |
|---|---|---|
| Private constructor and static final field | During initialization of the declaring class | Simple when construction is cheap and reliable |
| Nested holder class | During initialization of the holder on first active use | Defers creation until the accessor needs the holder |
| Single-element enum | During enum initialization | Concise identity with built-in enum serialization semantics |
| Synchronized accessor | On demand under a monitor | Straightforward locking. Decide how failed construction should behave |
| Double-checked locking | On demand with a volatile reference and synchronized second check | Correct when implemented carefully, with more moving parts |
| Application-managed shared object | During assembly or according to configured scope | Lifecycle, replacement and testing can be explicit |

A private constructor restricts normal construction. Safe publication determines whether other threads observe initialized state. Thread safety of later operations is a third question. A safely published singleton containing a mutable ArrayList can still suffer races if several requests modify it.

For a resource such as a connection pool, ask who closes it, how credentials rotate and how a failed connection attempt is retried. A lifecycle-managed object is often easier to operate than a globally accessible static resource.

### 3.5 Four ways to put an object in front of another

| Pattern | What the caller sees | What the intermediary does | Example |
|---|---|---|---|
| Adapter | The interface the client needs | Translates another API into that interface | Map a legacy integer status to a domain result |
| Decorator | A compatible component interface | Adds behavior before or after delegation | Record call count or compress output |
| Facade | A purpose-specific operation | Coordinates several lower-level objects | Render a report and submit it to storage |
| Proxy | A stand-in for the target | Controls access, location or initialization | Check permission before invoking storage |

Adapter answers “How can these incompatible interfaces work together?” Decorator answers “How can I add a responsibility to this component?” Facade answers “How much subsystem knowledge should the caller need?” Proxy answers “Under what conditions should the target be reached?”

Decorator and Proxy can have identical class diagrams. Look at the promise made to the caller. A measuring decorator should preserve the delegate's result and failure behavior. An access proxy may reject a call without invoking the target, so rejection must be part of the public contract. A caching wrapper can act as a proxy when it controls whether the target is consulted. It must also define freshness and isolation.

## 4. Internal mechanics

### 4.1 Separate assembly from request execution

Conceptual component view for the report example

```text
Bootstrap creates and connects the following objects

ExportFacade ──► Renderer
      │
      └────────► Store interface
                   ▲
                   │ implemented by each layer
               AccessProxy ──► CountingStore ──► LegacyAdapter ──► LegacyFiles
```

The facade depends on the renderer and the application's Store interface. It has no reason to know the vendor's integer status codes. The adapter knows both contracts. The proxy and decorator accept any Store, which lets the composition root choose their order.

Conceptual request sequence with the counter inside the access check

```text
Caller       Facade       Renderer       AccessProxy     Counter      Adapter
  │            │              │                │             │           │
  ├─ export ──►│              │                │             │           │
  │            ├─ render ────►│                │             │           │
  │            │◄─ content ───┤                │             │           │
  │            ├─ save ───────────────────────►│             │           │
  │            │              │                ├─ allowed ───►├─ save ───►│
  │            │              │                │             │◄─ result ─┤
  │            │◄──────────────────────────────┴─────────────┘           │
  │◄─ result ──┤              │                                          │
```

A denied call still reaches the renderer in this design. The proxy protects the storage operation. It does not protect earlier data access. The demonstration renders a caller-supplied numeric ID only. If rendering reads sensitive records, authorize the export before loading those records and retain storage checks where separate permissions apply.

### 4.2 Trace the failure path

Assume a legacy save operation returns 0 on success, 9 for a name conflict and an unfamiliar status when the result cannot be established. It may throw a timeout after the remote side has written the file.

| Event | Outer attempt counter | Inner storage counter | Legacy calls | Caller sees |
|---|---:|---:|---:|---|
| Allowed and saved | 1 | 1 | 1 | SAVED |
| Denied | 1 | 0 | 0 | DENIED |
| Existing filename | 1 | 1 | 1 | CONFLICT |
| Timeout after sending | 1 | 1 | 1 | UNKNOWN |
| Unexpected programming exception | 1 | 1 | 1 | Exception propagates |

The counters increment on entry. A success counter would instead increment after a SAVED result. A duration metric normally ends in a finally block so exceptional exits are included. Retrying inside a counter counts one logical operation. Counting inside a retry loop measures physical attempts. Name each metric accordingly.

### 4.3 Prove safe lazy initialization

For the holder technique, calling the outer accessor triggers a read of a nonconstant static field on the nested holder. The JVM coordinates class initialization. One initializing thread creates the instance and completes initialization before other threads use the initialized class. The publication argument comes from the class initialization rules, independent of how many times a test is run.

Double-checked locking uses a different mechanism. The following is an illustrative fragment inside a class called Catalog with a private constructor.

```text
private static volatile Catalog instance;

static Catalog get() {
    Catalog value = instance;
    if (value == null) {
        synchronized (Catalog.class) {
            value = instance;
            if (value == null) {
                value = new Catalog();
                instance = value;
            }
        }
    }
    return value;
}
```

The first read avoids locking after initialization. The second read handles two callers that both initially saw null. The volatile write publishes the initialized reference to subsequent volatile readers. Removing volatile leaves the fast path without the intended publication guarantee. Publishing this from inside the constructor would introduce a separate early-escape problem.

**Failure behavior matters.** If initialization of a static holder fails, that class can enter an erroneous state. A later use can fail with NoClassDefFoundError. A constructor failure inside an ordinary synchronized accessor can leave the field null and permit a later attempt. Keep transient remote work out of class initialization when recovery is required.

### 4.4 Manual and generated proxies

A manual proxy implements a known interface and delegates explicitly. A JDK dynamic proxy routes calls on its proxy interfaces to an InvocationHandler. The handler must account for method return types, declared exceptions and calls such as equals, hashCode and toString. If reflection wraps an exception, preserve the intended caller-visible failure.

In Spring's proxy-based interception model, a call made through the proxy can receive advice. A direct call from one target method to another through this bypasses that external proxy. A transaction or metric expected on the second method may therefore be missing. Test the actual entry path and separate the advised operation into a collaborator when it deserves its own boundary. The runnable examples below use manual proxies so the exact call path is visible.

## 5. Implementation

Save each Java listing under its public class name in the same directory. The first two programs run independently.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror WriterCreation.java ExportService.java
java WriterCreation
java ExportService
```

### 5.1 WriterCreation.java — Simple Factory versus Factory Method

**Requirement.** Export a nonnegative report identifier using decimal or hexadecimal digits. The job owns validation and a common report prefix. A caller may choose a format directly, or a specialized job may provide a fixed writer.

```java
import java.util.Objects;

public class WriterCreation {
    public enum Format { DECIMAL, HEX }

    @FunctionalInterface
    public interface Writer {
        String write(long id);
    }

    public static Writer forFormat(Format format) {
        return switch (format) {
            case DECIMAL -> Long::toString;
            case HEX -> Long::toHexString;
        };
    }

    public abstract static class Job {
        protected abstract Writer createWriter();

        public final String export(long id) {
            if (id < 0) throw new IllegalArgumentException("negative ID");
            Writer writer = Objects.requireNonNull(createWriter());
            return "report-" + writer.write(id);
        }
    }

    public static final class DecimalJob extends Job {
        @Override protected Writer createWriter() { return Long::toString; }
    }

    public static final class HexJob extends Job {
        @Override protected Writer createWriter() { return Long::toHexString; }
    }

    public static void main(String[] args) {
        if (!forFormat(Format.DECIMAL).write(31).equals("31")
                || !forFormat(Format.HEX).write(31).equals("1f")
                || !new DecimalJob().export(31).equals("report-31")
                || !new HexJob().export(31).equals("report-1f")
                || !new HexJob().export(0).equals("report-0")) {
            throw new AssertionError();
        }
        try {
            new DecimalJob().export(-1);
            throw new AssertionError("negative ID accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("WriterCreation OK");
        }
    }
}
```

Expected output is `WriterCreation OK`. The static selector chooses by format. The inherited export method dispatches createWriter to the subclass and retains control of validation and prefixing. The low-level writer assumes the caller has validated the ID. Expose the validated operation to clients that must obey that invariant.

These are two illustrative routes to a writer. Maintaining both independently in a production library could duplicate the selection knowledge. Choose the simpler selector for a fixed list of formats. Prefer the overridable hook when subclasses already specialize a larger workflow. Neither route promises distinct object identity for stateless method references.

### 5.2 ExportService.java — Adapter, Decorator, Proxy and Facade together

**Requirement.** Render a numeric report ID, restrict writes to the caller's granted tenant, measure calls that reach storage and translate legacy outcomes. Use a fictional client. A timeout is ambiguous. Never attempt an automatic second write in this example.

The grant in this simulation comes from a fixed test fixture. A deployed service would derive it from a verified security context and check the requested resource. The tenant string is passed as a separate field. It is never used as a filesystem path.

```java
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

public class ExportService {
    public enum Result { SAVED, CONFLICT, DENIED, UNKNOWN }

    public record Document(String tenant, long id, String content) {
        public Document {
            if (Objects.requireNonNull(tenant).isBlank() || id < 0) {
                throw new IllegalArgumentException("document");
            }
            Objects.requireNonNull(content);
        }
    }

    @FunctionalInterface
    public interface Store {
        Result save(Document document);
    }

    @FunctionalInterface
    public interface LegacyFiles {
        int put(String tenant, long number, String body) throws TimeoutException;
    }

    public static final class LegacyAdapter implements Store {
        private final LegacyFiles client;

        public LegacyAdapter(LegacyFiles client) {
            this.client = Objects.requireNonNull(client);
        }

        @Override public Result save(Document document) {
            try {
                return switch (client.put(document.tenant(), document.id(), document.content())) {
                    case 0 -> Result.SAVED;
                    case 9 -> Result.CONFLICT;
                    default -> Result.UNKNOWN;
                };
            } catch (TimeoutException lostReply) {
                return Result.UNKNOWN;
            }
        }
    }

    public static final class CountingStore implements Store {
        private final Store delegate;
        private final AtomicLong calls = new AtomicLong();

        public CountingStore(Store delegate) {
            this.delegate = Objects.requireNonNull(delegate);
        }

        @Override public Result save(Document document) {
            calls.incrementAndGet();
            return delegate.save(document);
        }

        public long calls() { return calls.get(); }
    }

    public static final class AccessProxy implements Store {
        private final String grantedTenant;
        private final Store delegate;

        public AccessProxy(String grantedTenant, Store delegate) {
            this.grantedTenant = Objects.requireNonNull(grantedTenant);
            this.delegate = Objects.requireNonNull(delegate);
        }

        @Override public Result save(Document document) {
            if (!grantedTenant.equals(document.tenant())) return Result.DENIED;
            return delegate.save(document);
        }
    }

    @FunctionalInterface
    public interface Renderer {
        String render(long id);
    }

    public static final class ExportFacade {
        private final Renderer renderer;
        private final Store store;

        public ExportFacade(Renderer renderer, Store store) {
            this.renderer = Objects.requireNonNull(renderer);
            this.store = Objects.requireNonNull(store);
        }

        public Result export(String tenant, long id) {
            if (Objects.requireNonNull(tenant).isBlank() || id < 0) {
                throw new IllegalArgumentException("export");
            }
            return store.save(new Document(tenant, id, renderer.render(id)));
        }
    }

    public static void main(String[] args) {
        LegacyFiles files = (tenant, id, body) -> {
            if (!tenant.equals("north") || !body.equals("report-" + id)) {
                throw new AssertionError("incorrect translation");
            }
            if (id == 3) throw new TimeoutException();
            if (id == 2) return 9;
            return id == 1 ? 0 : 42;
        };
        var measured = new CountingStore(new LegacyAdapter(files));
        var facade = new ExportFacade(id -> "report-" + id, new AccessProxy("north", measured));
        if (facade.export("north", 1) != Result.SAVED
                || facade.export("south", 1) != Result.DENIED
                || facade.export("north", 2) != Result.CONFLICT
                || facade.export("north", 3) != Result.UNKNOWN
                || facade.export("north", 4) != Result.UNKNOWN
                || measured.calls() != 4) throw new AssertionError();
        System.out.println("5 exports, " + measured.calls() + " storage calls");
    }
}
```

Expected output is `5 exports, 4 storage calls`. The access proxy stops the south request. Two different pieces of evidence, a timeout and an unfamiliar status, produce UNKNOWN. The decorator preserves this result. A programming exception from the client would propagate, as the wrapper-order tests demonstrate later.

**Change exercise with answers.** If the vendor changes code 9 to 409, update the adapter and its contract tests. If a dashboard needs attempted exports, count outside the proxy or at the facade depending on whether invalid requests must count. If rendering begins reading sensitive data, move an authorization check before that read. Adding another storage decorator cannot protect data already retrieved.

## 6. Alternatives and trade-offs

| Decision | Simpler option | When additional structure earns its cost |
|---|---|---|
| Writer selection | A constructor or one switch | Different clients need distinct creation policies or product families |
| Request construction | A validated record constructor | Several options, repeated fields or cross-field constraints make positional calls hard to review |
| Shared catalog | Construct once at startup and inject | Lazy, class-scoped identity is an explicit requirement and initialization is reliable |
| Vendor translation | A local conversion function | Several operations must preserve a common domain contract across a changing vendor API |
| Metrics | Instrument the one relevant method | Multiple interchangeable implementations need identical behavior and independent tests |
| Workflow | Direct calls from one cohesive caller | Repeated subsystem coordination exposes clients to several implementation details |
| Access mediation | Explicit permission check at the operation boundary | Several clients need a controlled reference to an interchangeable target |

With k wrappers, a synchronous invocation can traverse O(k) extra calls and stack frames. The exact cost depends on each layer and any external work. Deep chains also complicate debugging. Keep the assembly code visible and name each layer after its role. A facade can reduce the number of calls a client writes without reducing the number of network calls the subsystem performs.

**Java 8 and 21.** Interfaces, lambdas, method references, enum constants and static holders work in Java 8. A Java 8 port needs ordinary immutable classes, explicit local types, traditional switches, defensive collection copies and a suitable blank-string check. The concurrency exercise uses virtual threads and automatic executor closing available on Java 21 and 25. For Java 8, use a bounded executor, explicit shutdown and a start signal that does not require all queued tasks to start simultaneously.

## 7. Production considerations

### 7.1 Ownership and lifetime

Document who owns each resource. If an adapter borrows a pooled client, closing it after each save can break unrelated requests. If a factory opens a stream per export, define who closes it on success and failure. A decorator around a stream may propagate close to the underlying resource. Check the actual contract before stacking wrappers.

A singleton with a tenant-specific grant can leak one tenant's authority into another request. In the example, AccessProxy is bound to one grant. Construct it for the appropriate caller or inject a collaborator that resolves a trusted authorization context per invocation. Stateless reusable components can still point to unsafe mutable delegates. AtomicLong protects its counter only.

### 7.2 Failure, consistency and recovery

The facade does not create a transaction across storage and an application database. If a write succeeds and its reply is lost, an immediate retry with a different document identity may create a duplicate. A production export might use a durable key containing tenant, report ID and revision plus a fingerprint of the requested content.

```text
Claim key → render immutable revision → write → record confirmation
                                  ↘ ambiguous reply → reconcile stored revision
```

Coordinate competing claims across replicas in shared durable storage. Reuse the same identity according to the provider's documented retry contract. A conflict is evidence that an object exists under a key only if the provider defines it that way. Verify tenant, revision and content before treating a conflict as success. If the provider cannot establish the outcome, keep the attempt unresolved for review.

### 7.3 Ordering, observability and scale

- **Access and caching.** Check authorization before returning protected cached content. Scope cache keys to the relevant tenant, report revision and visibility rules. A cache hit that bypasses permission checks can disclose data.
- **Retries and counters.** Place counters deliberately around retry boundaries. Track logical requests, physical attempts, denials, conflicts, unknown replies and elapsed time separately. Keep report bodies and credentials out of logs.
- **Builder limits.** Cap columns, rows and payload size before expensive rendering. A record that snapshots a large list can temporarily retain a second set of references. Stream large exports where the target API permits it.
- **Diagnostics.** When counts diverge, trace one request through each wrapper and compare increment points. When initialization fails, inspect the first exception in the logs. A later class-initialization error may hide the original cause.
- **Testing.** Exercise denied paths with a delegate that fails immediately if reached. Inject timeouts and malformed status codes. Validate resource cleanup and recovery against the actual integration separately from the local examples.

## 8. Interview questions and answers

### 1. What is the difference between a static factory and Factory Method?

A static factory is a named creation method. It can choose a concrete implementation, reuse an instance or validate inputs. In the Factory Method pattern a creator defines a workflow and a subclass overrides a creation operation used by that workflow. I look for the variation mechanism before naming the pattern.

### 2. When does Abstract Factory become worthwhile?

When several products must work together and clients should select a compatible family once. A writer and reader that share a format are a useful example. If there is only one product and one runtime choice, a function or simple factory is usually sufficient.

### 3. Can a record replace a builder?

A record is a concise product type. A builder organizes construction. A record with a short, obvious constructor may need no extra machinery. With many optional settings, I can build a record through a builder and keep final invariant checks in the record constructor.

### 4. Why is a final collection field insufficient for immutability?

Final prevents reassignment of the reference. The caller may still own the same mutable list and edit its contents. I take a snapshot and ensure the elements themselves have suitable immutability or copying semantics. An unmodifiable view over a list that the caller still owns can reflect later changes.

### 5. Why is double-checked locking unsafe without volatile?

The unsynchronized fast path can observe a published reference without the intended visibility guarantee for the construction writes. The second check prevents duplicate construction after waiting for the lock. Volatile provides the publication ordering for the fast path. If the holder idiom fits the lifecycle, I prefer the smaller proof.

### 6. Can two instances of a singleton exist?

First define the scope. Separate defining class loaders can have independent static fields. A container can have two bean definitions for the same class, and separate JVMs have separate memory. A cluster-wide exclusivity requirement needs coordination beyond a Java static field.

### 7. How do you distinguish Adapter, Decorator and Proxy in unfamiliar code?

I inspect the contract and call path. An adapter translates incompatible operations. A decorator adds behavior while preserving the component role. A proxy controls access to the target and may satisfy or reject a request without reaching it. Delegation alone does not identify the pattern.

### 8. Is a facade a service that contains every business rule?

A facade gives clients a focused operation across collaborating components. When it starts parsing vendor codes, enforcing unrelated pricing policies and managing connection details, its responsibilities have expanded. I would move each independent decision to the component that owns it and keep orchestration visible.

### 9. Can decorator order affect correctness?

Yes. A counter outside a permission check measures attempts. One inside measures allowed calls. A cache outside an access check can return protected data before authorization runs. I test both the return value and whether the delegate was reached, since an output-only assertion can miss the distinction.

### 10. How do you test a singleton without making tests order-dependent?

I keep shared state immutable where possible and inject dependencies into consumers so their tests can use local instances or fakes. I isolate initialization tests in a fresh JVM if first-use behavior matters. A stress test can expose regressions, while the class initialization or memory-model argument explains why publication is safe.

## 9. Production scenarios

### 1. A supposedly single scheduler runs once on every replica. What went wrong?

Each replica created its own instance inside its own process. Decide whether the requirement is one elected scheduler, one execution per time slot or one visible business effect. A durable unique job key can protect a scheduled slot. If ownership can move after a lease expires, guard against stale workers and make effects replay-safe. Test failover during an in-progress job.

### 2. An updated SDK returns success when the export was only queued. Where should the change go?

Inspect the provider's definition of acceptance. If the application promises durable storage, the adapter cannot return SAVED based solely on queue acceptance. Preserve the job reference and model a pending result when clients need to track it. Update the facade's contract and caller tests if the externally visible workflow becomes asynchronous.

### 3. Report columns from a previous customer appear in a new export. How would you investigate?

Check for a shared mutable builder, retained per-request state and products holding live list references. Reproduce with two sequential requests using disjoint columns, then with concurrent requests. Allocate one builder per request, copy the finished column list and validate the authorized projection before rendering. Review any cache keys that omit tenant or column selection.

### 4. A team sees fewer denied requests after adding a cache. Is that an improvement?

Trace a denied user requesting an already cached report. Verify that authorization runs on a cache hit and that metrics count the intended stage. Disable the unsafe path if the cache can bypass access control. Revalidate affected entries, inspect access records under the incident process and add a regression test for a cache warmed by another caller.

## 10. Solved problems

### 10.1 ReportRequest.java — build a reusable configuration without aliasing

**Problem.** Require a nonblank tenant and at least one distinct, nonblank column. Default to 100 rows with a maximum of 10,000. Detailed exports may contain at most 500 rows. Preserve column order. A caller may reuse the builder, but subsequent edits must leave prior requests unchanged.

A telescoping constructor can represent the inputs but makes optional values harder to read. A builder supplies named operations. The canonical constructor snapshots the collection and validates the final combination, including direct record construction.

```java
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

public class ReportRequest {
    public record Request(String tenant, List<String> columns, int rows, boolean detailed) {
        public Request {
            if (Objects.requireNonNull(tenant).isBlank()) {
                throw new IllegalArgumentException("tenant");
            }
            columns = List.copyOf(columns);
            if (columns.isEmpty() || columns.stream().anyMatch(String::isBlank)
                    || new HashSet<>(columns).size() != columns.size()) {
                throw new IllegalArgumentException("columns");
            }
            if (rows < 1 || rows > 10_000 || (detailed && rows > 500)) {
                throw new IllegalArgumentException("row limit");
            }
        }
    }

    public static final class Builder {
        private final String tenant;
        private final List<String> columns = new ArrayList<>();
        private int rows = 100;
        private boolean detailed;

        public Builder(String tenant) { this.tenant = Objects.requireNonNull(tenant); }
        public Builder column(String name) { columns.add(Objects.requireNonNull(name)); return this; }
        public Builder rows(int value) { rows = value; return this; }
        public Builder detailed(boolean value) { detailed = value; return this; }
        public Request build() { return new Request(tenant, columns, rows, detailed); }
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("invalid request accepted");
        } catch (IllegalArgumentException expected) {
            // Expected domain validation failure.
        }
    }

    public static void main(String[] args) {
        var builder = new Builder("north").column("id");
        Request first = builder.build();
        Request next = builder.column("amount").detailed(true).rows(500).build();
        if (!first.columns().equals(List.of("id")) || first.rows() != 100
                || first.detailed() || !next.columns().equals(List.of("id", "amount"))
                || next.rows() != 500 || !next.detailed()) throw new AssertionError();
        invalid(() -> builder.rows(501).build());
        invalid(() -> new Builder("north").build());
        invalid(() -> new Builder("north").column("id").column("id").build());
        invalid(() -> new Request("north", List.of("id"), 10_001, false));
        invalid(() -> new Request(" ", List.of("id"), 1, false));
        try {
            first.columns().add("hidden");
            throw new AssertionError("mutable columns");
        } catch (UnsupportedOperationException expected) {
            System.out.println("ReportRequest OK");
        }
    }
}
```

The first build copies [id]. The second build sees [id, amount] without changing the first request. List.copyOf rejects null elements and String elements are immutable. Distinctness here uses exact string equality. A case-insensitive catalog would need an explicit normalization rule. The builder retains its most recent settings even after a failed build.

For c bounded-length names with ordinary hash distribution, validation and copying take expected O(c) time, O(c) temporary set storage and O(c) product references. A product with mutable column descriptors would need a deeper snapshot.

### 10.2 CodecFamilies.java — create compatible readers and writers

**Problem.** A decimal writer emits 31 as `31`. An untagged hexadecimal reader accepts those characters and returns 49. Prevent a mixed-family read from silently changing the identifier. Support nonnegative long values and reject unknown formats.

**Approach.** Select a family once and obtain both roles from it. Prefix every encoded value with a family tag. The tag is part of the wire contract and protects against accidental cross-family decoding. It provides no authenticity guarantee.

```java
import java.util.List;

public class CodecFamilies {
    @FunctionalInterface public interface Writer { String encode(long value); }
    @FunctionalInterface public interface Reader { long decode(String text); }

    public interface Family {
        Writer writer();
        Reader reader();
    }

    public enum Numeric implements Family {
        DECIMAL("D/", 10), HEX("H/", 16);

        private final String tag;
        private final int radix;

        Numeric(String tag, int radix) {
            this.tag = tag;
            this.radix = radix;
        }

        @Override public Writer writer() {
            return value -> {
                if (value < 0) throw new IllegalArgumentException("negative ID");
                return tag + Long.toString(value, radix);
            };
        }

        @Override public Reader reader() {
            return text -> {
                if (!text.startsWith(tag)) throw new IllegalArgumentException("format");
                long value = Long.parseLong(text.substring(tag.length()), radix);
                if (value < 0) throw new IllegalArgumentException("negative ID");
                return value;
            };
        }
    }

    private static void reject(Reader reader, String input) {
        try {
            reader.decode(input);
            throw new AssertionError("invalid encoding accepted");
        } catch (IllegalArgumentException expected) {
            // Includes NumberFormatException for malformed numeric content.
        }
    }

    public static void main(String[] args) {
        int cases = 0;
        for (Family family : List.of(Numeric.DECIMAL, Numeric.HEX)) {
            Writer writer = family.writer();
            Reader reader = family.reader();
            for (long id = 0; id <= 1023; id++) {
                if (reader.decode(writer.encode(id)) != id) throw new AssertionError();
                cases++;
            }
            if (reader.decode(writer.encode(Long.MAX_VALUE)) != Long.MAX_VALUE) {
                throw new AssertionError();
            }
            cases++;
        }
        if (!Numeric.HEX.writer().encode(31).equals("H/1f")
                || !Numeric.DECIMAL.writer().encode(31).equals("D/31")) {
            throw new AssertionError();
        }
        reject(Numeric.HEX.reader(), "D/31");
        reject(Numeric.DECIMAL.reader(), "H/1f");
        reject(Numeric.DECIMAL.reader(), "X/31");
        reject(Numeric.HEX.reader(), "H/xyz");
        reject(Numeric.DECIMAL.reader(), "D/-1");
        System.out.println(cases + " codec round trips OK");
    }
}
```

For ID 31 the decimal family emits D/31. The hex reader checks H/ before parsing and rejects the mismatch. The two independent known encodings matter because a writer and reader could agree with each other while both use the wrong radix. The test performs 1,025 round trips per family plus malformed-input checks.

The factory interface exposes two roles. The enum is a compact implementation of these two fixed families. An additional implementation of Family can supply a new pair without changing the existing families. A single codec with two methods would be simpler if every client always used both operations together. For a string of length m, parsing takes O(m) time and this implementation can allocate O(m) temporary characters for the numeric portion.


### 10.3 CatalogCheck.java — exercise safe publication under contention

**Problem.** Lazily publish one immutable catalog per loaded Catalog class. All callers should see the same identity and a complete list of formats. Show how to exercise concurrent first access without relying on a sleep to arrange timing.

**Approach.** A nested holder owns the instance. A start latch releases virtual-thread tasks after submission. The main thread retrieves results through Future.get and verifies reference identity and content. The constructor counter exists only to make duplicate construction observable in this exercise.

```java
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public class CatalogCheck {
    private static final AtomicInteger constructions = new AtomicInteger();

    public static final class Catalog {
        private final List<String> formats;

        private Catalog() {
            constructions.incrementAndGet();
            formats = List.of("decimal", "hex");
        }

        private static final class Holder {
            private static final Catalog INSTANCE = new Catalog();
        }

        public static Catalog instance() { return Holder.INSTANCE; }
        public List<String> formats() { return formats; }
    }

    public static void main(String[] args) throws Exception {
        int tasks = 256;
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Catalog>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                for (int i = 0; i < tasks; i++) {
                    results.add(executor.submit(() -> {
                        start.await();
                        Catalog catalog = Catalog.instance();
                        if (!catalog.formats().equals(List.of("decimal", "hex"))) {
                            throw new AssertionError("incomplete catalog");
                        }
                        return catalog;
                    }));
                }
            } finally {
                start.countDown();
            }
            Catalog first = results.get(0).get();
            for (Future<Catalog> result : results) {
                if (result.get() != first) throw new AssertionError("distinct instances");
            }
        }
        if (constructions.get() != 1) throw new AssertionError("construction count");
        System.out.println(tasks + " callers, one catalog");
    }
}
```

The first active use of Holder initializes INSTANCE. Other callers observe the completed initialization. The list contains immutable strings and no mutating operation is exposed. A monitor around every formats call is unnecessary for this immutable state.

The latch allows contention but cannot guarantee that all 256 tasks run simultaneously. One successful run cannot prove the absence of a race in an arbitrary implementation. The class initialization rules in §4.3 supply the proof for this design. The harness stores O(t) futures for t submissions. The catalog itself holds one fixed list per loaded class.

### 10.4 WrapperOrder.java — prove the effect of proxy and decorator order

**Problem.** A permitted caller must reach the storage target once. A denied caller must never reach it. Both arrangements should expose identical results, while an outer counter must include denials and an inner counter must exclude them. An unexpected delegate exception must propagate unchanged.

**Approach.** Reuse ExportService from §5.2. Place counters on both sides of a single proxy, so one execution measures both positions. Use an independently instrumented target to detect accidental double delegation.

```java
import java.util.concurrent.atomic.AtomicInteger;

public class WrapperOrder {
    public static void main(String[] args) {
        var targetCalls = new AtomicInteger();
        var failure = new IllegalStateException("scripted failure");
        ExportService.Store target = document -> {
            if (!document.tenant().equals("north")) throw new AssertionError("denied write");
            targetCalls.incrementAndGet();
            if (document.id() == 99) throw failure;
            return ExportService.Result.SAVED;
        };

        var inner = new ExportService.CountingStore(target);
        var proxy = new ExportService.AccessProxy("north", inner);
        var outer = new ExportService.CountingStore(proxy);

        for (int id = 0; id < 20; id++) {
            var allowed = new ExportService.Document("north", id, "ok");
            var denied = new ExportService.Document("south", id, "blocked");
            if (outer.save(allowed) != ExportService.Result.SAVED
                    || outer.save(denied) != ExportService.Result.DENIED) {
                throw new AssertionError("result changed");
            }
        }
        if (outer.calls() != 40 || inner.calls() != 20 || targetCalls.get() != 20) {
            throw new AssertionError("incorrect delegation");
        }
        try {
            outer.save(new ExportService.Document("north", 99, "failure"));
            throw new AssertionError("failure swallowed");
        } catch (IllegalStateException observed) {
            if (observed != failure) throw new AssertionError("failure replaced");
        }
        if (outer.calls() != 41 || inner.calls() != 21 || targetCalls.get() != 21) {
            throw new AssertionError("failed attempt absent");
        }
        System.out.println("41 attempts, 21 target calls, 20 denials");
    }
}
```

The first 40 requests include 20 denials. The final permitted request fails inside the target. Both counters have already incremented, and the same exception object reaches the caller. Therefore the inner counter measures attempts at the target, including one failure. Only 20 operations succeeded.

For this fixed chain the additional work and state per call are constant. Retaining one count per tenant or per report would introduce a separate cardinality and lifecycle problem. The access check here illustrates control flow with synthetic inputs. It is not an authentication system.

### Run all six programs

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror WriterCreation.java ExportService.java ReportRequest.java CodecFamilies.java CatalogCheck.java WrapperOrder.java
java WriterCreation
java ExportService
java ReportRequest
java CodecFamilies
java CatalogCheck
java WrapperOrder
```

Expected output

```text
WriterCreation OK
5 exports, 4 storage calls
ReportRequest OK
2050 codec round trips OK
256 callers, one catalog
41 attempts, 21 target calls, 20 denials
```

## 11. Quick revision

| Interview prompt | First decision | Edge case to demonstrate |
|---|---|---|
| Create an object | Who chooses the concrete product? | A new format with a different lifecycle |
| Create a compatible family | Which products must agree? | Decimal text misread as hex |
| Construct an immutable request | When is the snapshot taken? | Reuse the builder after the first build |
| Share one instance | What is the scope and publication mechanism? | Separate class loaders or replicas |
| Integrate an old API | What does each legacy outcome mean? | Timeout after a possible write |
| Add monitoring | Which event does the metric count? | Denial or exceptional exit |
| Simplify a workflow | Which coordination belongs behind the facade? | Write succeeds but local recording fails |
| Control access | Can any caller bypass the intended check? | Protected content served from cache |

**Opening question.** “Is the change about choosing an object, assembling it, controlling its lifetime or mediating calls to an existing object?”

**Design defense.** “The adapter owns legacy status translation. The facade coordinates rendering and saving. The proxy can refuse a write. The decorator counts calls at a specific position in that chain.”

**Concurrency argument.** “Class initialization safely publishes the catalog within its loader scope. Immutability protects subsequent reads. Neither property coordinates work across JVMs.”

## 12. References

- The Java SE 25 language specification explains [class initialization](https://docs.oracle.com/javase/specs/jls/se25/html/jls-12.html#jls-12.4.2) and [happens-before ordering](https://docs.oracle.com/javase/specs/jls/se25/html/jls-17.html#jls-17.4.5), including volatile publication.
- Java 25 documents [List.copyOf](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/List.html) and the [virtual-thread executor](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html) used in the examples.
- The Java 25 [Proxy API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/reflect/Proxy.html) describes generated interface proxies. [FilterInputStream](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/io/FilterInputStream.html) illustrates wrapping an existing stream behind the same component type.
- The Spring Framework reference explains [bean scopes](https://docs.spring.io/spring-framework/reference/core/beans/factory-scopes.html) and [proxying mechanisms and self-invocation](https://docs.spring.io/spring-framework/reference/core/aop/proxying.html).

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · D01 — SOLID and design principles](D01-solid-and-design-principles.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**D02 generated.** Next is **D03 — Behavioral patterns** (P0). Use `NEXT` to generate D03 or `READ AND NEXT` to confirm D02 as read and generate D03.

**Verification.** All six listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features and ran successfully. Storage and grants were simulated. CatalogCheck ran in five fresh JVMs. Each run observed one catalog across 256 callers. No external storage, Spring context or multi-replica deployment was tested.
