# A03 — Strings and exception handling

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · String templates and unnamed catch parameters. The original examples retain their stated release targets.

## 1. Metadata and learning objectives

- Module A: Core Java and language foundations; priority P0 (essential).
- Prerequisites: A01 execution fundamentals and A02 object contracts, or equivalent knowledge.
- Baseline: Java 21, with Java 8 comparisons; Spring Framework 6 / Boot 3 context where relevant. No external dependencies for the executable programs.
- Audience: Senior Backend Engineer, Technical Lead and Solution Architect.
- Objectives: explain string identity, storage, Unicode, concatenation and allocation; reason about exception propagation, resource ownership and failure classification; implement safe parsing, error translation and resource cleanup; diagnose production failures without hiding their causes.

All domain examples are fictional. The diagrams are conceptual, not literal memory layouts. Complete programs are individually named and include self-checks; snippets are explicitly illustrative. No preview features are needed.

## 2. Executive overview

Strings represent immutable sequences of UTF-16 code units. Their immutability makes them suitable as map keys, configuration values and cross-thread messages. It does not mean that all equal strings share an identity or that every character takes two bytes internally. Building strings repeatedly can create substantial transient garbage even when the final result is small.

Exceptions represent abrupt completion of execution. They carry type, diagnostic information, causal history and optionally suppressed failures. Checked exceptions impose compile-time handling or declaration requirements; unchecked exceptions do not. Neither classification tells you automatically whether a failure is retryable.

Interviewers use these topics to distinguish memorized syntax from reasoning about identity, allocation, resource ownership, API contracts and service reliability. A useful mental model is **strings are values with object identity; exceptions are control-flow events with diagnostic context**. A payment service needs both: reliable identifiers and an explicit distinction between invalid input, a declined payment and an uncertain provider outcome.

## 3. Fundamentals

### 3.1 String identity, immutability and the pool

`String` is final. Its public API never mutates the represented sequence. Methods such as `replace`, `strip` and `concat` return a result; a method may return the original object if no change is required. A variable holding a string may still be reassigned unless final. Immutability is not the same as a final variable.

String literals and string-valued compile-time constant expressions are interned. `intern()` returns a canonical representative for the same content. Runtime-generated strings need not be canonical. The JVM runtime constant pool for each class is a different concept from the global canonicalization mechanism for string values. The class-file constant pool is yet another representation containing symbolic constants and references.

Illustrative snippet:

```java
String a = "PAY";
String b = "P" + "AY";
String prefix = "P";
String c = prefix + "AY";
String d = new String("PAY");
final String constant = "P";
String e = constant + "AY";
// a == b: true; a == c: false; a == d: false; a == e: true
// a.equals(c): true; a == c.intern(): true
```

`==` compares reference identity; `equals` compares string contents. Use `Objects.equals(a,b)` when either operand may be null. A final variable is only a compile-time constant when it has primitive or String type and a constant-expression initializer. A final variable initialized from a method call does not qualify. `new String(existing)` creates a distinct String object; it need not copy its internal backing storage. Avoid identity-based business logic even if a test happens to pass with literals.

Interning arbitrary customer-supplied IDs is generally unnecessary. It adds canonicalization work and may increase memory pressure; it is not a bounded cache. HotSpot can reclaim unreachable interned strings, so the simplistic claim that every interned string lives forever is wrong. Do not rely on GC timing for capacity management.

### 3.2 Unicode, encoding and equality

A Java `char` is a UTF-16 code unit, not necessarily a whole Unicode character. `length()` returns code units, `codePointCount` counts Unicode code points, and neither necessarily counts user-perceived grapheme clusters. Supplementary code points use surrogate pairs. A string can also contain an unpaired surrogate, which may be rejected or replaced during encoding depending on encoder settings.

| Text | UTF-16 units | Code points | UTF-8 bytes |
|---|---:|---:|---:|
| `ABC` | 3 | 3 | 3 |
| `é` (U+00E9) | 1 | 1 | 2 |
| `e` + combining acute | 2 | 2 | 3 |
| `😀` | 2 | 1 | 4 |

Canonical equivalents may compare unequal: precomposed é and decomposed e + accent differ in code units. `Normalizer.normalize(text, Normalizer.Form.NFC)` is useful only where the business contract permits canonical equivalence. Do not normalize opaque tokens, passwords, signed payloads or provider identifiers without an explicit protocol rule.

Use `StandardCharsets.UTF_8` at integration boundaries. JDK 18 standardized UTF-8 as the default charset (subject to configuration and certain I/O exceptions); Java 8 defaults depend on environment. Explicit encoding remains preferable. For malformed input that must be rejected, use `CharsetDecoder` with `CodingErrorAction.REPORT` rather than convenience decoding that may replace malformed sequences.

Case conversion is locale-sensitive: use `Locale.ROOT` for locale-independent machine identifiers when case conversion is part of the contract. `equalsIgnoreCase` is not a general linguistic collation or complete Unicode case-folding solution. For human-language sorting use a locale-aware `Collator` with an explicit locale. `trim()` removes leading/trailing units at or below U+0020; Java 11 `strip()` uses `Character.isWhitespace`, which does not include every Unicode space (e.g. nonbreaking space).

### 3.3 Common APIs and traps

| API | Key behavior |
|---|---|
| `substring(begin,end)` | End exclusive; bounds are UTF-16 offsets |
| `indexOf` | Returns -1 if missing |
| `split(regex, -1)` | Preserves trailing empty tokens; delimiter is regex |
| `replace` | Literal replacement for CharSequence overload |
| `replaceAll` | Regex pattern and replacement syntax |
| `String.valueOf(Object)` | Null becomes literal `null` |
| `String.join` | Joins elements with delimiter; null elements become `null` |
| `isBlank()` | Java 11+, empty or all Java whitespace |
| `lines()` | Java 11+, stream of lines, no trailing empty line solely from final terminator |
| `repeat(n)` | Java 11+, negative count invalid |
| `formatted(...)` | Java 15+, formatting convenience, locale-sensitive by default |

Illustrative examples: `"a.b.".split("\\.", -1)` gives three elements including the last empty string. Use `Pattern.quote(delimiter)` for a literal delimiter and `Matcher.quoteReplacement(value)` for a literal regex replacement. Never parse real CSV with `split(",")`: quoted fields, escaping and embedded newlines require a parser. For bounded fixed-format protocol fields, split with a documented grammar and validate field counts. Avoid user-controlled regexes with unbounded input because pathological backtracking can consume CPU.

### 3.4 String, StringBuilder and StringBuffer

| Type | Mutable? | Concurrency | Typical use |
|---|---|---|---|
| String | No | Immutable value can be shared | IDs, messages, map keys |
| StringBuilder | Yes | Not synchronized | Local incremental assembly |
| StringBuffer | Yes | Synchronized operations | Legacy shared mutable buffer with careful external coordination |

StringBuffer synchronization does not make a multi-call check-then-act operation atomic. Prefer local ownership of a builder and publish the resulting String. A final StringBuilder variable is still mutable. `StringBuilder.equals` does not perform content equality; convert to String or use an appropriate content comparison. StringBuilder has natural ordering in Java 11+ that is inconsistent with equals, making it a poor sorted collection key.

For `n` fragments each of length `k`, repeated `result += fragment` in a loop may copy the accumulated prefix every iteration: total work proportional to `k(1+2+...+n)` = O(kn²) in a straightforward implementation. A builder normally grows geometrically and appends in amortized linear total time O(kn), plus final String construction. Peak live storage for either can be O(kn); cumulative allocation and copying differ. Do not infer actual allocation counts without profiling: JIT optimizations may remove some temporary objects. A single readable concatenation expression is usually fine.

### 3.5 Exception hierarchy and contracts

```mermaid
classDiagram
Throwable <|-- Error
Throwable <|-- Exception
Exception <|-- RuntimeException
Exception <|-- IOException
RuntimeException <|-- IllegalArgumentException
RuntimeException <|-- NullPointerException
Error <|-- OutOfMemoryError
```

Unchecked classes are RuntimeException, Error and their subclasses; all other Throwable subclasses are checked. Checked exceptions must be caught or declared where Java's exception analysis requires it. `throw` transfers control; `throws` describes permitted checked failures at a method boundary. Unchecked exceptions can also be declared, but this is optional. Do not use `Error` for application-level failures. Normally let serious JVM failures propagate rather than attempting routine recovery.

A catch clause matches the runtime exception type or its subclasses. Put specific handlers before broader ones. Multi-catch (`IOException | SQLException`) is useful for identical handling, but alternatives cannot be subtype-related. A catch parameter in a multi-catch is implicitly final. An overriding method cannot widen the checked exception contract of the overridden method, but may narrow it or omit checked exceptions. Unchecked exceptions are not restricted in the same way.

Checked exceptions are a design choice for recoverable conditions where callers can reasonably take action, not a universal rule. Runtime exceptions suit programming errors, invariant violations and many framework-level translation boundaries. Expected domain outcomes, such as card declines, may be better modeled as result values rather than thrown exceptions. Do not use exceptions for ordinary loop termination or successful alternate branches.

### 3.6 finally, resource ownership and interruption

A `finally` block normally executes when control leaves try/catch, including return or throw. It is not guaranteed on forced process termination, JVM halt or a path that never leaves the block. A return or throw from finally can discard an earlier return or exception. Never return from finally in normal application code.

Try-with-resources (TWR), available since Java 7, closes initialized non-null AutoCloseable resources in reverse declaration order. If the body throws, close failures are suppressed on that primary exception. If the body succeeds but close throws, the first close failure becomes primary; subsequent close failures are suppressed. If initialization of a later resource fails, previously initialized resources are closed. A resource whose constructor fails must clean up any partially acquired state itself. `Closeable` narrows close to IOException and requires repeated close calls to have no effect; general AutoCloseable need not be idempotent.

Java 9 allows an existing final or effectively final variable in the resource list: `try (reader) { ... }`. Java 8 requires a declaration there, e.g. `try (BufferedReader r = reader) { ... }`. The caller should not close resources it does not own unless the contract transfers ownership. Returning a lazy stream backed by a resource from inside a TWR closes it too early; instead consume inside the scope or transfer close responsibility explicitly.

Interruption is cooperative cancellation. `InterruptedException` often clears interrupt status when thrown by blocking APIs. Either propagate it or restore the flag with `Thread.currentThread().interrupt()` before translating or exiting when propagation is impossible. Do not swallow it and continue as normal. Do not retry interrupted work without a deliberate cancellation policy.

## 4. Internal mechanics

### 4.1 String construction and canonicalization

```mermaid
flowchart TD
  A[Java source] --> B{Compile-time string constant?}
  B -->|Yes| C[Class-file string constant]
  C --> D[Resolve to canonical String]
  B -->|No| E[Runtime construction or concatenation]
  E --> F[String value]
  F -->|Explicit intern| D
  D --> G[Reference to immutable value]
  F --> G
```

The Java language specifies identity of literals and constant string expressions. HotSpot implementation details are not language guarantees. In Java 8 HotSpot strings generally used a `char[]` backing store. JEP 254 introduced compact strings in Java 9: a `byte[]` plus encoding indicator, using Latin-1 when representable and UTF-16 otherwise. This reduces backing storage for many Western-language strings; it does not change the public UTF-16 API. It is not UTF-8 internal storage. Headers, alignment and references mean total object footprint is not simply character count times encoding width.

Modern HotSpot stores String objects on the heap (as in Java 8); older PermGen-era descriptions should not be generalized. GC string deduplication, where supported and enabled, can share backing storage without merging String object identities. Interning is distinct: canonical object identity. Deduplication trades CPU for potential memory savings and should be evaluated with actual workloads.

### 4.2 Concatenation bytecode and optimization

Java 8 javac typically lowers nonconstant `a + b` to StringBuilder operations. JEP 280 changed javac's normal strategy in Java 9 to `invokedynamic` linked through `StringConcatFactory`, allowing runtime-selected concatenation strategies. This does not promise zero allocations or automatically turn loop-carried concatenations into a single builder. Constant expressions are folded during compilation.

Illustrative inspection commands (JDK 21):

```bash
javac -d out21 StringMechanics.java
javac --release 8 -d out8 StringMechanics.java
javap -c -p -classpath out21 StringMechanics
javap -c -p -classpath out8 StringMechanics
```

Look for `invokedynamic` and `StringBuilder.append` respectively in runtime concatenation. The precise bytecode depends on the compiler and expression. Use JMH with warmup, forks, varied inputs and consumed results for performance experiments, rather than timing one loop with `currentTimeMillis`.

### 4.3 Exception dispatch and stack unwinding

```mermaid
sequenceDiagram
  participant C as Controller
  participant S as Payment service
  participant G as Gateway adapter
  G->>G: Provider I/O fails
  G-->>S: Throw translated exception with cause
  S->>S: No matching handler; unwind
  S-->>C: Propagate failure
  C->>C: Map to safe response and record diagnostics
```

At JVM level, a method's Code attribute can contain an exception table with protected instruction ranges, handler targets and catch types. The JVM searches for a matching handler covering the current instruction. If none matches, the frame completes abruptly and the caller is searched at its invocation site. On a match, the operand stack is cleared and the exception reference is placed on it before execution continues at the handler. Checked exception enforcement is a language/compiler contract, not a separate runtime dispatch mechanism. `athrow` throws a Throwable reference; a null reference produces NullPointerException. Runtime checks and invoked methods can also cause exceptions without an explicit `throw` in source.

Stack traces generally capture construction-time stack information, not necessarily every later rethrow location. Creating Throwable instances and capturing traces can be expensive at high rates. Some JVM optimizations may omit traces in certain situations; do not make correctness depend on their presence. Causes represent causal relationships, whereas suppressed exceptions represent additional failures that could not become the primary one. Preserve both in diagnostics.

### 4.4 Resource cleanup flow

```mermaid
flowchart TD
  A[Acquire R1] --> B[Acquire R2]
  B --> C[Execute body]
  C --> D[Close R2]
  D --> E[Close R1]
  E --> F{Primary failure?}
  F -->|Yes| G[Throw primary with suppressed close failures]
  F -->|No| H[Continue normally]
```

If R2 acquisition fails, skip the body and close R1. The compiler implements TWR with equivalent cleanup and suppression semantics; it is not a GC finalization mechanism. Finally blocks and synchronized monitor cleanup are also relevant during abrupt completion. GC cannot guarantee timely release of sockets, file descriptors or database connections.

## 5. Implementation examples

Save each complete code block below in the named file in an empty directory. Compile with `javac File.java` and execute `java File` (replace File with the class name), or use Java 21 source-file mode `java File.java`. Files are independent and need no Maven dependencies. Checks throw AssertionError explicitly, so `-ea` is unnecessary. Use UTF-8 source encoding (`javac -encoding UTF-8 File.java`) if your environment differs.

### 5.1 StringMechanics.java — runnable, Java 8-compatible

```java
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;

public class StringMechanics {
    static void check(boolean condition) {
        if (!condition) throw new AssertionError("check failed");
    }
    public static void main(String[] args) {
        String literal = "PAY";
        String folded = "P" + "AY";
        String prefix = "P";
        String runtime = prefix + "AY";
        check(literal == folded);
        check(literal != runtime && literal.equals(runtime));
        check(literal == runtime.intern());
        String emoji = "\uD83D\uDE00";
        check(emoji.length() == 2);
        check(emoji.codePointCount(0, emoji.length()) == 1);
        check(emoji.getBytes(StandardCharsets.UTF_8).length == 4);
        String composed = "\u00E9", decomposed = "e\u0301";
        check(!composed.equals(decomposed));
        check(composed.equals(Normalizer.normalize(decomposed, Normalizer.Form.NFC)));
        check("I".toLowerCase(Locale.ROOT).equals("i"));
        check("a.b.".split("\\.", -1).length == 3);
        System.out.println("identity, Unicode and parsing checks passed");
    }
}
```

Expected output: `identity, Unicode and parsing checks passed`. This demonstrates guarantees rather than approximate heap sizes. No assumption is made about when interned values are reclaimed. The UTF-8 encoding is explicit and the source uses Unicode escapes to avoid file-encoding ambiguity.

### 5.2 ResourceDemo.java — runnable, Java 8-compatible

Both bodies check that the two resources are open before cleanup begins. Each close marks its resource closed before reporting a simulated failure. This exercises both handles without suppressing lint diagnostics. With a failing body, both close failures are suppressed. With a successful body, B's failure becomes primary and A's is suppressed.

**Strict verification.** Extract this block and run `javac --release 25 -Xlint:all -Werror ResourceDemo.java` followed by `java -ea ResourceDemo`. The remediation run eliminated four unused-resource warnings and preserved the printed exception order.

```java
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ResourceDemo {
    static class Resource implements AutoCloseable {
        boolean closed;
        final String name;
        final List<String> events;
        Resource(String name, List<String> events) {
            this.name = name; this.events = events;
            events.add("open " + name);
        }
        public void close() throws IOException {
            closed = true;
            events.add("close " + name);
            throw new IOException("close " + name);
        }
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        List<String> events = new ArrayList<>();
        try (Resource a = new Resource("A", events);
             Resource b = new Resource("B", events)) {
            check(!a.closed && !b.closed);
            throw new IOException("body");
        } catch (IOException e) {
            check(e.getMessage().equals("body"));
            Throwable[] suppressed = e.getSuppressed();
            check(suppressed.length == 2);
            check(suppressed[0].getMessage().equals("close B"));
            check(suppressed[1].getMessage().equals("close A"));
            System.out.println("primary: " + e.getMessage());
            for (Throwable t : suppressed) System.out.println("suppressed: " + t.getMessage());
        }
        check(events.equals(Arrays.asList("open A", "open B", "close B", "close A")));
        try (Resource a = new Resource("A", events);
             Resource b = new Resource("B", events)) {
            check(!a.closed && !b.closed);
            // Successful body, failing close.
        } catch (IOException e) {
            check(e.getMessage().equals("close B"));
            check(e.getSuppressed().length == 1);
            check(e.getSuppressed()[0].getMessage().equals("close A"));
        }
    }
}
```

Expected output:

```text
primary: body
suppressed: close B
suppressed: close A
```

The second branch verifies a successful body with failing cleanup. Exceptions are simulated intentionally. In a real JDBC transaction, resource close is not a substitute for explicit transaction management and does not guarantee successful commit.

### 5.3 PaymentBoundary.java — runnable Java 21 enterprise-oriented simulation

Model a payment adapter that accepts validated identifiers, distinguishes decline from uncertainty, and preserves I/O causes. This is not a real provider integration; no external calls, persistence or actual charge occurs. A real system additionally requires durable idempotency, status lookup and reconciliation.

```java
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.regex.Pattern;

public class PaymentBoundary {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    record Request(String idempotencyKey, long minorUnits) {
        Request {
            if (idempotencyKey == null || !ID.matcher(idempotencyKey).matches())
                throw new IllegalArgumentException("Invalid payment key");
            if (minorUnits <= 0) throw new IllegalArgumentException("Invalid amount");
        }
    }
    sealed interface Outcome permits Approved, Declined {}
    record Approved(String providerReference) implements Outcome {
        Approved { Objects.requireNonNull(providerReference); }
    }
    record Declined(String reasonCode) implements Outcome {
        Declined { Objects.requireNonNull(reasonCode); }
    }
    static final class OutcomeUnknownException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        OutcomeUnknownException(Throwable cause) {
            super("Payment outcome requires reconciliation", cause);
        }
    }
    interface Provider {
        Outcome charge(Request request) throws IOException, InterruptedException;
    }
    static Outcome charge(Provider provider, Request request) throws InterruptedException {
        Objects.requireNonNull(provider);
        Objects.requireNonNull(request);
        try {
            return Objects.requireNonNull(provider.charge(request));
        } catch (IOException e) {
            // Conservative: I/O failure may occur after the remote side effect.
            throw new OutcomeUnknownException(e);
        }
    }
    static String publicStatus(Outcome result) {
        return switch (result) {
            case Approved a -> "APPROVED";
            case Declined d -> "DECLINED";
        };
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws InterruptedException {
        Request request = new Request("order-42", 2500);
        check(publicStatus(charge(r -> new Approved("provider-1"), request)).equals("APPROVED"));
        check(publicStatus(charge(r -> new Declined("LIMIT"), request)).equals("DECLINED"));
        try {
            charge(r -> { throw new SocketTimeoutException("simulated timeout"); }, request);
            throw new AssertionError("expected failure");
        } catch (OutcomeUnknownException e) {
            check(e.getCause() instanceof SocketTimeoutException);
            System.out.println("UNKNOWN: reconcile using durable payment key");
        }
        try {
            charge(r -> { throw new InterruptedException("cancelled"); }, request);
            throw new AssertionError("expected interruption");
        } catch (InterruptedException e) {
            // Test observes propagation; production caller must honor cancellation.
            check(e.getMessage().equals("cancelled"));
        }
        try {
            new Request("bad key", 10);
            throw new AssertionError("expected validation failure");
        } catch (IllegalArgumentException expected) { }
        System.out.println("payment boundary checks passed");
    }
}
```

Expected output: `UNKNOWN: reconcile using durable payment key`, then `payment boundary checks passed`. A decline is an expected domain result; a transport exception is translated with its cause intact. Interruption propagates unchanged. A cancellation after dispatch can still leave an uncertain remote outcome: a real caller must reconcile that as well. Request IDs are restricted to an ASCII protocol grammar, not silently normalized; the amount uses integer minor units and assumes currency scale is established elsewhere. Do not log request objects indiscriminately (records generate toString). No retries are performed: an I/O exception alone cannot prove a payment did not happen.

For Java 8 use final value classes with validated constructors, an interface with implementations (or enum plus payload), and explicit instanceof dispatch or visitor. Records became final in Java 16, sealed classes in 17, and pattern switch in 21; none requires preview in this example.

### 5.4 Spring Boot 3 integration boundary (illustrative, not standalone)

Use `spring-boot-starter-web` with a maintained Boot 3.x release and its managed Spring Framework 6 dependencies. The following fragment assumes the PaymentBoundary exception is accessible in the same package; it is not an independently runnable application. It shows an HTTP error translation policy, not the payment workflow itself.

```java
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class PaymentAdvice {
    @ExceptionHandler(PaymentBoundary.OutcomeUnknownException.class)
    ProblemDetail unknown(PaymentBoundary.OutcomeUnknownException ex) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Payment status could not be confirmed. Check status before retrying.");
        body.setTitle("Payment outcome unknown");
        body.setProperty("code", "PAYMENT_OUTCOME_UNKNOWN");
        return body;
    }
}
```

A 503 does not itself prevent automatic retries. For a real asynchronous payment API with a durably persisted pending record, a 202 with a status resource may be a better contract. Do not return 202 unless work has actually been accepted. Never expose exception messages, stack traces, credentials or provider payloads in public responses. Map dedicated domain validation exceptions to 400; avoid blanket handling of all IllegalArgumentException as client fault, since some indicate application bugs. Configure production error responses to omit stack traces and sensitive messages (`server.error.include-stacktrace=never`, `server.error.include-message=never` for Boot's default error endpoint; custom handlers remain your responsibility). Test advice with MockMvc in the actual application, including content type, status and sanitized fields. Spring transactions roll back by default on RuntimeException and Error, not checked exceptions; configure rollback rules deliberately. Catching an exception inside a transactional method can change rollback behavior, and a transaction marked rollback-only may still fail at commit. External payment effects are not undone by a database rollback.

## 6. Alternatives and architectural trade-offs

| Decision | Prefer when | Avoid / limitation |
|---|---|---|
| String concatenation | Small fixed expressions | Repeated growing loop prefixes |
| StringBuilder | Local incremental text | Shared mutable instance or unbounded output |
| StringJoiner / joining collector | Delimited values with known contract | Does not escape CSV/JSON |
| Streaming Writer | Large export or response | Partial output after failure; manage resource ownership |
| StringBuffer | Legacy API requiring synchronized buffer | Compound actions still need coordination |
| Checked exception | Caller can recover and API benefits from explicit obligation | Excessive plumbing or broad throws Exception |
| Runtime exception | Invariant violation or framework boundary translation | Undocumented failure contract, indiscriminate retries |
| Typed result | Expected business outcome such as decline | Infrastructure failure may need richer diagnostics |
| TWR | Lexically owned resources | Resource must outlive method; explicit transfer needed |

For large booking exports, writing records progressively bounds peak memory but may produce partially written output. If atomic publication is required, write a temporary file and publish only after successful close using an atomic move when supported; otherwise define fallback and cleanup. For JSON use a serialization library rather than concatenating unescaped strings. For SQL use prepared statements; StringBuilder does not prevent injection. For log output use structured logging and parameterized messages, sanitization and access control; placeholders alone do not eliminate log injection or sensitive data leakage.

### Java 8 → 21 relevant changes

| Release | Change |
|---|---|
| 8 | StringJoiner, String.join, streams; TWR already present |
| 9 | Compact Strings (JEP 254), indy concat (JEP 280), existing-variable TWR (JEP 213) |
| 11 | strip/isBlank/lines/repeat, StringBuilder Comparable |
| 14/15 | Helpful NPE messages introduced in 14, enabled by default from 15 in HotSpot; text blocks final in 15; formatted in 15 |
| 16/17 | Records / sealed classes useful for domain results |
| 18 | UTF-8 default charset (JEP 400) |
| 21 | Pattern matching for switch final; String Templates preview only (not used here) |
| 22–25 | String templates had a second preview in 22 and were withdrawn in 23. See [Java 25 alternatives](#java-25-lts-addendum). |

Text blocks improve multiline readability but have indentation and trailing newline rules; they do not perform interpolation or escaping of data for JSON/SQL. Helpful NPE messages can identify a null subexpression but are not guaranteed for manually constructed exceptions or every VM configuration. Never expose them directly to external clients.

## 7. Production considerations and troubleshooting

### 7.1 Memory pressure and high allocation

Symptoms: rising allocation rate, frequent young GC, increased latency and large String/byte[] populations. First correlate latency, traffic, allocation and GC metrics. Capture JFR and inspect allocation stack traces before changing code. A class histogram alone cannot prove a leak or identify ownership. If retained heap grows after full collections, examine dominator trees and paths to GC roots, not merely counts. A large cache of unique request strings may be a retention issue, while repeated concatenation may be transient churn. Set limits on payload, identifier and export sizes. Do not cache or intern unbounded user-controlled strings.

Illustrative diagnostic commands on a JDK 21 host, with correct PID, permission and sufficient disk:

```bash
jcmd <pid> JFR.start name=strings settings=profile duration=60s filename=/tmp/strings.jfr
jcmd <pid> GC.class_histogram
javap -c -p StringMechanics
```

Histogram/heap dump operations may be intrusive; check impact and use approved incident procedures. JFR files, heap dumps and logs may contain secrets or personal information; restrict access, retention and transfer. These commands are illustrative, not executed against a production service.

### 7.2 Exception storms and retry amplification

Track errors by bounded classification, endpoint and dependency rather than raw messages or IDs as metric labels. Measure error rate, latency, retry count and downstream saturation together. Retrying a timeout without a budget can amplify load across multiple service layers. Apply bounded retries with jitter only to eligible operations, an overall deadline and a circuit breaker where appropriate. A timeout is an ambiguous payment outcome; use a stable idempotency key and reconciliation. Never retry invalid input or ordinary business declines automatically. For Kafka consumers, classify transient infrastructure failures separately from poison messages; use durable failure handling and acknowledge only after the intended effect or durable handoff. Do not assume a DLQ publish and offset commit are atomic unless implemented accordingly.

### 7.3 Resource exhaustion

Symptoms: connection pool wait times, too many open files, stuck HTTP connections. Check pool active/idle/pending counts, thread dumps and resource lifetime. Ensure every owned stream/result set/connection is closed, including exceptional paths. Close JDBC resources in the correct scope; pooled connection close normally returns the connection to the pool. Do not keep DB resources open across slow network calls without deliberate design. Avoid relying on finalization. When a close failure accompanies a primary failure, inspect suppressed exceptions; close errors may themselves indicate data durability or network issues.

### 7.4 Error classification and operational response

| Failure | Typical action |
|---|---|
| Invalid API request | Validate at ingress, safe 400, no retry |
| Business decline | Typed outcome, domain-specific response |
| Unique-key conflict | Determine duplicate vs conflicting request; enforce invariant in DB |
| Transient dependency failure | Retry only within safety/deadline constraints |
| Ambiguous payment outcome | Persist uncertain state and reconcile |
| Programming bug | Alert, preserve trace, fix invariant; no blind retry |
| Interruption | Honor cancellation, propagate or restore flag |
| JVM fatal resource failure | Escalate to process/operational recovery policy |

Log once at the boundary that owns the failure response, including correlation ID and exception object where appropriate. Preserve causal chains when translating. Do not attach raw payment data, auth tokens, PII or arbitrary request bodies to exception messages. Redact before logging; secure diagnostic stores. In concurrent futures, exceptions can surface through ExecutionException or CompletionException; inspect causes and handle cancellation separately. A caller timeout on a future does not guarantee underlying work stopped. A thread uncaught exception handler is not a substitute for observing failed submitted tasks.

Anti-patterns: `catch(Exception e){}`; `throw new RuntimeException(e.getMessage())`; returning null for unrelated failures; catching Throwable to continue after fatal errors; logging and rethrowing at every layer; finally return; unbounded regex work; comparing strings with ==; using platform charset in wire protocols; concatenating SQL; sharing a mutable builder across requests.

## 8. Frequently asked interview questions with answers

### Q1. Why is String immutable, and why does it matter?

**Answer:** String exposes a value that cannot change after construction. This allows sharing canonical literals, stable equality and hash behavior, and safe sharing of the value between threads. It also prevents a validated string from changing behind the caller's back. Immutability is useful for security but does not itself guarantee secrecy: a password in a String may persist until collected, and copies can exist elsewhere. A mutable char array permits explicit clearing of that particular array, not guaranteed erasure of every copy. A variable referencing a String can still be reassigned.

### Q2. What is the difference between ==, equals and intern?

**Answer:** Reference identity, content equality and canonicalization respectively. Literals and compile-time constant concatenations share canonical objects. Runtime construction can produce equal but distinct objects. Interning obtains a canonical reference, but business logic should compare content. `Objects.equals` is null-safe. Do not use `intern` as a general memory optimization without profiling and cardinality controls.

**Follow-up:** Does `new String("x")` create two objects? It creates a new String object; the literal may already exist or be resolved separately. There is no unconditional count of two newly allocated objects per evaluation. Backing storage may be shared.

### Q3. Explain StringBuilder vs StringBuffer and concatenation.

**Answer:** StringBuilder accumulates mutable text without synchronization; use a local instance for repeated assembly. StringBuffer synchronizes operations but not arbitrary sequences of operations. Immutable String is the appropriate published result. Java 9+ javac normally uses invokedynamic for runtime concatenations, whereas Java 8 javac typically uses builders. Constant expressions are folded. Repeated loop-carried immutable concatenation can copy growing prefixes, leading to quadratic work; a local builder ordinarily makes total copying linear in output size.

### Q4. How did compact strings change memory usage?

**Answer:** HotSpot Java 9 introduced a byte-array representation and encoding indicator. Latin-1-compatible text needs one backing byte per code unit; other strings use UTF-16 storage. Object overhead remains, and the String API still uses UTF-16 indexing. This is an implementation optimization, not an API guarantee, and it is not UTF-8 storage. Deduplication may share arrays but leaves identities distinct; interning canonicalizes the object itself.

### Q5. Why can String.length() disagree with visible character count?

**Answer:** It counts UTF-16 code units. An emoji outside the BMP requires two code units but represents one code point. A grapheme cluster may contain several code points. Use the unit defined by the contract: UTF-8 byte length for a wire limit, code points for code-point rules, or a suitable grapheme segmentation algorithm for UI truncation. Do not blindly substring at a char index if surrogate integrity matters.

### Q6. Checked vs unchecked exceptions: when should each be used?

**Answer:** Checked exceptions require handling or declaration; unchecked exceptions do not. Choose checked exceptions when a caller has a meaningful recovery obligation and the API benefits from enforcing that obligation. Unchecked exceptions can express invariants or translated framework failures without cluttering intermediate layers. Expected business outcomes can be typed results. Retryability depends on operation semantics, not exception hierarchy. Document failure contracts even for unchecked exceptions.

### Q7. How does an exception propagate internally?

**Answer:** The JVM searches the current method's exception table for a matching handler covering the throwing instruction. If none matches, it unwinds the frame and searches the caller at the invocation point. A selected handler receives the thrown reference on its operand stack. Compiler-generated cleanup logic and monitor release participate in abrupt completion. The runtime does not dispatch checked and unchecked exceptions differently; the checked distinction is mainly compile-time enforcement.

### Q8. Does finally always execute? What if it returns?

**Answer:** Finally runs on ordinary and abrupt exits from try/catch, but not necessarily when the JVM halts or execution never reaches an exit. A return or throw from finally supersedes a pending return or exception, potentially losing the root failure. Use finally for cleanup when appropriate, avoid returning from it, and prefer try-with-resources for owned AutoCloseable resources.

### Q9. Explain suppressed exceptions versus causes.

**Answer:** A cause explains why a translated exception occurred. A suppressed exception represents an additional failure that was not selected as primary, most commonly during cleanup. If a TWR body throws and two closes fail, the body exception remains primary and close failures are attached in close order. If the body succeeds, the first failed close becomes primary. Inspect `getCause()` and `getSuppressed()`; preserving one does not replace the other.

### Q10. How should a service handle InterruptedException?

**Answer:** Treat interruption as cooperative cancellation, not a transient error to ignore. Propagate the checked exception where the method contract allows it. If it cannot be propagated, restore the flag before translating or returning from the task. Blocking methods commonly clear the flag when throwing. Ensure resource cleanup and remember that local cancellation does not prove a remote payment or booking was cancelled. Reconcile ambiguous external effects.

### Q11. What happens if a checked exception escapes a Spring transactional method?

**Answer:** Under default declarative Spring transaction rules, RuntimeException and Error trigger rollback, while checked exceptions do not by default. Configure rollbackFor or an appropriate global policy where supported, based on domain semantics. The rule applies at an intercepted transaction boundary; self-invocation can bypass proxies. A caught exception may not be visible to the interceptor, although underlying operations can mark the transaction rollback-only. External HTTP effects are outside the local database rollback. Test actual transaction outcomes rather than merely checking the thrown type.

### Q12. How would you design an exception strategy for microservices?

**Answer:** Validate at ingress, define domain outcomes, translate infrastructure failures at adapters while retaining causes, and map errors to stable public codes at protocol boundaries. Classify by retry safety and distinguish unknown outcomes from definite rejection. Use bounded retries, idempotency and durable reconciliation where necessary. Log meaningful diagnostics once at the responsible boundary, correlate across services, and avoid exposing sensitive details. Test contracts, including failures during cleanup, cancellation and duplicate delivery. Do not make every service share a single giant Java exception hierarchy; wire contracts should be language-independent.

## 9. Scenario-based questions with answers

### Scenario 1 — A notification batch creates excessive GC activity

**Situation:** A worker builds a large diagnostic message using `text += row` for each recipient. Latency increases with batch size.

**Suggested answer:** Compare allocation rate, heap after GC and CPU with batch size; record allocation stacks using JFR. Replace growing concatenation with a local builder for bounded output or a streaming writer for very large output. Prefer structured summaries rather than logging individual recipient data. Cap batch sizes and validate through representative load tests. If retained memory remains high, separately inspect caches and queue ownership; a builder fix will not cure retained objects. Measure before claiming any improvement.

### Scenario 2 — Booking IDs match in tests but fail in production

**Situation:** Unit tests use literals; production receives IDs deserialized from JSON. A duplicate check uses `==`.

**Suggested answer:** Replace identity comparisons with content equality and validate null handling. Add tests with distinct equal instances and wire-deserialized values. Define whether IDs are case-sensitive and whether normalization is permitted; assume opaque identifiers are exact unless the protocol says otherwise. Enforce uniqueness in persistent storage where duplicate bookings matter. Do not solve the bug by interning all IDs, because that hides the incorrect comparison and creates unnecessary overhead.

### Scenario 3 — Payment timeout followed by duplicate charge

**Situation:** Provider connection times out after request transmission; a generic retry interceptor retries all exceptions.

**Suggested answer:** The timeout is not proof of failure. Persist a payment attempt and stable idempotency key before dispatch, classify the outcome as uncertain, and use provider status/reconciliation. Retry only under the provider's documented idempotency contract and within a deadline. Handle declines without retry. Keep a stable public error code and correlation ID, and alert on aging uncertain payments. If the provider cannot guarantee deduplication, avoid blind retry and require resolution of the original attempt.

### Scenario 4 — File export fails and the original error disappears

**Situation:** A legacy migration export writes a file, then manually closes it in finally. Both write and close fail; monitoring reports only close failure.

**Suggested answer:** Replace manual cleanup with TWR and preserve the original exception plus suppressed exceptions. Ensure partially written files are not published as successful. Use a temporary file and atomic publication where supported, otherwise define a safe alternative. Investigate disk capacity, permissions and filesystem reliability. Test body failure, close failure, both, and failed acquisition. Log the full exception tree in a protected diagnostic destination.

### Scenario 5 — Multilingual names become corrupted after runtime migration

**Situation:** A Java 8 legacy service moves to Java 21; a partner sends files in a non-UTF-8 encoding. Some records contain replacement characters.

**Suggested answer:** Check the actual encoding contract and sample raw bytes; do not guess from displayed text. Java 18+ defaults to UTF-8, unlike many Java 8 environments. Specify the negotiated charset explicitly; use a strict decoder for malformed input and quarantine invalid records with safe identifiers. Compare expected bytes in tests and verify the database/client encodings too. Avoid automatically normalizing names or replacing invalid bytes when preserving source data is required. Reprocess affected records from authoritative input if available.

## 10. Solved problems

### Problem 1 — Assemble a bounded notification summary

**Statement:** Given non-null ASCII recipient IDs, join them with a comma. Each ID must match `[A-Za-z0-9_-]{1,64}`. Preserve ordering and duplicates. Reject output longer than a supplied nonnegative character limit. Empty input produces an empty string. Because the grammar is ASCII, output character count equals UTF-8 byte count. This is not a general CSV writer.

**Approach:** Validate each value; compute the incremental length using long arithmetic to avoid overflow; append only after checking the limit. Avoid repeated concatenation and avoid constructing the entire output before enforcing limits.

**Complete runnable solution — BoundedSummary.java (Java 8-compatible):**

```java
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public class BoundedSummary {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    static String join(List<String> ids, int limit) {
        Objects.requireNonNull(ids, "ids");
        if (limit < 0) throw new IllegalArgumentException("negative limit");
        StringBuilder out = new StringBuilder(Math.min(limit, 256));
        for (String id : ids) {
            if (id == null || id.length() > 64 || !ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid recipient ID");
            long next = (long) out.length() + (out.length() == 0 ? 0 : 1) + id.length();
            if (next > limit) throw new IllegalArgumentException("summary too long");
            if (out.length() != 0) out.append(',');
            out.append(id);
        }
        return out.toString();
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static void rejects(Runnable task) {
        try { task.run(); throw new AssertionError("expected rejection"); }
        catch (IllegalArgumentException expected) { }
    }
    public static void main(String[] args) {
        check(join(Arrays.asList("a", "bb", "a"), 6).equals("a,bb,a"));
        check(join(Collections.emptyList(), 0).isEmpty());
        rejects(() -> join(Arrays.asList("a", "bb", "a"), 5));
        rejects(() -> join(Arrays.asList("a,b"), 10));
        rejects(() -> join(Arrays.asList("a", null), 10));
        rejects(() -> join(Collections.emptyList(), -1));
        System.out.println(join(Arrays.asList("a", "bb", "a"), 6));
    }
}
```

Expected output: `a,bb,a`.

Walkthrough: append a (length 1), then comma and bb (length 4), then comma and a (length 6). A limit of 5 rejects the last append. Every valid ID is nonempty, so builder length zero reliably marks the first element. The input list is assumed stable during iteration. For production use, also enforce input count and request-size limits before processing; a character limit alone does not bound the cost of receiving the original request.

**Complexity:** Let n be IDs and L be output length. Validation is bounded per ID by the grammar and length check; assembly is amortized O(n + L) time, O(L) auxiliary builder storage and O(L) returned output. On rejection, only the accepted prefix has been appended. For huge output prefer a streaming API with an explicit partial-output contract.

### Problem 2 — Truncate text without splitting a surrogate pair

**Statement:** Return the longest prefix containing at most k Unicode code points. Null input is rejected and negative k is invalid. Reject malformed UTF-16 anywhere in the original input, even after the returned prefix. No grapheme or UTF-8 byte-limit guarantee is required.

**Approach:** Scan code units once, validate surrogate structure and record the end offset after the first k complete code points. Continue scanning to validate the remaining input. Use substring only at the recorded boundary.

**Complete runnable solution — CodePointPrefix.java (Java 8-compatible):**

```java
import java.util.Objects;

public class CodePointPrefix {
    static String prefix(String input, int k) {
        Objects.requireNonNull(input, "input");
        if (k < 0) throw new IllegalArgumentException("negative limit");
        int i = 0, count = 0, end = 0;
        while (i < input.length()) {
            char c = input.charAt(i++);
            if (Character.isHighSurrogate(c)) {
                if (i == input.length() || !Character.isLowSurrogate(input.charAt(i)))
                    throw new IllegalArgumentException("unpaired high surrogate");
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("unpaired low surrogate");
            }
            if (++count <= k) end = i;
        }
        return input.substring(0, end);
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static void rejects(Runnable task) {
        try { task.run(); throw new AssertionError("expected rejection"); }
        catch (IllegalArgumentException expected) { }
    }
    public static void main(String[] args) {
        String emoji = "\uD83D\uDE00";
        check(prefix("A" + emoji + "B", 2).equals("A" + emoji));
        check(prefix(emoji, 0).isEmpty());
        check(prefix("abc", 10).equals("abc"));
        check(prefix("", 1).isEmpty());
        check(prefix("e\u0301", 1).equals("e")); // not grapheme-safe
        rejects(() -> prefix("A\uD800", 1));
        rejects(() -> prefix("\uDC00", 0));
        rejects(() -> prefix("abc", -1));
        System.out.println("code-point prefix checks passed");
    }
}
```

Expected output: `code-point prefix checks passed`.

Walkthrough: for A + emoji + B, offsets advance 1, 3, 4; k=2 records offset 3, preserving the surrogate pair. A combining mark may still be split from its base letter; this is intentionally a code-point contract. If well-formed input is guaranteed elsewhere, `offsetByCodePoints` with a bounded count can simplify the implementation. Standard code-point iteration treats isolated surrogates as individual values, so it does not independently satisfy strict validation.

**Complexity:** O(m) time for m input code units (full validation), O(1) auxiliary storage excluding returned text; output storage O(p) for p returned code units on typical modern HotSpot substring implementations. For a byte-length limit, encode or count UTF-8 bytes under an explicit malformed-input policy instead. Tests cover empty, zero, oversized limit, supplementary character, malformed tail and negative limit.

### Problem 3 — Preserve resource failures and interrupted cancellation

**Statement:** An import adapter acquires an owned resource, reads its payload, and closes it. Read failures may be IOException or InterruptedException; close may fail with IOException. Translate I/O failures into a domain exception with the original cause; propagate interruption. Verify close runs after read failure, after success, and when cancellation occurs. Preserve suppressed close failures.

**Complete runnable solution — ImportBoundary.java (Java 8-compatible):**

```java
import java.io.IOException;
import java.util.Objects;

public class ImportBoundary {
    interface Source extends AutoCloseable {
        String read() throws IOException, InterruptedException;
        void close() throws IOException;
    }
    interface Factory { Source open() throws IOException; }
    static final class ImportFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ImportFailure(IOException cause) { super("Import I/O failed", cause); }
    }
    static String load(Factory factory) throws InterruptedException {
        Objects.requireNonNull(factory);
        try (Source source = Objects.requireNonNull(factory.open())) {
            return source.read();
        } catch (IOException e) {
            throw new ImportFailure(e);
        }
    }
    static class FakeSource implements Source {
        final int mode;
        final boolean closeFails;
        boolean closed;
        FakeSource(int mode, boolean closeFails) {
            this.mode = mode; this.closeFails = closeFails;
        }
        public String read() throws IOException, InterruptedException {
            if (mode == 1) throw new IOException("read failed");
            if (mode == 2) throw new InterruptedException("cancelled");
            return "booking-42";
        }
        public void close() throws IOException {
            closed = true;
            if (closeFails) throw new IOException("close failed");
        }
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws InterruptedException {
        FakeSource good = new FakeSource(0, false);
        check(load(() -> good).equals("booking-42") && good.closed);
        FakeSource failed = new FakeSource(1, true);
        try {
            load(() -> failed); throw new AssertionError("expected failure");
        } catch (ImportFailure e) {
            check(failed.closed);
            check(e.getCause().getMessage().equals("read failed"));
            check(e.getCause().getSuppressed().length == 1);
            check(e.getCause().getSuppressed()[0].getMessage().equals("close failed"));
        }
        FakeSource closeOnly = new FakeSource(0, true);
        try {
            load(() -> closeOnly); throw new AssertionError("expected close failure");
        } catch (ImportFailure e) {
            check(closeOnly.closed && e.getCause().getMessage().equals("close failed"));
        }
        FakeSource cancelled = new FakeSource(2, true);
        try {
            load(() -> cancelled); throw new AssertionError("expected interruption");
        } catch (InterruptedException e) {
            check(cancelled.closed && e.getSuppressed().length == 1);
        }
        try {
            load(() -> { throw new IOException("open failed"); });
            throw new AssertionError("expected acquisition failure");
        } catch (ImportFailure e) {
            check(e.getCause().getMessage().equals("open failed"));
        }
        System.out.println("import boundary checks passed");
    }
}
```

Expected output: `import boundary checks passed`.

**Why it works:** The TWR owns the opened Source. If read fails, close still executes, and any close IOException is suppressed on the read exception. The adapter catches only IOException, so cancellation is not converted into a generic retryable error. In the close-only failure case, the pending return is superseded by the close failure. Acquisition failure is translated too; a factory that fails partway through construction owns its own partial cleanup. The tests intentionally simulate interruption rather than actually interrupt a running thread; real blocking integration tests should additionally verify cancellation and interrupt status policy.

**Complexity:** Constant adapter control-flow overhead and resource references, excluding source read/close cost, payload storage and exception stack capture. A real importer should cap payload size and use streaming, transactional or idempotent processing where appropriate. This solution does not implement retries or durable import state.

## 11. Quick revision cheat sheet

| Interview trigger | Recall |
|---|---|
| Literal vs runtime string | Constant expressions interned; content equality for business values |
| `final StringBuilder` | Reference final, contents mutable |
| `length()` | UTF-16 code units, not glyphs |
| Java 9 storage | Compact Strings: Latin-1 or UTF-16 backing bytes |
| Java 9 concatenation | javac typically uses invokedynamic; inspect bytecode |
| Loop concatenation | Potential quadratic prefix copying; local builder |
| Default charset | Explicit UTF-8 or negotiated encoding; JDK 18 changed default |
| `split` | Regex, default drops trailing empties |
| `throw` / `throws` | Abrupt control transfer / declared exception contract |
| Checked exception | Compiler handling/declaration obligation |
| `finally` | Normally runs; return/throw can mask prior result |
| TWR | Close reverse order; preserve suppressed failures |
| Cause vs suppressed | Translation origin vs additional failure |
| InterruptedException | Propagate or restore interrupt flag when translating |
| Spring rollback | Unchecked default; configure checked rules deliberately |
| Payment timeout | Unknown outcome, not necessarily failed charge |

**Interview-ready talking points:** distinguish API guarantees from HotSpot implementations; choose string units based on protocol rather than assumptions; explain cumulative allocation versus retained heap; preserve exception causes and suppression; classify retry safety by business side effects; own resources explicitly; never leak internal diagnostics into a public API.

## 12. Official references

Primary sources for further reading (Java SE 21 baseline unless noted):

1. [JLS §3.10.5 — String literals](https://docs.oracle.com/javase/specs/jls/se21/html/jls-3.html#jls-3.10.5).
2. [JLS §15.18.1 — String concatenation](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.18.1).
3. [JLS §15.29 — Constant expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.29).
4. [JLS chapter 11 — Exceptions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html).
5. [JLS §14.20.3 — Try-with-resources](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.20.3).
6. [JVMS §2.10 — Exceptions](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.10).
7. [String API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html).
8. [StringBuilder API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/StringBuilder.html).
9. [StringBuffer API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/StringBuffer.html).
10. [Throwable API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Throwable.html).
11. [AutoCloseable API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/AutoCloseable.html).
12. [CharsetDecoder API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/charset/CharsetDecoder.html).
13. [JEP 254 — Compact Strings](https://openjdk.org/jeps/254).
14. [JEP 280 — Indify String Concatenation](https://openjdk.org/jeps/280).
15. [JEP 213 — Milling Project Coin](https://openjdk.org/jeps/213).
16. [JEP 358 — Helpful NullPointerExceptions](https://openjdk.org/jeps/358).
17. [JEP 378 — Text Blocks](https://openjdk.org/jeps/378).
18. [JEP 400 — UTF-8 by Default](https://openjdk.org/jeps/400).
19. [JEP 441 — Pattern Matching for switch](https://openjdk.org/jeps/441).
20. [Spring Framework 6.2 — Rolling back a declarative transaction](https://docs.spring.io/spring-framework/reference/6.2/data-access/transaction/declarative/rolling-back.html).
21. [Spring Framework 6.2 — Error responses](https://docs.spring.io/spring-framework/reference/6.2/web/webmvc/mvc-ann-rest-exceptions.html).

Core String, Throwable, exception and TWR rules were cross-checked against the official Java SE 21 HTML specification/API pages. Additional references are provided for further study; not every linked page was individually opened.

## Java 25 LTS addendum

### String templates and deliberately ignored exceptions

String templates appeared as previews in Java 21 and 22 and were withdrawn in Java 23. **Java 25 has no STR template processor.** For simple display text use concatenation or a format string. For protocol output specify a locale when formatting numbers. For SQL bind parameters instead of inserting values into formatted text.

Java 22 finalized unnamed variables and patterns. An unnamed catch parameter `_` tells the reader that a particular exception's details are intentionally unused. The catch still handles the declared exception type. It does not suppress exceptions automatically.

**Run on JDK 25** · Save as `Parse25.java` and run `java Parse25.java`.

```java
import java.util.Locale;
import java.util.OptionalInt;

public class Parse25 {
    static OptionalInt parse(String input) {
        if (input == null) return OptionalInt.empty();
        try {
            return OptionalInt.of(Integer.parseInt(input.strip()));
        } catch (NumberFormatException _) {
            return OptionalInt.empty();
        }
    }

    public static void main(String[] args) {
        if (parse("2147483648").isPresent() || parse(null).isPresent())
            throw new AssertionError();
        int value = parse(" 0 ").orElseThrow();
        System.out.println(String.format(Locale.ROOT, "count=%d", value));
    }
}
```

Expected output is `count=0`. Zero is a valid result. Missing, malformed and out-of-range values all become empty here because the caller only needs to know whether a usable integer exists. If an import must explain why a row failed, preserve the exception as a cause or return a classified error with the row number.

**Interview check.** Should every unused catch parameter become an underscore? First decide whether discarding the evidence is correct. A timeout during a payment call can leave its outcome unknown. Keep the original failure and reconcile it. The unnamed parameter merely documents a decision.

See [the Java 22 and 23 language changes](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html) and [Java 25 String formatting](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/String.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · A02](A02-oop-and-object-contracts.md) · [Next · A04](A04-generics-and-type-system.md)

- A03 generated; reading completion unconfirmed.
- A01 and A02 previously generated; reading completion unconfirmed.
- Next recommended chapter: **A04 — Generics and type system** (P0), covering bounds, wildcards, PECS, invariance, erasure, generic methods, raw types and heap pollution.
- `NEXT` generates A04 without marking A03 read. `READ AND NEXT` confirms A03 read and generates A04. No assessment is required.

**Verification record:** All 6 standalone programs (StringMechanics, ResourceDemo, PaymentBoundary, BoundedSummary, CodePointPrefix, ImportBoundary) compiled and executed successfully with OpenJDK 21.0.12.1; their embedded checks passed. 5 also compiled with `javac --release 8`, but native Java 8 execution was not performed. Illustrative Spring integration, diagnostic commands, Mermaid rendering and real provider/file/network integrations were not tested. No performance benchmark was conducted.
