# A07 — Java 8 to 25 evolution

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Java 22–25 timeline, virtual threads and migration. The original examples retain their stated release targets.

## 1. Metadata and learning objectives

**Volume A · Core Java and language foundations · P0 (essential)**

- **Background** · A02 on object contracts, A05 on collections and A06 on streams are helpful. Key rules are restated here.
- **Baseline** · Java 8 for legacy compatibility and Java 21 for new examples. Java 11 and 17 are migration milestones. No prior experience deploying those versions is assumed.
- **Audience** · Senior Java developers, technical leads and architects explaining upgrade decisions.

You should be able to place features on a release timeline, identify which code needs preview flags, diagnose a failing upgrade, and choose a Java 21 feature for a concrete business requirement. All domain examples are fictional. Named programs use the JDK only.

[Timeline](#3-fundamentals-and-release-timeline) · [Mechanics](#4-internal-mechanics) · [Programs](#5-implementation) · [Migration](#7-production-migration) · [Interview answers](#8-interview-questions-and-answers) · [Solutions](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A team builds a shared pricing library on JDK 21. One client still runs Java 8. A second service runs Java 17. The library passes every test on the build machine. Can both clients use it?

The build machine alone cannot answer that question. Check four things independently.

| Question | Example failure |
|---|---|
| Can the compiler parse the source at the selected language level? | A Java 8 source target rejects a record declaration. |
| Can the deployment JVM load the resulting class file? | Java 17 cannot load ordinary Java 21 class files. |
| Are the referenced APIs and dependencies present? | An older JVM can load compatible bytecode yet fail when a newer method is invoked. |
| Does the application still behave correctly? | A library attempts deep reflection into a JDK package that is now strongly encapsulated. |

For this library, keep a compatible Java 8 artifact if that is the agreed contract. Build it with `javac --release 8` on JDK 21, verify every runtime dependency, and run its tests on the oldest supported JVM. A Java 21 service can consume that library while using newer features internally. If the library itself needs Java 21 APIs, decide whether to raise its minimum baseline or publish a separate adapter.

A strong migration answer distinguishes **the JDK used to build, the release targeted by the artifact, and the runtime used to serve traffic**.

## 3. Fundamentals and release timeline

### 3.1 What arrived when?

Dates below are general availability months. LTS labels follow Oracle's support designation within the Java 8–21 range. Maintenance terms and update availability depend on the distribution and provider. A feature can become permanent in a non-LTS release and be widely adopted later.

| Java | GA | Selected changes and their status at that release |
|---|---|---|
| **8 · LTS** | Mar 2014 | Lambdas, method references, default methods, streams, Optional, java.time and CompletableFuture |
| 9 | Sep 2017 | Module system, JShell, List.of, Set.of, Map.of, private interface methods, Optional.stream |
| 10 | Mar 2018 | Local variable type inference with var, collection copyOf factories |
| **11 · LTS** | Sep 2018 | Standard HTTP Client, String.isBlank/strip/lines/repeat, Files.readString/writeString, var in lambda parameters |
| 12 | Mar 2019 | Switch expressions first preview, Collectors.teeing |
| 13 | Sep 2019 | Switch expressions second preview with yield, text blocks first preview |
| 14 | Mar 2020 | Switch expressions permanent, records and instanceof patterns first preview, text blocks second preview |
| 15 | Sep 2020 | Text blocks permanent, records and instanceof patterns second preview, sealed classes first preview |
| 16 | Mar 2021 | Records and instanceof patterns permanent, sealed classes second preview, Stream.toList |
| **17 · LTS** | Sep 2021 | Sealed classes permanent, pattern switch first preview, strong encapsulation of JDK internals |
| 18 | Mar 2022 | UTF-8 default charset for standard APIs with exceptions such as console I/O, pattern switch second preview |
| 19 | Sep 2022 | Virtual threads and record patterns first preview, pattern switch third preview, structured concurrency incubating |
| 20 | Mar 2023 | Virtual threads and record patterns second preview, pattern switch fourth preview, scoped values incubating |
| **21 · LTS** | Sep 2023 | Record patterns, pattern switch and virtual threads permanent, sequenced collections introduced, structured concurrency and scoped values in preview |

**The Java 17 interview trap.** Records, instanceof patterns, switch expressions and text blocks are all available without preview flags in 17. Only sealed classes among those related language features became permanent in 17 itself. A switch on type patterns still required preview support in 17. Its final Java 21 syntax differs from early previews.

### 3.2 Permanent, preview and incubating

- A **permanent** language feature or standard API can be used normally at its supported release level.
- A **preview** feature is tied to a particular release. To experiment with Java 21 preview features use a JDK 21 compiler with `--enable-preview --release 21` and enable preview when launching the JVM. Align test runners, IDEs and deployment flags. Do not assume the syntax or API survives unchanged.
- **Incubator** APIs are experimental and generally shipped in separate `jdk.incubator.*` modules. They have their own module activation requirements. Incubation and language preview are different mechanisms.

For Java 21, virtual threads and `Executors.newVirtualThreadPerTaskExecutor()` are permanent. `StructuredTaskScope`, scoped values and string templates are preview features in that release. None of this chapter's examples needs preview flags.

### 3.3 The Java 8 starting point

Java 8 introduced a useful combination of behavior as values, stream transformations and explicit time types. These remain useful on Java 21. Migration often changes how much code is needed around a stable business rule.

```java
// Illustrative Java 8 fragment. Customer has getId() and isActive().
List<String> ids = customers.stream()
    .filter(Customer::isActive)
    .map(Customer::getId)
    .collect(Collectors.toCollection(ArrayList::new));
```

If a caller appends another ID, the explicit ArrayList matters. Replacing the terminal operation with Java 16's `toList()` produces an unmodifiable list and would break that caller. Similarly, replacing `Arrays.asList` with `List.of` changes null handling and whether set is permitted. Check how clients use a value before shortening the code.

### 3.4 Java 10 and 11 inference

```java
// Illustrative Java 10+
var names = new ArrayList<String>();  // ArrayList<String>
var events = new ArrayList<>();       // ArrayList<Object>
var count = 0;                        // int
```

The initializer supplies the static type. Later uses cannot change it. An initializer of null alone has no suitable inferred type. A lambda or method reference alone needs a target functional interface. Fields, method return types and ordinary method parameters cannot use var. Local inference works in eligible local declarations, loop variables and resource declarations.

Java 11 permits `var` in implicitly typed lambda parameter lists, for example `(var left, var right) -> left.compareTo(right)` where a target Comparator supplies types. This lets you add parameter annotations while retaining inference. Use a consistent form across the parameter list. Mixing `var` with an untyped parameter is illegal.

### 3.5 Java 11 API choices

| API | Use | Migration detail |
|---|---|---|
| `String.strip()` | Trim surrounding Java whitespace | Uses Character.isWhitespace. Java 8 trim removes characters with values at most U+0020. They differ for an em space. |
| `String.isBlank()` | Check empty or entirely whitespace | A null reference still needs an explicit policy. |
| `String.lines()` | Traverse lines in memory | A final line terminator adds no extra empty line. |
| `Files.readString(path)` | Read a small UTF-8 file | Loads the whole file. For large data, own and close a Files.lines stream. |
| `HttpClient` | Reusable HTTP/1.1 or HTTP/2 client | send blocks, sendAsync returns a CompletableFuture. Check HTTP status and bound timeouts. |

A completed HTTP request can still return 429 or 503. Decide how to handle the status separately from transport exceptions. Reuse a configured client across requests. Apply connection and request deadlines and a retry policy aware of the operation's idempotency.

## 4. Internal mechanics

### 4.1 Source, class files and linkage

```text
Pricing.java
    │  javac on JDK 21 with --release 8
    ▼
Pricing.class     major version 52, uses Java 8 platform signatures
    │
    ├── Java 8 runtime   still needs compatible dependency classes
    └── Java 21 runtime  still needs integration and behavior tests
```

| Target release | 8 | 9 | 10 | 11 | 14 | 15 | 16 | 17 | 21 |
|---|---|---|---|---|---|---|---|---|---|
| Class-file major | 52 | 53 | 54 | 55 | 58 | 59 | 60 | 61 | 65 |

`--release` constrains language rules, generated class-file level and the documented platform API available for the target. With only `-source 8 -target 8` on a newer JDK, a call to `String.isBlank()` can compile against the newer library while producing version 52 bytecode. A Java 8 JVM knows the String class but cannot resolve that method. The result can be NoSuchMethodError when the call is reached.

An UnsupportedClassVersionError points to a class-file format mismatch. NoSuchMethodError points to a missing compatible method at linkage. The latter can also mean a different dependency version won at runtime. Inspect the class named in the exception, including transitive dependencies. A correct application class version cannot compensate for a newer driver.

Preview-dependent class files in modern releases use minor version 65535 and require the matching Java release with preview enabled. A later JVM with preview enabled is not a general-purpose runner for older preview bytecode.

### 4.2 Java 9 modules and reflective access

A named module describes which modules it reads and which packages others can use. Here are illustrative descriptors for two modules.

```java
// billing.core/module-info.java
module billing.core {
    exports billing.api;
    opens billing.dto to billing.mapper;
}
```

```java
// billing.mapper/module-info.java
module billing.mapper {
    requires billing.core;
}
```

- `requires` establishes readability. The mapper reads core.
- `exports` makes public types in billing.api accessible to modules that read core, subject to ordinary Java access rules.
- `opens` here allows deep reflection on billing.dto by the named mapper. This does not make the package generally available for source imports.
- The ordinary class path still works through unnamed modules. Migrating an application to JDK 21 does not require modularizing it first.

Java 17 strongly encapsulates JDK internals. A framework that calls setAccessible on a non-open JDK package may encounter InaccessibleObjectException. Inspect the message for the source module, package and requesting module. Upgrade the library or use supported public APIs. For a temporary exception, open only the required package to the intended module and record how to remove that exception. An old blanket illegal-access flag is no durable fix.

### 4.3 Switch expressions and text blocks

```java
// Illustrative Java 14+, with enum Tier { FREE, PRO, ENTERPRISE }
int quota = switch (tier) {
    case FREE -> 10;
    case PRO -> 100;
    case ENTERPRISE -> {
        int negotiated = contract.limit();
        yield Math.max(100, negotiated);
    }
};
```

An expression must be exhaustive. Arrow rules avoid fall-through. A block uses yield to provide the value of the enclosing switch expression. With a closed enum, listing all constants without a default lets recompilation reveal an unhandled new constant. An old compiled consumer can still encounter an unexpected new value at runtime, so coordinate releases.

```java
// Illustrative Java 15+
String query = """
        SELECT id, amount
        FROM payment
        WHERE tenant_id = ?
        """;
```

A text block is an ordinary String. The compiler normalizes line endings, removes incidental indentation and processes escape sequences. The closing delimiter above leaves a trailing newline. Moving it directly after the question mark removes that newline. Compare exact strings in tests when a newline affects a signature or fixture. The question mark still needs a bound JDBC parameter. A text block provides no SQL escaping.

### 4.4 Records, sealed types and pattern matching

A record names a fixed set of components. The compiler supplies private final component fields, public accessors such as `id()`, a canonical constructor unless supplied, and value-based equals, hashCode and toString implementations unless overridden. A record class is final and can implement interfaces. It cannot declare additional instance fields.

```java
// Illustrative Java 16+
record Shipment(String id, List<String> labels) {
    Shipment {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id");
        labels = List.copyOf(labels);
    }
}
```

A compact constructor can normalize its parameters before implicit component assignment. A final reference alone would allow subsequent list changes. Here a shallow list snapshot suffices because strings are immutable. An array component needs additional care. Default equality for an array component compares array references, and returning the stored array exposes mutable state.

A sealed type restricts its direct subtypes. Each permitted direct subtype must continue the restriction, end it as final, or explicitly reopen extension as non-sealed where applicable. Records are implicitly final. In a named module permitted subtypes belong to that module. In an unnamed module they must be in the same package.

Java 16's `if (value instanceof String s && !s.isBlank())` permits s on the right because that path requires a successful match. With `||`, the right side can run after failure, so s would be unavailable there. Java 21 record patterns additionally extract component values. Pattern switch checks case dominance and exhaustiveness. Place a narrower or guarded case before an unguarded case covering it.

### 4.5 Sequenced collections and virtual threads

**Java 25 interview note.** The monitor-pinning behavior described below changed in Java 24. See [the updated answer and migration checklist](#java-25-lts-addendum).

Java 21 adds SequencedCollection, SequencedSet and SequencedMap. These express a defined encounter order with first, last and reverse-view operations. A LinkedHashMap can satisfy a SequencedMap parameter. A plain HashMap cannot. The reverse view reflects backing changes, and supported writes through the view can affect the original. An empty List.getFirst throws NoSuchElementException, while an empty SequencedMap.firstEntry returns null.

A virtual thread is a Java Thread scheduled by the JDK on carrier platform threads. During many blocking operations such as supported socket waits, a virtual thread can unmount so the carrier runs other work. When the wait completes, the virtual thread can resume on another carrier.

```text
Conceptual scheduling, two tasks sharing a carrier over time

carrier        [A runs] [B runs while A waits] [A resumes]
task A         running  ─── waiting for I/O ── running
```

This can increase throughput when many independent tasks spend most of their time waiting. It does not add CPU cores or database connections. In Java 21, blocking inside a synchronized region or during certain native or foreign calls can pin a virtual thread to its carrier. Investigate long or frequent pinned waits with JFR's `jdk.VirtualThreadPinned` event. Avoid treating every short synchronized block as a performance defect. This description is specific to Java 21.

## 5. Implementation

Save each named Java block as an independent file in the same directory. The commands in section 10 compile them using JDK 21. The first two examples deliberately target older releases.

### 5.1 Java 8 baseline — LegacyIds.java

A legacy contract removes surrounding ASCII control characters and spaces using trim, ignores empty results and preserves encounter order. Null elements are invalid.

```java
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

public class LegacyIds {
    static List<String> clean(List<String> input) {
        return input.stream().map(String::trim)
                .filter(s -> !s.isEmpty()).collect(Collectors.toList());
    }

    public static void main(String[] args) {
        List<String> result = clean(Arrays.asList(" A ", "", " B"));
        if (!result.equals(Arrays.asList("A", "B"))) throw new AssertionError();
        if (clean(Arrays.asList("\u2003")).isEmpty()) throw new AssertionError();
        System.out.println(result);
    }
}
```

Expected output is `[A, B]`. The second check establishes a less obvious behavior. The em space U+2003 survives trim. That fact matters if IDs are used for equality, caching or deduplication.

### 5.2 Java 11 migration — PartnerIds.java

The updated contract deliberately treats Java whitespace as insignificant at both ends and accepts a multiline input. Preserve internal spaces and repeated IDs.

```java
import java.util.List;
import java.util.stream.Collectors;

public class PartnerIds {
    static List<String> parse(String body) {
        return body.lines().map(String::strip).filter(s -> !s.isBlank())
                .collect(Collectors.toList());
    }

    public static void main(String[] args) {
        var ids = parse("\u2003A\u2003\r\n\n B B \nA\n");
        if (!ids.equals(List.of("A", "B B", "A"))) throw new AssertionError();
        if (!parse("\u2003\n").isEmpty()) throw new AssertionError();
        System.out.println(ids);
    }
}
```

Expected output is `[A, B B, A]`. For the same em-space-only field, the Java 8 example kept a value and this method drops it. Running the old bytecode on JDK 21 would not itself rewrite trim to strip. The change enters through the new code. Before rolling it out, compare old and new normalized IDs on representative fixtures and investigate collisions.

### 5.3 Java 21 service example — PaymentDecision.java

A gateway adapter reports an approval, a decline or an uncertain result. An uncertain result needs reconciliation before another charge. The adapter rejects null. Keep provider I/O separate from this pure decision function.

```java
public class PaymentDecision {
    sealed interface Result permits Approved, Declined, Unknown {}
    record Approved(String reference) implements Result {
        Approved {
            if (reference == null || reference.isBlank())
                throw new IllegalArgumentException("reference");
        }
    }
    record Declined(boolean retryAllowed) implements Result {}
    record Unknown() implements Result {}
    enum Action { COMPLETE, REVIEW_RETRY, STOP, RECONCILE }

    static Action decide(Result result) {
        return switch (result) {
            case null -> throw new IllegalArgumentException("result");
            case Approved a -> Action.COMPLETE;
            case Declined(boolean allowed) when allowed -> Action.REVIEW_RETRY;
            case Declined d -> Action.STOP;
            case Unknown u -> Action.RECONCILE;
        };
    }

    public static void main(String[] args) {
        if (decide(new Approved("p1")) != Action.COMPLETE ||
            decide(new Declined(true)) != Action.REVIEW_RETRY ||
            decide(new Declined(false)) != Action.STOP ||
            decide(new Unknown()) != Action.RECONCILE)
            throw new AssertionError();
        try {
            decide(null);
            throw new AssertionError("null accepted");
        } catch (IllegalArgumentException expected) {
            if (!"result".equals(expected.getMessage())) throw expected;
        }
        System.out.println(decide(new Unknown()));
    }
}
```

Expected output is `RECONCILE`. The guarded record pattern unpacks the boolean. The following type pattern handles remaining declines. Reversing those cases makes the guarded case unreachable. The explicit null case chooses the public failure contract. Without it, a null selector would ordinarily throw NullPointerException even with a default branch.

On Java 17 the sealed hierarchy and records are permanent. Implement the dispatch with instanceof patterns and an explicit final failure branch if preview is forbidden. A Java 8 equivalent could use an interface with final implementations and a visitor. When the set of payment states is controlled, the Java 21 exhaustive switch makes an added subtype visible at compile time. A public third-party plugin API may instead need open extension.

Mapping an unknown provider response to a safe domain outcome still needs an explicit decoder policy. Exhaustiveness inside Java cannot ensure a remote provider only sends known status codes.

## 6. Alternatives and trade-offs

| Decision | Good fit | Cost or constraint |
|---|---|---|
| Keep a Java 8 library target | Older consumers still need it | Newer APIs must remain outside the artifact |
| Upgrade runtime before source | Isolate runtime and dependency defects | Requires compatibility testing of the old build |
| Introduce named modules | Stable package boundaries and explicit dependencies | Split packages, reflection and tooling need review |
| Use a record for a DTO | Value semantics and a stable component list | Accessor names, generated toString and equality become visible contracts |
| Use a sealed hierarchy | A closed set of outcomes owned by one team | New variants require coordinated consumer changes |
| Use var | The initializer makes the type obvious | Inferred concrete types and weak diamond inference can surprise reviewers |
| Use a virtual thread per task | Many independent blocking operations | Admission, resource limits, deadlines and cancellation remain necessary |

An ordinary class remains useful for mutable lifecycle state, proxy requirements or identity independent of its fields. Avoid converting a persistence entity into a record solely to reduce boilerplate. Verify the actual framework's construction and proxy requirements first.

## 7. Production migration

### A staged Java 8 to 21 rollout

1. **Inventory the real runtimes.** Compare developer, CI, test runner, container and production JDKs. Record the compiler release target, runtime distribution, JVM arguments, agents, drivers and dependency versions. If Maven is used, check `mvn --version` as well as `java -version`.
2. **Build a behavioral baseline.** Save contract fixtures for identifiers, decimal amounts, JSON field names, timestamps, encoding, error responses and retry behavior. Capture representative latency, throughput, memory and failure rates.
3. **Find compatibility blockers.** Run `jdeps --jdk-internals app.jar` and `jdeprscan --release 21 app.jar` on an appropriate artifact with its dependencies available. Static analysis can miss reflective calls, generated bytecode and nested dependencies. Exercise startup and real integration paths.
4. **Update build and runtime dependencies.** Old instrumentation, test libraries and bytecode readers can reject version 65. JDK 11 removed bundled Java EE modules such as JAXB. Add compatible dependencies where needed and distinguish a missing library from a namespace migration.
5. **Change one boundary at a time.** Where supported, run the previous application build on the new JVM first. Keep the source target stable while resolving runtime problems. Then raise the target and introduce language changes in reviewable steps. A Spring Boot 3.x migration requires at least Java 17 and may also involve Jakarta package changes. Test that framework migration separately where practical.
6. **Canary and rollback.** Compare equivalent traffic for error rate, tail latency, GC pauses, heap retention, CPU and database waits. Preserve the old image and a backward-compatible data path. If the new build emits incompatible messages or changes persisted identifiers, rolling back the JVM alone cannot restore compatibility.

### Common evidence and next steps

| Symptom | First inspection |
|---|---|
| Class version 65, runtime accepts up to 61 | Identify the Java 21 artifact loaded on Java 17. Align deployment or rebuild for a supported target. |
| NoSuchMethodError | Compare the caller's compiled signature with the actually loaded dependency and JDK. |
| InaccessibleObjectException | Identify the package and requesting module. Check for a compatible library release. |
| Non-ASCII files decode differently | Check the previous default charset and declare the actual file encoding explicitly. |
| More active requests but flat throughput | Examine CPU, carrier pinning, database pool waits, downstream quotas and queue age. |

## 8. Interview questions and answers

### 1. How would you summarize Java 8 to 21 without listing every feature?

Java 8 established functional collection processing and modern time APIs. Java 9 introduced module boundaries. Later releases improved local inference, HTTP support and data modeling. By Java 17 the language had records and sealed types. Java 21 combined them with permanent pattern switch and record patterns, plus virtual threads for high-concurrency blocking workloads. I would connect each change to a concrete maintenance or operational problem.

### 2. Can I build with JDK 21 and still support Java 8?

Yes, if the source and required APIs fit the Java 8 release target. Use --release 8, verify all dependencies and test on Java 8 itself. The compiler cannot translate a Java 21 pattern switch into Java 8 source or supply missing third-party dependencies.

### 3. Is Java 17 required as an intermediate production deployment?

There is no general language requirement to deploy each LTS version in sequence. Framework support, build plugins and operational constraints determine whether an intermediate step reduces risk. A useful intermediate checkpoint can be a test environment. Describe it as such rather than claiming production experience.

### 4. Does var introduce dynamic typing?

No. The compiler determines a fixed static type from the initializer. An inferred ArrayList may expose implementation-specific methods that a declared List would hide. An empty diamond with no target type can infer Object. Prefer explicit types when they communicate an important abstraction.

### 5. Why can an exported package still fail during reflection?

An export supports ordinary access to public types. Deep reflection on non-public members is a separate capability. A qualified opens directive can grant it to a particular module. It is also important to check whether the framework actually needs private access.

### 6. Is a record automatically safe as a map key?

Only if its equality and hash stay stable. A mutable component can change the generated hash code after insertion. Snapshot mutable collections and check whether their elements are stable. Arrays require deliberate equality and defensive access decisions.

### 7. How do sealed types and enums differ?

An enum declares a fixed set of instances. A sealed hierarchy restricts direct implementation types, each of which can have many instances with different payloads. An approval reference and a decline reason fit distinct record variants. An action such as STOP can simply be an enum constant.

### 8. What is the difference between a switch expression and pattern switch?

An expression produces a value and must cover all required inputs. Pattern switch determines which cases match using type or record patterns, optionally with guards. A Java 14 switch expression over enum constants already produces a value. Permanent pattern matching in switch came later in Java 21.

### 9. Why use virtual threads if I already have CompletableFuture?

A virtual thread lets a blocking task retain straightforward control flow and a thread stack. CompletableFuture describes completion and composition, useful when APIs already return asynchronous results. Either design needs bounded downstream demand and failure handling. Compare integration complexity and measured resource use.

### 10. Does LTS mean every feature in that JDK is permanent?

No. LTS concerns the support lifecycle. Preview status concerns feature maturity in a specific release. Java 21 is an LTS release containing permanent virtual threads and preview structured concurrency. Review feature status independently of the support label.

## 9. Production scenarios

### 1. Tests pass locally but a Java 17 container rejects the new build

**Assumption.** CI switched to JDK 21 without setting a release target. Inspect the first failing class with javap and confirm the actual container JVM. If the service must stay on 17, configure release 17, remove incompatible code and check transitive artifacts. If 21 is approved, update the image and canary the complete service. Preserve a working artifact-image pair for rollback.

### 2. A mapper breaks after moving to a newer JDK

**Assumption.** The stack trace reports blocked access to a private field. Distinguish a field in an application module from a JDK internal. For application DTOs, prefer supported constructors or accessors, then a qualified opens if needed. For JDK internals, upgrade the mapper. Compare serialized and deserialized fixtures before declaring success.

### 3. A record conversion exposes customer data in logs

**Assumption.** A former class had a redacted toString and the new record carries contact details. Stop logging the whole object. Log approved fields and review generated string representations, diagnostic contexts and error paths. Add a test for the redaction contract and review existing logs through the organization's incident process.

### 4. Virtual threads increase database timeouts

**Assumption.** The old platform thread pool had accidentally limited concurrent queries. Measure active connections and waiting requests. Apply explicit admission control, connection acquisition deadlines and query timeouts. Preserve headroom for other traffic. Compare with the previous configuration and roll back if the change worsens tail latency.

## 10. Solved problems

### Problem 1 — Freeze a Java 17 booking snapshot

**Requirement.** Preserve a booking ID and the names of its passengers in encounter order. A later edit to the caller's list must not change the booking. Reject blank IDs and names. Repeated names are allowed. Render a stable two-line summary with a final newline.

**Approach.** Normalize the ID and take a snapshot inside a compact constructor. Use immutable String elements. The text block makes the output contract visible. All features used here are permanent by Java 17.

**Complete program — BookingSnapshot.java**

```java
import java.util.ArrayList;
import java.util.List;

public record BookingSnapshot(String id, List<String> passengers) {
    public BookingSnapshot {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id");
        id = id.strip();
        passengers = List.copyOf(passengers);
        if (passengers.isEmpty() || passengers.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("passengers");
    }

    String summary() {
        return """
                booking=%s
                count=%d
                """.formatted(id, passengers.size());
    }

    public static void main(String[] args) {
        var names = new ArrayList<>(List.of("Lee", "Lee"));
        var booking = new BookingSnapshot(" B1 ", names);
        names.clear();
        if (!booking.summary().equals("booking=B1\ncount=2\n"))
            throw new AssertionError(booking.summary());
        try {
            booking.passengers().clear();
            throw new AssertionError("mutable snapshot");
        } catch (UnsupportedOperationException expected) {
            // The accessor exposes the unmodifiable snapshot.
        }
        try {
            new BookingSnapshot("B2", List.of(" "));
            throw new AssertionError("blank accepted");
        } catch (IllegalArgumentException expected) {
            if (!"passengers".equals(expected.getMessage())) throw expected;
        }
        System.out.print(booking.summary());
    }
}
```

**Walkthrough.** The compact constructor reassigns the parameters before the implicit field writes. Clearing the source list leaves two passengers. The exact-string test checks both the removed indentation and the final newline.

**Edge cases and cost.** List.copyOf rejects a null list or null elements with NullPointerException. Other invalid inputs here raise IllegalArgumentException. If the service requires a uniform validation exception, translate at the input boundary. With bounded name lengths, construction takes O(n) time and up to O(n) snapshot space. A list of mutable Passenger objects would require deeper copying.

### Problem 2 — Keep the most recently received unique notifications

**Requirement.** Keep at most k unique notification IDs in receipt order. Receiving an existing ID moves it to the newest position. Return newest first. For `A, B, A, C` and capacity 2, the result must be `[C, A]`.

**Approach.** A regular insertion-order put on an existing key does not move it. Java 21's SequencedMap.putLast makes the update explicit. Evict the first entry after overflow and copy the reverse key view for a stable result.

**Complete program — RecentIds.java**

```java
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

public class RecentIds {
    static List<String> latest(Iterable<String> input, int k) {
        if (k < 0) throw new IllegalArgumentException("capacity");
        SequencedMap<String, Boolean> ids = new LinkedHashMap<>();
        for (String id : input) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("id");
            ids.putLast(id, Boolean.TRUE);
            if (ids.size() > k) ids.pollFirstEntry();
        }
        return List.copyOf(ids.reversed().sequencedKeySet());
    }

    public static void main(String[] args) {
        var input = List.of("A", "B", "A", "C");
        var result = latest(input, 2);
        if (!result.equals(List.of("C", "A")) ||
            !latest(input, 0).isEmpty() ||
            !latest(List.of(), 3).isEmpty() ||
            !latest(input, 5).equals(List.of("C", "A", "B")))
            throw new AssertionError();
        try {
            latest(input, -1);
            throw new AssertionError("negative capacity");
        } catch (IllegalArgumentException expected) {
            if (!"capacity".equals(expected.getMessage())) throw expected;
        }
        System.out.println(result);
    }
}
```

**Walkthrough.** Oldest-first state progresses through [A], [A, B], [B, A] and [B, A, C]. Evict B and reverse the remaining entries. Returning the backed view directly would expose later changes if this index were retained.

**Edge cases and cost.** Capacity zero still validates each input and retains none. For n inputs and bounded ID sizes, expected processing time is O(n) under good hashing. Retained and output space each scale with at most min(n, k) IDs plus constant overhead. A Java 8 alternative removes and reinserts a repeated key, evicts through the entry iterator and reverses a copied key list.

### Problem 3 — Bound concurrent provider calls on Java 21

**Requirement.** A small, already bounded input batch needs one blocking lookup per ID. Admit at most two provider calls at once. Return values in input order even when completion order differs. Surface task failures to the caller.

**Approach.** Give each task a virtual thread. Protect the scarce provider capacity with a semaphore, releasing the permit in finally. Collect futures in submission order. Use a simulated wait and track the peak to check the upper bound without asserting a particular schedule.

**Complete program — ProviderBatch.java**

```java
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public class ProviderBatch {
    static List<String> fetch(List<String> ids, int limit, AtomicInteger peak)
            throws InterruptedException, ExecutionException {
        if (limit <= 0) throw new IllegalArgumentException("limit");
        var permits = new Semaphore(limit);
        var active = new AtomicInteger();
        var tasks = new ArrayList<Future<String>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String id : ids) {
                tasks.add(executor.submit(() -> {
                    if (!Thread.currentThread().isVirtual()) throw new AssertionError();
                    permits.acquire();
                    try {
                        int running = active.incrementAndGet();
                        peak.accumulateAndGet(running, Math::max);
                        if (id.isBlank()) throw new IllegalArgumentException("id");
                        Thread.sleep(id.equals("A") ? 15 : 2);
                        return "ok-" + id;
                    } finally {
                        active.decrementAndGet();
                        permits.release();
                    }
                }));
            }
            var result = new ArrayList<String>();
            try {
                for (var task : tasks) result.add(task.get());
                return List.copyOf(result);
            } catch (InterruptedException | ExecutionException ex) {
                for (var task : tasks) task.cancel(true);
                throw ex;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var peak = new AtomicInteger();
        var result = fetch(List.of("A", "B", "C"), 2, peak);
        if (!result.equals(List.of("ok-A", "ok-B", "ok-C")) ||
                peak.get() < 1 || peak.get() > 2) throw new AssertionError();
        if (!fetch(List.of(), 1, new AtomicInteger()).isEmpty())
            throw new AssertionError();
        try {
            fetch(List.of("", "B"), 1, new AtomicInteger());
            throw new AssertionError("missing failure");
        } catch (ExecutionException ex) {
            if (!(ex.getCause() instanceof IllegalArgumentException)) throw ex;
        }
        System.out.println(result);
    }
}
```

**Walkthrough.** The executor can create three virtual threads. At most two can hold permits. A task interrupted before acquire succeeds never enters the release block. Once admitted, even a blank ID or interrupted sleep releases the permit. The first Future is read first, so the result begins with ok-A regardless of which call finishes first.

**Failure boundaries.** Waiting in submission order can delay discovery of a later failure. Cancellation requests interruption and cannot undo a completed provider call. Executor close waits for termination, so a real operation that ignores interruption and lacks a timeout could stall the batch. Configure client deadlines and bound the number of submitted tasks. The semaphore here belongs to one invocation. A process-wide quota requires a shared limiter, and a quota spanning replicas requires coordination or allocated per-replica budgets.

**Complexity.** Submission and result collection perform O(n) work, excluding provider execution, scheduling and waiting. Futures, tasks and results take O(n) space. The concurrency cap bounds active provider work only. The sleep durations are test fixtures, not a benchmark.

### Compile and run

Use JDK 21 in the folder containing the six files. The older release targets below constrain compilation. All six java commands use whichever runtime is selected in the shell.

```powershell
javac --release 8 -Xlint:all,-options -Werror LegacyIds.java
javac --release 11 -Xlint:all -Werror PartnerIds.java
javac --release 17 -Xlint:all -Werror BookingSnapshot.java
javac --release 21 -Xlint:all -Werror PaymentDecision.java RecentIds.java ProviderBatch.java
java LegacyIds
java PartnerIds
java PaymentDecision
java BookingSnapshot
java RecentIds
java ProviderBatch
javap -verbose LegacyIds | Select-String 'major version'
javap -verbose PaymentDecision | Select-String 'major version'
```

Expected program output, followed by the two inspected class-file versions

```text
[A, B]
[A, B B, A]
RECONCILE
booking=B1
count=2
[C, A]
[ok-A, ok-B, ok-C]
major version: 52
major version: 65
```

## 11. Quick revision

| Cue | Interview response |
|---|---|
| 8 → 9 | Functional baseline followed by modules and collection factories |
| 10 vs 11 | Local var in 10, lambda parameter var and standard HTTP Client in 11 |
| 14 → 17 | Switch expressions 14, text blocks 15, records and instanceof patterns 16, sealed classes 17 |
| 21 permanent | Record patterns, pattern switch, sequenced collections, virtual threads |
| 21 preview | Structured concurrency, scoped values and string templates |
| 52 / 55 / 61 / 65 | Java 8 / 11 / 17 / 21 class-file major versions |
| exports vs opens | Ordinary public access vs deep reflective access |
| Record safety | Final references, inspect component mutability and logging |
| High concurrency | Limit the scarce service or resource, measure waiting and pinning |

**A concise migration answer**

“I would inventory the actual build and deployment versions and establish tests for externally visible behavior. I would check dependencies and agents on the new JVM before changing source features. For shared artifacts I would enforce the oldest supported release and run compatibility tests there. Once the runtime is stable, I would introduce targeted changes such as sealed payment outcomes, and evaluate virtual threads separately against measured database and downstream limits.”

## 12. References

- Oracle's [Java SE support roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html) identifies LTS releases and support periods. [Java language changes by release](https://docs.oracle.com/en/java/javase/21/language/java-language-changes-release.html) distinguishes preview rounds and permanent language features.
- [JDK 21 migration guide](https://docs.oracle.com/en/java/javase/21/migrate/migrating-jdk-8-later-jdk-releases.html) covers older applications and encapsulation. The [javac manual](https://docs.oracle.com/en/java/javase/21/docs/specs/man/javac.html) explains release targeting. [JVM Specification §4.1](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.1) lists class-file versions and preview rules.
- The [Java 21 preview API list](https://docs.oracle.com/en/java/javase/21/docs/api/preview-list.html) identifies preview APIs. The [virtual threads guide](https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html) explains scheduling, pinning and diagnostics.
- [SequencedCollection](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SequencedCollection.html) and [SequencedMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SequencedMap.html) describe encounter order and backed views.
- Further reading includes the [Java 11 String API](https://docs.oracle.com/en/java/javase/11/docs/api/java.base/java/lang/String.html), [Java 11 HTTP Client](https://docs.oracle.com/en/java/javase/11/docs/api/java.net.http/java/net/http/HttpClient.html) and [JLS §7.7 on modules](https://docs.oracle.com/javase/specs/jls/se21/html/jls-7.html#jls-7.7).

## Java 25 LTS addendum

### Extend the release timeline through Java 25

Java 25 reached general availability in September 2025 and is the handbook's LTS baseline. Keep the Java 8–21 timeline above for interviews about older applications. Add the following milestones to §3.1.

| Release | GA | Permanent or operational changes | Preview status worth remembering |
|---|---|---|---|
| 22 | Mar 2024 | Unnamed variables and patterns, Foreign Function and Memory API, multi-file source launch | First gatherers and constructor prologue previews, last string templates preview |
| 23 | Sep 2024 | String templates withdrawn, Markdown documentation comments supported | Module imports and primitive patterns first preview, gatherers second preview |
| 24 | Mar 2025 | Stream gatherers and Class-File API finalized, virtual thread monitor pinning addressed | Compact object headers experimental, flexible constructors third preview |
| **25 · LTS** | **Sep 2025** | Compact source files, instance main methods, module imports, flexible constructor bodies and scoped values finalized. Compact object headers become a product option. | Structured concurrency fifth preview, primitive patterns third preview, stable values preview |

### Revise the Java 21 virtual-thread answer

**Java 21** · A virtual thread blocked inside synchronized can remain pinned to its carrier. **Java 24 and 25** · JEP 491 allows virtual threads to unmount in the ordinary monitor-related cases. Replacing synchronized with ReentrantLock solely to fix that old pinning behavior is usually unnecessary on 25. Native or foreign calls can still pin. A thread waiting for I/O while holding a lock can still keep other application threads out of the critical section.

**Example.** Suppose 200 requests synchronize on one shared client while calling a remote provider. Java 25 may free carriers during the wait, yet only one caller at a time can own that lock. Review which state actually needs protection, move independent I/O outside the critical section where safe and bound downstream concurrency. The ProviderBatch example above still needs its semaphore.

### Java 21 to 25 migration checklist

1. Confirm the runtime, compiler, test JVM and container image. Class-file majors for 22, 23, 24 and 25 are 66, 67, 68 and 69. Java 21 accepts up to 65. Use `--release 21` for an artifact that must still run there.
2. Check instrumentation, class-file readers and annotation processing. From JDK 23, configure annotation processing explicitly when the build depends on generated code. Run a clean build so stale generated classes cannot hide a failure.
3. Inventory preview dependencies. Remove old string templates. Revisit preview structured concurrency code against the selected release. A stable virtual-thread executor needs no preview flag. Use the [A04 scoped-value example](A04-generics-and-type-system.md#java-25-lts-addendum) for typed, bounded context.
4. Verify framework compatibility for the actual patch version. For example, [Spring Boot 3.5 system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) include Java 25. Do not extrapolate that support to every 3.x release.
5. Run contract tests on both runtimes and compare latency, allocation, carrier utilization and database waits under equivalent load. Keep the previous artifact and runtime together for rollback.

**Interview check.** Which three claims would you correct in an old Java 21 answer? String templates did not become permanent. Scoped values are now permanent while structured concurrency remains preview in 25. Ordinary synchronized blocking no longer causes the Java 21 monitor-pinning behavior.

Primary references include the [Oracle LTS roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html), [language history](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html), [Java 25 preview APIs](https://docs.oracle.com/en/java/javase/25/docs/api/preview-list.html), [virtual threads](https://docs.oracle.com/en/java/javase/25/core/virtual-threads.html), [class-file versions](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.1) and the JDK migration notes for [22](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-22.html), [23](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-23.html), [24](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html) and [25](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-25.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Next · A08](A08-reflection-annotations-and-io.md)

[Previous · A06 — Functional Java and Streams](A06-functional-java-and-streams.md) · [Volume A progress](../../PROGRESS.md)

**A07 generated.** Next is **A08 — Reflection, annotations and I/O** (P1), the final chapter of Volume A. Use `NEXT` to generate it or `READ AND NEXT` to confirm A07 as read and generate A08.

**Verification.** All six programs extracted from this chapter compiled with javac 21.0.5 for the release targets shown and passed their checks on Java 21 without preview flags. Inspection with javap confirmed class-file major versions 52, 55, 61 and 65. Native Java 8, 11 and 17 execution was not tested. The module descriptors are illustrative. ProviderBatch uses simulated waiting, with no external provider or performance benchmark.
