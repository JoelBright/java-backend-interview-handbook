# A08 — Reflection, annotations and I/O

## 1. Metadata and learning objectives

**Volume A · Core Java and language foundations · P1 · Java 25 LTS**

- **Background** · A02 on object contracts, A03 on exceptions, A04 on generic types and A06 on stream lifetimes are useful. The relevant rules are explained here.
- **Audience** · Senior backend developers, technical leads and architects designing service boundaries.
- **Environment** · JDK 25, standard library only. Five standalone programs use permanent features. No framework configuration, external service or preview flags are needed.

After reading, you should be able to diagnose a missing annotation, explain where a proxy intercepts a call, review a deserialization boundary, process a file with explicit resource limits, and defend the representation of a settlement amount and its effective time.

[Fundamentals](#3-fundamentals) · [Mechanics](#4-internal-mechanics) · [Examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A settlement partner sends a file with the following row.

```text
pay-17|10.50|2025-11-02T01:30|America/New_York
```

The amount looks precise. The timestamp looks complete. Yet New York clocks passed through 01:30 twice that day. A service that silently chooses the earlier occurrence can put the transaction in the wrong reconciliation window. If an audit proxy also wraps the original validation error in an unfamiliar exception, an operator may retry a permanently invalid file.

This chapter follows the decisions a backend engineer needs to make at that boundary.

```text
Build time      annotation processor → generated code or diagnostics
Startup         inspect trusted handlers → validate metadata → register proxy
Request         bytes → decoded text → validated fields → amount + instant
Invocation      proxy → handler → target → result or original exception
Recovery        close input → classify failure → reject or retry safely
```

Reflection answers which operations a class exposes. Annotations describe intent. A proxy can intercept an invocation. The application still owns the decisions about valid input, precision, time and recovery. All business examples below are fictional.

## 3. Fundamentals

### 3.1 Reflection starts with a Class object

A Class object represents a loaded type. `Payment.class` names a type directly. `payment.getClass()` reports the actual runtime type, possibly a proxy. `Class.forName(name)` normally initializes the class as well as loading it. The overload accepting an initialization flag and a loader gives explicit control. Keep class selection inside a trusted registry.

| Question | API | Important distinction |
|---|---|---|
| Which public methods can callers see? | `getMethods()` | Includes inherited public methods |
| Which methods does this class declare? | `getDeclaredMethods()` | Includes non-public and possibly synthetic or bridge methods, excludes inherited methods |
| Which exact overload takes a primitive long? | `getDeclaredMethod("post", long.class)` | Long.class denotes a different parameter type |
| How do I create an instance? | `getDeclaredConstructor().newInstance()` | Requires a suitable accessible constructor |
| What is the erased field type? | `Field.getType()` | A List of payments reports List |
| What generic type was declared? | `Field.getGenericType()` | May reveal List of Payment in metadata. It cannot validate the current elements. |

Reflection lookup does not run Java source overload resolution on arbitrary runtime arguments. Resolve the declared signature first. Invocation can then apply supported conversions such as unboxing and widening. A narrowing conversion can fail. The order of methods returned by reflection is unspecified. A router that depends on the first matching method can change behavior after recompilation.

A class's binary name and defining class loader together distinguish runtime types. Two plugins can load different copies of the same interface. If a cast fails with seemingly identical names, inspect both class loaders and check whether the plugins share the contract through a common parent.

### 3.2 Annotation lifetime and placement

An annotation is metadata. It gains behavior only when a compiler, processor, framework or application reads it and acts.

| Retention | Where it is available | Example use |
|---|---|---|
| SOURCE | During source compilation | A processor validates a naming rule |
| CLASS | Stored in the class file, normally invisible to core reflection | A bytecode tool reads tooling metadata |
| RUNTIME | Retained for reflective lookup | A request interceptor reads an operation name |

CLASS is the default when Retention is omitted. Target controls legal placement. METHOD marks a method declaration. PARAMETER marks a parameter declaration. TYPE_USE can mark a type inside another type, as in `List<@ValidId String>`. For type-use metadata inspect the annotated type, for example `Field.getAnnotatedType()`. For record-specific metadata consider RECORD_COMPONENT and inspect `Class.getRecordComponents()`.

`@Inherited` affects class annotation lookup along the superclass chain. It does not copy annotations from implemented interfaces onto classes or from overridden methods onto overriding methods. For repeated annotations use `getAnnotationsByType` when the caller wants the logical annotations rather than the container.

**Build-time decision.** Since JDK 23, javac no longer runs processors merely because a processor happens to be discoverable on the ordinary class path. Explicitly configure annotation processing. A build can name the processor and supply a processor path. `-proc:only` processes without compiling the application, `-proc:full` requests processing and compilation, and `-proc:none` disables processing.

```powershell
# Illustrative only. Requires a real processor JAR and application source.
javac --release 25 --processor-path tools/route-processor.jar -processor demo.RouteProcessor -s generated -d classes src/Routes.java
```

Processors execute code during the build. Pin trusted versions and test a clean build in CI. A developer machine with old generated files can mask a missing processor. Runtime annotation lookup in section 5 requires no annotation processor.

### 3.3 Files, streams and buffers

| Abstraction | Unit | Typical choice |
|---|---|---|
| InputStream / OutputStream | Bytes | Binary payloads, compression, checksums |
| Reader / Writer | Characters | Decode or encode text with an explicit charset |
| BufferedReader | Buffered characters and lines | Sequential parsing with line numbers |
| Path / Files | File-system locations and operations | Open, inspect, move and delete files |
| FileChannel / ByteBuffer | Transfers and explicit buffer state | Positional reads, binary formats, controlled buffering |
| Stream<String> from Files.lines | Lazy lines backed by an open resource | Pipeline transformations inside try-with-resources |

One read can return fewer bytes than requested. Use the returned count. For a fixed-length protocol, loop until the required length or report premature EOF. With a byte stream, −1 signals EOF. A channel can also return zero. A non-blocking socket needs a readiness strategy instead of a tight retry loop.

A character can span several UTF-8 bytes. Decoding every arbitrary byte chunk with a fresh String constructor can corrupt characters split across chunks. Use a Reader or a stateful decoder. For partner files specify the agreed charset even though newer JDKs normally default to UTF-8.

**Resource ownership.** Keep a file-backed stream inside try-with-resources. A terminal operation does not automatically close it. Files.lines can throw IOException while opening the file and UncheckedIOException later during traversal. Returning a lazy stream from inside a closed resource block leaves the consumer with an unusable source.

### 3.4 Money and decimal contracts

A BigDecimal is an unscaled integer and a scale. Its numerical value is the unscaled integer multiplied by ten to the power of negative scale. For `10.50`, the unscaled value is 1050 and the scale is 2.

| Expression | Result or implication |
|---|---|
| `new BigDecimal("0.1")` | Exact decimal input |
| `new BigDecimal(0.1)` | Exact representation of the already approximated binary double |
| `BigDecimal.valueOf(0.1)` | Uses the double's canonical decimal string. Earlier floating-point errors remain possible. |
| `new BigDecimal("2.0").equals(new BigDecimal("2.00"))` | False because scale participates in equality |
| `new BigDecimal("2.0").compareTo(new BigDecimal("2.00"))` | Zero because the numerical values match |
| `amount.setScale(2, RoundingMode.UNNECESSARY)` | Accepts exact rescaling, rejects loss of nonzero fractional digits |
| `amount.movePointRight(2).longValueExact()` | Rejects fractional minor units and long overflow |

BigDecimal is immutable. Keep the returned value of setScale. MathContext precision limits significant digits, whereas scale controls the decimal position. An exact divide such as one divided by three throws ArithmeticException without a rounding policy. Choose the policy and the point of rounding from the business contract. Rounding every line can differ from rounding one batch total.

Money needs a currency and an amount. Never add two currencies without an explicit conversion rule. A currency's metadata alone cannot supply a partner's cash increments, accounting precision or settlement rules. The examples below deliberately assume two decimal places for one currency.

### 3.5 Time is part of the data model

| Type | Meaning | Example |
|---|---|---|
| Instant | Point on the timeline | When the gateway accepted payment |
| LocalDate | Calendar day | A merchant's accounting date |
| LocalDateTime | Wall-clock reading without a zone | Appointment requested for 09:00 |
| OffsetDateTime | Local date and time with a fixed offset | Timestamp received with +05:30 |
| ZonedDateTime | Local fields, a zone and a resolved offset | Appointment under Europe/Paris rules |
| Duration / Period | Elapsed time / calendar amount | 24 elapsed hours / one local day |
| Clock | Injectable source of time and zone | Reproducible cutoff tests |

An offset identifies how to convert one local reading to an instant. A region ID supplies rules that can change with legislation. For historical events retain the resolved instant and any original zone or offset required for auditing. For future recurring appointments retain the local schedule and region, then decide how rule changes affect future occurrences.

Use `LocalDate.now(clock)` with a clock configured for the business zone. A server's default timezone may differ between a laptop and a container. For a day's events, compute the start of that date and the start of the following date in the relevant zone. Query a half-open interval. Adding 24 hours to the first boundary can be wrong on a clock-change day.

## 4. Internal mechanics

### 4.1 Discovery, access and invocation are separate steps

A successful getDeclaredMethod proves a member exists. Access checks can still fail when the caller invokes it. On Java 25 a named module can export a package for ordinary public access or open it for deep reflection.

```java
// Illustrative descriptor inside the owning module
module settlement.core {
    exports settlement.api;
    opens settlement.dto to settlement.mapper;
}
```

The mapper must also be able to locate the relevant types. A qualified opens allows the named mapper to reflect deeply on the DTO package. It does not turn every private field into a supported application API. Prefer public constructors and accessors. `trySetAccessible()` returns false when the requested suppression cannot be enabled under module rules. `setAccessible(true)` can throw InaccessibleObjectException.

Distinguish NoSuchMethodException during discovery, IllegalAccessException during access and InvocationTargetException when an invoked target throws. The last one wraps the original cause. When building an adapter, decide whether to propagate that cause or translate it into a documented domain exception.

### 4.2 What a JDK proxy actually intercepts

```text
caller → generated object implementing Gateway
       → InvocationHandler.invoke(proxy, interfaceMethod, args)
       → interfaceMethod.invoke(realGateway, args)
       → result or InvocationTargetException
       → handler returns result or throws the original cause
```

A JDK dynamic proxy implements interfaces. A real target is optional. An RPC client could build a request directly from the invocation instead. With delegation, invoking the same method on the proxy from its own handler can recurse indefinitely. Delegate to the target.

Calls to equals, hashCode and toString also reach the handler. A naïve `method.invoke(target, args)` for equals can make `proxy.equals(proxy)` false when the target uses identity equality. Choose a consistent policy. A default interface method can be invoked explicitly through `InvocationHandler.invokeDefault` when that behavior is desired.

A checked exception escaping the handler must be compatible with the interface's throws contract. Otherwise callers can see UndeclaredThrowableException. A call from the target to another method on itself normally bypasses the external proxy entirely. This explains many apparently missing interception events.

### 4.3 ByteBuffer state and file publication

```text
Allocate capacity 8       position 0   limit 8
Read 3 bytes into buffer  position 3   limit 8
flip for consumption      position 0   limit 3
Consume 2 bytes           position 2   limit 3
compact unread byte       position 1   limit 8
```

flip makes the written region readable. clear prepares to overwrite the whole buffer without erasing its bytes. compact preserves the unread suffix and makes room for more input. Calling clear instead of compact would lose the partial message in this example. A channel write can also be partial, so continue while the buffer has remaining data, respecting the channel's blocking mode.

For publishing a report, stage a temporary file in the intended directory, finish writing and close it, then request an atomic move if the file-system provider supports it. Handle AtomicMoveNotSupportedException according to the publication contract. With ATOMIC_MOVE, behavior when the target already exists is provider-dependent. Atomic visibility and durability across power loss are separate requirements. Test the real storage system.

### 4.4 Serialization is a trust boundary

Java object serialization can reconstruct an object graph and invoke class-specific deserialization behavior. A cast performed after readObject happens too late to protect against work already performed during reconstruction. serialVersionUID participates in class compatibility checks. It does not authenticate a sender or validate business invariants.

Prefer a constrained schema and explicit DTO validation for external data. Avoid accepting native serialized objects from untrusted senders. Where a legacy trusted integration cannot yet migrate, configure a narrowly scoped ObjectInputFilter before reading, restrict permitted types and impose depth, reference, array and input-size limits. Handle undecided filter outcomes deliberately. Filters are one layer and do not replace authentication or field validation.

A transient field is omitted by default serialization. It may need reconstruction, and custom serialization can still write it. Never treat transient alone as a confidentiality boundary.

## 5. Implementation

Save the five named Java blocks as separate files in one directory. All use the default package. The checks throw AssertionError on failure and are enabled without any special flags. Section 10 gives the complete run commands.

### 5.1 Minimal example — RouteLookup.java

A router should invoke only a method carrying the expected runtime annotation. The operation name here is chosen by the application. No caller controls the reflective method name.

```java
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

public class RouteLookup {
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface Route { String value(); }

    @Route("settle")
    public String accept(String id) { return "accepted " + id; }
    public String health() { return "up"; }

    public static void main(String[] args) throws ReflectiveOperationException {
        var type = RouteLookup.class;
        var method = type.getDeclaredMethod("accept", String.class);
        var route = method.getAnnotation(Route.class);
        if (route == null || !route.value().equals("settle"))
            throw new AssertionError("route missing");
        if (type.getMethod("health").isAnnotationPresent(Route.class))
            throw new AssertionError("unexpected route");
        var target = type.getDeclaredConstructor().newInstance();
        Object result = method.invoke(target, "P7");
        if (!"accepted P7".equals(result)) throw new AssertionError(result);
        System.out.println(route.value() + " -> " + result);
    }
}
```

Expected output is `settle -> accepted P7`. If retention were CLASS the method would still exist but getAnnotation would return null. For a real registry, scan trusted classes once at startup, validate signatures and fail startup on duplicate route names. Avoid caching per-request data with the metadata.

### 5.2 Enterprise example — GatewayProxy.java

Count attempts for audited methods and preserve a checked provider error. The example uses a local stub and an atomic counter. No payment is submitted.

```java
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

public class GatewayProxy {
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface Audited {}

    public interface Gateway {
        @Audited String status(String id) throws IOException;
    }

    static Gateway wrap(Gateway target, AtomicInteger attempts) {
        return (Gateway) Proxy.newProxyInstance(Gateway.class.getClassLoader(),
            new Class<?>[]{Gateway.class}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AuditedGateway";
                        default -> throw new AssertionError(method);
                    };
                }
                if (method.isAnnotationPresent(Audited.class))
                    attempts.incrementAndGet();
                try {
                    return method.invoke(target, args);
                } catch (InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
    }

    public static void main(String[] args) throws IOException {
        var attempts = new AtomicInteger();
        Gateway gateway = wrap(id -> {
            if (id.equals("offline")) throw new IOException("unavailable");
            return "settled";
        }, attempts);
        if (!gateway.equals(gateway) || !gateway.status("P7").equals("settled"))
            throw new AssertionError();
        try {
            gateway.status("offline");
            throw new AssertionError("failure swallowed");
        } catch (IOException ex) {
            if (!"unavailable".equals(ex.getMessage())) throw ex;
        }
        if (attempts.get() != 2) throw new AssertionError();
        System.out.println(gateway + " attempts=" + attempts.get());
    }
}
```

Expected output is `AuditedGateway attempts=2`. Both successful and failed attempts count. The interface carries the annotation because the handler receives an interface Method. Annotating only the implementation would require a separate lookup. The handler unwraps InvocationTargetException so the caller can catch the declared IOException.

The counter is thread-safe, but it cannot make an arbitrary target thread-safe. It is also process-local and disappears on restart. A durable audit log needs an explicit persistence and recovery strategy. Never infer that a request failed to reach the provider solely because an IOException was observed.

## 6. Alternatives and trade-offs

| Requirement | Starting choice | What to check |
|---|---|---|
| Known operation and target | Direct typed call | Compile-time checking and a visible call path |
| Known schema with repetitive mapping | Generated mapper | Processor configuration and generated-source tests |
| Runtime plugin discovery | Trusted registry plus reflection | Class loaders, access checks and metadata lifetime |
| Intercept interface calls | JDK proxy | Self-invocation, checked exceptions and object identity |
| Read small bounded text | Files.readString | Whole-file memory use and charset |
| Validate rows with line numbers | BufferedReader | Line-length policy, checked errors and close ownership |
| Binary framing or random access | FileChannel and ByteBuffer | Partial transfers, state transitions and byte order |
| Fixed-scale single-currency arithmetic | Checked long minor units | Overflow and conversion boundaries |
| Variable precision or exchange rates | BigDecimal | Precision, rounding stage, currency and representation |

Java 8 already has java.time, dynamic proxies, try-with-resources and Files.lines. Its module model differs from Java 25. It lacks trySetAccessible, records, Files.readString and InvocationHandler.invokeDefault. Use ordinary value classes and explicit readers on a Java 8 target. Avoid assuming an access workaround from an older runtime is appropriate on 25.

## 7. Production considerations

- **Bound the input.** Cap bytes before decoding, bound decompressed output, then limit records, field lengths and decimal precision. A check after readLine cannot prevent allocation of an already enormous line. Use bounded framing for untrusted streams.
- **Choose paths deliberately.** Prefer service-generated filenames inside an application-owned directory. A normalized path prefix check alone cannot rule out symlink changes. Keep permissions and file lifecycle under the application's control.
- **Define failure scope.** A malformed row may reject a file or enter a quarantine queue depending on the contract. Validate before publishing an all-or-nothing result. For large inputs, stage bounded batches with durable checkpoints and idempotent writes.
- **Observe without exposing data.** Record schema version, line number, error category, accepted counts and processing latency. Avoid logging complete rows, raw customer identifiers or unfiltered exception messages containing input values.
- **Measure the actual bottleneck.** Cache validated reflective lookups when reuse is high. A global map with strong Class keys can retain obsolete plugin class loaders. Consider ClassValue for per-class metadata. Profile decoding, storage and network latency before optimizing reflective invocation.
- **Make replay deterministic.** Record the file's identity, parser rules, currency and resolved instant. Define whether a retry uses previously resolved values or newly installed timezone rules.

## 8. Interview questions and answers

### 1. Why can getDeclaredMethod succeed while invoke fails?

Discovery and access are separate. The method can exist on a type whose package is inaccessible or whose member is private. Check caller visibility and module boundaries. If access succeeds and the business code throws, expect InvocationTargetException instead of an access error.

### 2. What makes an annotation visible to a framework?

The framework must inspect the same declaration carrying the metadata and use a compatible discovery mechanism. Runtime reflection needs RUNTIME retention. A compile-time processor can consume SOURCE annotations. With a proxy, the method visible to the handler may be declared by an interface.

### 3. How do you prevent duplicate registration during reflective scanning?

Use an explicit operation key and validate it at startup. Resolve overridden methods and compiler-generated bridges before registering a logical handler. Ignore synthetic or bridge methods where the framework's model allows it. Reject genuine duplicate operation names instead of depending on reflection order.

### 4. Why might a proxy change the exception the caller sees?

Method.invoke wraps a target failure. If the handler forwards that wrapper and the interface does not declare it, the proxy can wrap it again in UndeclaredThrowableException. Unwrap the target cause and ensure checked exceptions match the interface contract.

### 5. Does using NIO mean the code is non-blocking?

No. NIO includes paths, buffers and channels. Ordinary file reads can block. Selectable socket channels support a non-blocking mode, and asynchronous file APIs have different completion mechanisms. Explain which operation waits and which thread pays for it.

### 6. Why can Files.lines fail after a successful open?

The stream is lazy. A later read can encounter malformed input or a storage error. The opening call can throw IOException and traversal can surface UncheckedIOException. Cover the terminal operation with the resource scope and preserve the original cause in failure reporting.

### 7. Why is serialVersionUID insufficient protection?

It helps determine whether a stream's class description is compatible with the local class. It cannot establish who produced the bytes, bound the object graph or validate field values. Choose an explicit schema for external traffic and restrict unavoidable legacy deserialization before reading.

### 8. How can a HashSet and TreeSet disagree about the number of prices?

BigDecimal.equals considers scale. Its natural ordering compares numerical value. A HashSet can keep 2.0 and 2.00 separately while a naturally ordered TreeSet treats them as one. Normalize to the agreed scale at ingestion if scale differences have no business meaning.

### 9. Is storing every date as an Instant enough?

An Instant identifies an event that has happened. A recurring appointment at 09:00 local time needs a calendar rule and region. Storing only the first resolved instant loses that intention when offsets change. Retain both kinds of information when the domain requires them.

### 10. How do you test a midnight cutoff without sleeping?

Inject Clock.fixed with a chosen instant and business zone. Test the instant before the boundary, the boundary itself and the first instant of the following period. Include clock-change dates. Verify that adjacent half-open windows count each event exactly once.

## 9. Production scenarios

### 1. Generated mappers disappear after a JDK 25 upgrade

**Assumption.** An old build relied on implicit processor discovery. Inspect the actual compiler arguments and generated-source directory after a clean build. Configure the processor path and intended processors explicitly. Check compatibility with the compiler version. Add a CI test compiling and calling a generated mapper without reusing stale output.

### 2. Only some service operations produce audit entries

**Assumption.** External calls enter a JDK proxy and internal calls use this. Trace which receiver handled each call and whether the annotation is on the interface. Move the audited boundary to an explicit collaborator or perform the audit directly at the required operation. Verify an external call, a nested call and an exception path separately.

### 3. A monthly batch differs from the invoice by one cent

**Assumption.** Two positive lines each have an unrounded fee of 0.005. HALF_UP on each line yields 0.02 in total. Summing first and rounding once yields 0.01. Confirm the contractual rounding stage, preserve the original operands and reproduce both paths. Reconcile affected invoices before changing historical totals.

### 4. A scheduled debit runs twice during a clock change

**Assumption.** A local time maps to two instants. Establish whether the contract allows one occurrence per calendar date or one per actual instant. Persist the chosen offset and an idempotency key matching that rule. Reconcile existing provider outcomes before replay. A timezone conversion alone cannot guarantee one debit.

## 10. Solved problems

### Problem 1 — Import a bounded settlement file

**Requirement.** Read a UTF-8 file containing one `ID|amount` pair per line. IDs are unique uppercase ASCII letters or digits, at most 20 characters. Amounts are positive plain decimals with at most two fractional digits and at most 15 whole digits. Reject a duplicate or malformed line with its line number. Return a sum in minor units only after the whole file succeeds.

**Approach.** Assume an upstream byte limit and trusted staging directory. Use a buffered reader for line context. Validate lexical form before decimal conversion because exact rescaling alone would accept `1.000`. Accumulate with checked arithmetic. The local set disappears if the import fails.

**Complete program — SettlementFile.java**

```java
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

public class SettlementFile {
    static final Pattern ID = Pattern.compile("[A-Z0-9]{1,20}");
    static final Pattern AMOUNT = Pattern.compile("[0-9]{1,15}([.][0-9]{1,2})?");

    static long total(Path file) throws IOException {
        var seen = new HashSet<String>();
        long sum = 0;
        int lineNo = 0;
        try (var reader = Files.newBufferedReader(file, UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                String[] fields = line.split("[|]", -1);
                if (lineNo > 100_000 || fields.length != 2 ||
                    !ID.matcher(fields[0]).matches() ||
                    !AMOUNT.matcher(fields[1]).matches() ||
                    !seen.add(fields[0]))
                    throw new IllegalArgumentException("invalid line " + lineNo);
                long cents = new BigDecimal(fields[1]).movePointRight(2).longValueExact();
                if (cents == 0)
                    throw new IllegalArgumentException("invalid line " + lineNo);
                try {
                    sum = Math.addExact(sum, cents);
                } catch (ArithmeticException ex) {
                    throw new IllegalArgumentException("overflow line " + lineNo, ex);
                }
            }
        }
        return sum;
    }

    static void reject(Path file, String input, String message) throws IOException {
        Files.writeString(file, input, UTF_8);
        try {
            total(file);
            throw new AssertionError("invalid file accepted");
        } catch (IllegalArgumentException ex) {
            if (!message.equals(ex.getMessage())) throw ex;
        }
    }

    public static void main(String[] args) throws IOException {
        Path file = Files.createTempFile("settlement-", ".txt");
        try {
            if (total(file) != 0) throw new AssertionError();
            Files.writeString(file, "P1|10.50\nP2|0.25\n", UTF_8);
            long cents = total(file);
            if (cents != 1075) throw new AssertionError();
            reject(file, "P1|1\nP1|2", "invalid line 2");
            reject(file, "P1|", "invalid line 1");
            reject(file, "P1|1.000", "invalid line 1");
            reject(file, "P1|0", "invalid line 1");
            var huge = new StringBuilder();
            for (int i = 1; i <= 93; i++)
                huge.append(i).append("|999999999999999.99\n");
            reject(file, huge.toString(), "overflow line 93");
            System.out.println("cents=" + cents);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
```

**Walkthrough.** P1 becomes 1050 and P2 becomes 25. The output is `cents=1075`. A trailing empty amount survives split because the limit is negative. The duplicate test fails on line 2. Ninety-two maximum amounts fit in long, while the ninety-third does not.

**Limits and cost.** With n input characters and u unique bounded IDs, expected time is O(n) and state is O(u) plus the longest decoded line. The test owns and removes only its temporary file. For unbounded input replace readLine with a bounded decoder. Quoted delimiters and multiline fields require a real parser for the file format.

### Problem 2 — Allocate a payment without losing a cent

**Requirement.** Split a nonnegative two-decimal amount among a positive number of recipients in a stable order. Distribute leftover cents to the earliest recipients. For 10.00 shared among three, return 3.34, 3.33 and 3.33.

**Approach.** Convert exactly to long minor units, compute quotient and remainder, and give one additional cent to each of the first remainder recipients. The caller supplies a bounded recipient count and a stable business ordering.

**Complete program — Allocate.java**

```java
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public class Allocate {
    static List<BigDecimal> split(BigDecimal amount, int count) {
        if (count <= 0 || amount.signum() < 0)
            throw new IllegalArgumentException("amount or count");
        long cents = amount.movePointRight(2).longValueExact();
        long base = cents / count;
        long extra = cents % count;
        var shares = new ArrayList<BigDecimal>(count);
        for (int i = 0; i < count; i++)
            shares.add(BigDecimal.valueOf(base + (i < extra ? 1 : 0), 2));
        return List.copyOf(shares);
    }

    public static void main(String[] args) {
        var amount = new BigDecimal("10.00");
        var shares = split(amount, 3);
        if (!shares.equals(List.of(new BigDecimal("3.34"),
                new BigDecimal("3.33"), new BigDecimal("3.33"))))
            throw new AssertionError(shares);
        if (!shares.stream().reduce(BigDecimal.ZERO, BigDecimal::add).equals(amount))
            throw new AssertionError("sum changed");
        if (!split(new BigDecimal("0.01"), 3).getLast().equals(new BigDecimal("0.00")))
            throw new AssertionError();
        try {
            split(new BigDecimal("0.001"), 2);
            throw new AssertionError("fractional cent accepted");
        } catch (ArithmeticException expected) {
            System.out.println(shares);
        }
    }
}
```

**Proof.** For total C and count k, integer division yields C = kq + r with 0 ≤ r < k. Everyone receives q cents and exactly r people receive one extra. The sum is preserved and any two shares differ by at most one cent. For 1000 cents, q is 333 and r is 1.

**Limits and cost.** O(k) time and O(k) output space with fixed-size amounts. The rule is deterministic but may favor the same recipients over repeated batches. If fairness requires rotation, persist a tie-break position. Handle refunds with an explicit signed allocation rule.

### Problem 3 — Resolve a local booking time without guessing

**Requirement.** Given a local timestamp and region, reject a nonexistent time. For a repeated time require a valid explicit offset. Reject a supplied offset that conflicts with the region even on an ordinary day.

**Approach.** Inspect the valid offsets before creating an instant. A direct call to `local.atZone(zone)` can shift a gap forward or choose one occurrence in an overlap. That default is inappropriate for this contract.

**Complete program — BookingTime.java**

```java
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;

public class BookingTime {
    static Instant resolve(LocalDateTime local, ZoneId zone,
                           Optional<ZoneOffset> requested) {
        var valid = zone.getRules().getValidOffsets(local);
        if (valid.isEmpty()) throw new IllegalArgumentException("gap");
        if (valid.size() > 1 && requested.isEmpty())
            throw new IllegalArgumentException("ambiguous");
        ZoneOffset offset = requested.orElseGet(valid::getFirst);
        if (!valid.contains(offset)) throw new IllegalArgumentException("offset");
        return ZonedDateTime.ofStrict(local, offset, zone).toInstant();
    }

    static void reject(LocalDateTime local, ZoneId zone,
                       Optional<ZoneOffset> offset, String reason) {
        try {
            resolve(local, zone, offset);
            throw new AssertionError("unexpected acceptance");
        } catch (IllegalArgumentException ex) {
            if (!reason.equals(ex.getMessage())) throw ex;
        }
    }

    public static void main(String[] args) {
        ZoneId ny = ZoneId.of("America/New_York");
        var repeated = LocalDateTime.parse("2025-11-02T01:30");
        reject(repeated, ny, Optional.empty(), "ambiguous");
        reject(LocalDateTime.parse("2025-03-09T02:30"), ny, Optional.empty(), "gap");
        reject(LocalDateTime.parse("2025-01-09T12:00"), ny,
               Optional.of(ZoneOffset.UTC), "offset");
        var first = resolve(repeated, ny, Optional.of(ZoneOffset.of("-04:00")));
        var second = resolve(repeated, ny, Optional.of(ZoneOffset.of("-05:00")));
        if (!first.equals(Instant.parse("2025-11-02T05:30:00Z")) ||
            !second.equals(first.plusSeconds(3600))) throw new AssertionError();
        System.out.println(first + " / " + second);
    }
}
```

**Walkthrough.** The opening row lacks an offset. Both −04:00 and −05:00 are valid. The first gives 05:30 UTC and the second 06:30 UTC. The example rejects the unresolved input and accepts each explicit valid choice. The spring gap has no valid offset.

**Limits and cost.** The caller does constant work for ordinary zero, one or two-offset cases beyond the timezone rule lookup. The result needs constant space. Real future schedules depend on installed timezone data. Keep the original local intent and zone when later rule updates may matter.

### Compile and run on JDK 25

```powershell
javac --release 25 -Xlint:all -Werror RouteLookup.java GatewayProxy.java SettlementFile.java Allocate.java BookingTime.java
java RouteLookup
java GatewayProxy
java SettlementFile
java Allocate
java BookingTime
```

Expected output in program order

```text
settle -> accepted P7
AuditedGateway attempts=2
cents=1075
[3.34, 3.33, 3.33]
2025-11-02T05:30:00Z / 2025-11-02T06:30:00Z
```

## 11. Quick revision

| Cue | First point to make |
|---|---|
| Annotation missing | Verify retention, target and which declaration is inspected. |
| Processor stopped generating | Check explicit processor configuration on JDK 23+. |
| Private member inaccessible | Separate discovery, access and module openness. |
| Wrapped provider failure | Unwrap InvocationTargetException and honor the interface throws clause. |
| File descriptor leak | Close file-backed streams even on short-circuit and failure. |
| Partial message | Compact unread buffer bytes before reading more. |
| Legacy serialized payload | Constrain the input before reconstruction and validate the resulting domain data. |
| Amount differs by a cent | Check scale, rounding mode and the stage where rounding occurs. |
| Duplicate local time | Inspect valid offsets and require an explicit overlap decision. |

**Interview-ready answer.** “I validate handler metadata at startup and preserve the original exception contract through the proxy. At ingestion I bound the file, decode it explicitly and validate each amount against the currency policy. A repeated wall-clock time requires a choice of offset. I keep the resolved instant and enough original context to explain a replay.”

## 12. References

- Java 25 [Class](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Class.html), [AccessibleObject](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/reflect/AccessibleObject.html), [Method](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/reflect/Method.html) and [Proxy](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/reflect/Proxy.html) specify discovery, module access and invocation.
- [Retention](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/annotation/Retention.html), [Target](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/annotation/Target.html) and the [javac manual](https://docs.oracle.com/en/java/javase/25/docs/specs/man/javac.html) cover annotation placement, lifetime and processor activation.
- [Files](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Files.html) and [Buffer](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/Buffer.html) describe file resources and buffer transitions. The [serialization filtering guide](https://docs.oracle.com/en/java/javase/25/core/serialization-filtering1.html) and [ObjectInputFilter](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/io/ObjectInputFilter.html) describe legacy input controls.
- [BigDecimal](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/math/BigDecimal.html) covers representation, rounding and equality. [ZoneRules](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/time/zone/ZoneRules.html) and [ZonedDateTime](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/time/ZonedDateTime.html) document gaps, overlaps and strict resolution.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · A07 — Java 8 to 25 evolution](A07-java-8-to-25-evolution.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**A08 completes generation of Volume A.** Reading progress is independent. The next recommended chapter is **B01 — JVM architecture and memory** (P0). Use `NEXT` to generate B01 or `READ AND NEXT` to confirm A08 as read and generate B01.

**Verification.** The five standalone programs extracted from this file compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror` and produced the output shown. The module descriptor and annotation processor command are illustrative. No external payment service, framework integration or performance benchmark was run.
