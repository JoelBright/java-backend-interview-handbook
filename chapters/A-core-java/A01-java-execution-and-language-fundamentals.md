# A01 — Java execution and language fundamentals

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Compact source files and application entry points. The original examples retain their stated release targets.

## 1. Chapter metadata and learning objectives

| Field | Value |
|---|---|
| Module | A — Core Java and language foundations |
| Priority | P0 — Essential |
| Audience | Senior Backend Engineer, Technical Lead, Solution Architect |
| Prerequisites | Basic programming and familiarity with Java methods and classes |
| Baseline | Java 21 LTS; Java 8 comparisons |
| Dependencies | JDK only; no Spring or third-party libraries required |
| Progress | Generated; reading not yet confirmed |

After reading this chapter you should be able to explain the journey from source code to execution, distinguish language guarantees from JVM implementation choices, reason about values and references, predict initialization order, identify numeric and boxing bugs, and diagnose common runtime compatibility failures. The examples use fictional payment, booking and notification applications, not claims about your employment history.

## 2. Executive overview

Java is a statically typed language with a managed runtime. Source code expresses types and behavior; the compiler checks language rules and normally emits JVM bytecode; a JVM loads and executes that bytecode. In a typical HotSpot runtime, interpretation and adaptive compilation cooperate to execute programs efficiently. Garbage collection manages unreachable objects, but does not manage every external resource or prevent retention bugs.

A useful mental model has three layers:

- **Language:** what a Java program means (types, evaluation, assignment, initialization).
- **Virtual machine:** the abstract execution model and class-file format.
- **Implementation:** concrete choices such as HotSpot's JIT compiler, garbage collector and native memory layout.

Interviewers ask these questions because misunderstanding fundamentals produces real defects: lost updates to payment amounts, null unboxing, incorrect identity comparisons, initialization failures and deployments compiled for an incompatible runtime. Senior answers connect rules to production consequences rather than simply memorizing definitions.

## 3. Fundamentals

### 3.1 JDK, JRE and JVM

| Term | Responsibility | Examples |
|---|---|---|
| JDK | Development tools plus a runtime | `javac`, `java`, `javap`, `jar`, `jcmd` |
| JRE | Conceptual runtime environment: JVM and runtime libraries/support | Runs compiled Java applications |
| JVM | Executes the JVM instruction set and provides runtime services | HotSpot, OpenJ9 |

In Java 8, separately distributed JRE installations were common. Modern JDK distributions use modular runtime images; do not assume a separate `jre/` directory or standalone JRE download exists. Java 9 introduced modules and `jlink` for constructing runtime images. A JDK is appropriate for development and diagnostics; a tailored runtime image may reduce deployment footprint but must contain all required modules.

Bytecode portability is conditional: the target JVM must support the class-file version, necessary libraries and modules; native libraries and operating-system assumptions can still constrain portability. Java source compatibility, binary compatibility and behavioral compatibility are different concerns.

### 3.2 Primitive and reference types

| Primitive | Width or meaning | Field default | Wrapper |
|---|---|---|---|
| byte | 8-bit signed | 0 | Byte |
| short | 16-bit signed | 0 | Short |
| int | 32-bit signed | 0 | Integer |
| long | 64-bit signed | 0L | Long |
| float | IEEE 754 binary32 | 0.0f | Float |
| double | IEEE 754 binary64 | 0.0d | Double |
| char | 16-bit unsigned UTF-16 code unit | '\u0000' | Character |
| boolean | true/false; no language-defined storage width | false | Boolean |

A reference variable contains a reference value or `null`, not the object itself. References can alias the same object. Java does not expose references as arithmetic memory addresses. Arrays are objects, even arrays of primitives. Reference fields and array elements default to null; primitive fields and array elements receive their type's default. Local variables must be definitely assigned before use.

An `int` ranges from -2^31 through 2^31-1; a `long` ranges from -2^63 through 2^63-1. A `char` is not necessarily a complete Unicode character: supplementary code points require two UTF-16 code units.

### 3.3 Numeric conversions and arithmetic

Widening conversions are often implicit (`int` to `long`), while narrowing generally requires a cast. Widening to floating point can lose precision (`long` to `double`). Arithmetic on `byte`, `short` and `char` usually promotes operands to `int`; compound assignments include an implicit conversion back to the left-hand type.

```java
// Illustrative statements inside a method
byte b = 127;
b += 1;                      // -128, narrowing after addition
long wrong = 100_000 * 100_000; // int multiplication overflows first
long right = 100_000L * 100_000; // 10_000_000_000
int quotient = 5 / 2;         // 2, truncates toward zero
 double fraction = 5 / 2.0;   // 2.5
```

Integer arithmetic ordinarily wraps on overflow. Use `Math.addExact`, `subtractExact` and `multiplyExact` when overflow is a business error. Integer division by zero throws `ArithmeticException`; floating-point division can produce infinity or NaN. Floating point is not appropriate for exact decimal accounting: use integer minor units with explicit currency/scale rules or `BigDecimal` constructed from a decimal string with deliberate rounding rules.

### 3.4 Assignment and pass-by-value

Java always passes arguments by value. For primitives, the copied value is the primitive itself. For objects, the copied value is a reference. Mutating the object via that copy can be visible to the caller; reassigning the parameter cannot replace the caller's variable.

```mermaid
flowchart LR
    A[Caller variable] --> O[Booking object]
    B[Parameter copy] --> O
    B -. reassign parameter .-> N[New booking object]
```

Returning a replacement value is the usual approach for immutable objects. Passing a mutable holder to emulate an output parameter is possible but obscures ownership; use a return value or result object instead. Object references are not pass-by-reference parameters in the C++ sense.

### 3.5 Scope, lifetime and access

- Local variables have lexical scope within their declaring block, subject to definite-assignment rules. Parameters are local to the method invocation.
- Instance fields belong to an object; static fields belong to the class identity (including defining class loader).
- A local variable can shadow a field; `this.amount = amount` disambiguates instance field and parameter.
- Scope determines where a name can be used; lifetime and reachability determine how long a value or object remains available. An object returned from a method can outlive its local reference.
- `private`, package access, `protected`, and `public` control accessibility, not object lifetime or thread safety. Outside its package, protected instance access by a subclass has additional receiver restrictions.
- Lambdas may capture local variables that are final or effectively final; they can still mutate a captured mutable object.

### 3.6 static and final

| Construct | Meaning | Does not imply |
|---|---|---|
| static field | Shared by instances of the same loaded class | Atomicity or cluster-wide state |
| static method | Invoked without an instance receiver | Pure or thread-safe behavior |
| final variable | Assigned once under definite-assignment rules | Deep immutability of referent |
| final method | Cannot be overridden | No side effects |
| final class | Cannot be subclassed | Immutable objects |

```java
// Illustrative: final reference, mutable object
final java.util.List<String> channels = new java.util.ArrayList<>();
channels.add("EMAIL"); // legal
// channels = new java.util.ArrayList<>(); // compile-time error
```

A constant variable is a final primitive or String initialized with a constant expression. A `static final` object reference is not automatically a compile-time constant. Clients may embed constant values in their bytecode, so updating a library constant may require recompiling downstream clients. Static mutable state also introduces shared-state and class-loader lifetime concerns.

### 3.7 Wrappers and autoboxing

Boxing converts a primitive to a wrapper reference; unboxing extracts its primitive value. Generic type arguments must be reference types (`List<Integer>`, not `List<int>`). Wrappers are immutable but can be null.

```java
Integer a = 127, b = 127;
Integer c = 128, d = 128;
System.out.println(a == b);      // true for these constant values
System.out.println(c == d);      // typically false; do not depend on it
System.out.println(c.equals(d)); // true
Integer absent = null;
// int n = absent;              // NullPointerException
```

For boxing constant integral values in the specified small range (-128 to 127 for relevant integer types), and certain boolean/char values, identity is guaranteed by the language; implementations may cache more. `Integer.valueOf` guarantees caching -128 through 127. Compare numeric wrapper values with `equals` or null-safe `Objects.equals`, not identity. `Integer.equals(Long)` returns false even for numerically equal values because wrapper types differ. Mixed wrapper/primitive comparisons can unbox and therefore throw on null.

Overload resolution can also surprise: `List<Integer>.remove(1)` removes the element at index 1, whereas `remove(Integer.valueOf(1))` removes the first occurrence of the value 1. Prefer explicit intent.

## 4. Internal mechanics and execution flow

### 4.1 From source to running program

```mermaid
flowchart TD
    S[Java source files] --> C[javac: parse, type-check, generate]
    C --> B[Class files / JAR]
    B --> L[Class loading]
    L --> V[Link: verify, prepare, resolve as needed]
    V --> I[Initialize class on active use]
    I --> E[Execute main / methods]
    E --> P[HotSpot interpreter and profiling]
    P --> J[JIT compilation of selected hot code]
    J --> M[Native machine execution]
    E -. allocations .-> H[Managed heap and GC]
```

Conceptual diagram, not a mandatory timeline for every method. Resolution can be deferred. JVM implementations need not use an interpreter/JIT combination.

A class file contains version information, a constant pool, class and member declarations and attributes such as method bytecode. Class loading locates or defines a class; verification checks structural and bytecode constraints; preparation creates static storage and establishes default values (constant fields have special handling); resolution turns symbolic references into runtime references as needed. Initialization executes static initializers and static field initialization in the specified order. Execution triggers further class loading as required.

HotSpot commonly uses tiered compilation: profiling guides compilation decisions, and speculative optimizations can be undone through deoptimization if assumptions fail. This makes cold-start performance different from steady-state performance. Do not infer throughput from one wall-clock loop.

### 4.2 Stack, heap and runtime areas

```mermaid
flowchart LR
    subgraph T1[Thread 1 logical JVM stack]
      F1[main frame] --> F2[charge frame: locals and operand stack]
    end
    subgraph T2[Thread 2 logical JVM stack]
      F3[worker frame]
    end
    F2 --> H[Shared heap: objects and arrays]
    F3 --> H
    F2 -. symbolic references .-> M[Shared method area / class metadata]
```

Each JVM thread has a logical stack of frames. A frame contains local variable slots, an operand stack and information needed for linking and returns. Each thread also has a program counter for JVM execution; native method stacks may be used. The heap is the logical allocation area for objects and arrays. The method area holds per-class structures and runtime constant pools; HotSpot uses native Metaspace for much class metadata. The exact physical placement of fields, references and optimized objects is not prescribed by the language. Escape analysis may permit scalar replacement and eliminate allocations; do not claim every local primitive always lives on a physical stack or that every object must physically exist on a heap after optimization.

A returned method frame is no longer active, but referenced objects may survive if reachable. Deep recursion may exhaust a stack (`StackOverflowError`); allocation failure can produce `OutOfMemoryError`. GC does not close sockets, files or database connections automatically in a timely manner: use explicit lifecycle management and try-with-resources.

### 4.3 Initialization order

The sequence below uses Java 21 rules. For code before an explicit superclass invocation, see [Java 25 constructor prologues](A02-oop-and-object-contracts.md#java-25-lts-addendum).

For the ordinary class hierarchy used here (excluding special interface rules):

1. Load/link classes as necessary; static storage gets defaults during preparation.
2. Initialize the superclass before the subclass on first active use; execute each class's static field initializers and static blocks in textual order, subject to constant-variable rules.
3. Allocate an instance and default-initialize all its instance fields.
4. Run superclass construction, followed by subclass instance field initializers and instance blocks in textual order, then the remaining subclass constructor body. A `this(...)` constructor chain delegates before the remaining body and does not rerun instance initializers for each constructor.

```mermaid
sequenceDiagram
    participant M as main
    participant P as Parent
    participant C as Child
    M->>P: First active use via Child
    P->>P: Static initialization
    P->>C: Child static initialization follows
    M->>C: new Child()
    C->>P: super()
    P->>P: Instance initializers then constructor body
    P-->>C: return
    C->>C: Instance initializers then constructor body
    C-->>M: reference
```

Reading a compile-time constant or forming `SomeClass.class` need not initialize that class. Calling a declared static method, writing a static field, reading a nonconstant static field or creating an instance generally triggers initialization of the relevant declaring class. Certain default-method superinterfaces are initialized as well; initializing an interface does not in general initialize all its superinterfaces. The JVM coordinates class initialization between threads. A failing initializer can leave a class erroneous: the first use may report `ExceptionInInitializerError` (if a non-Error throwable escaped), and later attempts may report `NoClassDefFoundError`.

## 5. Implementation examples

All complete Java blocks below use a separate file named for the public class. No Maven, Spring configuration or external dependencies are needed. The classic main signature works in Java 8 and 21; no preview feature is required. Expected outputs are provided. See verification note at the end.

### 5.1 Minimal example: inspect bytecode

**Runnable — ExecutionDemo.java**

```java
public class ExecutionDemo {
    static int add(int a, int b) {
        return a + b;
    }
    public static void main(String[] args) {
        System.out.println(add(20, 22));
    }
}
```

```bash
java -version
javac -version
javac ExecutionDemo.java
java ExecutionDemo
javap -c -p ExecutionDemo
javap -verbose ExecutionDemo
```

Expected output: `42`. In the disassembly of `add`, expect `iload_0`, `iload_1`, `iadd`, `ireturn`: two local values are pushed onto the operand stack, added, and returned. The actual printed offsets and constant-pool details depend on compiler output. Java 21 class files have major version 65; Java 8 uses 52.

Java 21 also supports `java ExecutionDemo.java` (source-file mode introduced in Java 11); it compiles in memory and launches the program. For Java 8, use separate compilation and execution. Java 21 source-file mode is not a substitute for a multi-module build and dependency management.

To build compatible bytecode and restrict platform API usage from JDK 21:

```bash
mkdir -p out8
javac --release 8 -d out8 ExecutionDemo.java
javap -verbose -classpath out8 ExecutionDemo
java -cp out8 ExecutionDemo
```

`--release` was introduced in Java 9. The target runtime and third-party dependencies must also be compatible; testing on a real Java 8 runtime is still necessary for a Java 8 deployment. `-source`/`-target` alone do not ensure newer APIs are avoided.

### 5.2 Minimal example: copying values

**Runnable — ReferenceDemo.java**

```java
public class ReferenceDemo {
    static class Booking {
        int seats;
        Booking(int seats) { this.seats = seats; }
    }
    static void change(int n, Booking booking) {
        n = 10;
        booking.seats = 3;
        booking = new Booking(99);
        booking.seats = 100;
    }
    public static void main(String[] args) {
        int n = 1;
        Booking booking = new Booking(2);
        change(n, booking);
        System.out.println(n + ":" + booking.seats);
    }
}
```

Expected: `1:3`. The first assignment changes only the local primitive. The field write affects the shared booking. The new object is referenced by the parameter, not by the caller. The final field write therefore does not affect the original object. This example is intentionally mutable; concurrent booking updates need a database or concurrency control strategy, covered later.

### 5.3 Production-oriented example: payment amount value object

A payment boundary should reject missing currency, negative amounts, currency mismatches and overflow. Use a single canonical representation internally. Here the representation is nonnegative integer minor units for currencies with a separately defined scale; conversion from a decimal input and external provider integration are outside this example. Zero is permitted for this amount type, though charging zero may be rejected by a service policy.

**Runnable — PaymentAmountDemo.java** (Java 21; record is final since Java 16.)

```java
import java.util.Currency;
import java.util.Objects;

public class PaymentAmountDemo {
    record Money(Currency currency, long minorUnits) {
        Money {
            Objects.requireNonNull(currency, "currency");
            if (minorUnits < 0) {
                throw new IllegalArgumentException("negative amount");
            }
        }
        Money plus(Money other) {
            Objects.requireNonNull(other, "other");
            if (!currency.equals(other.currency)) {
                throw new IllegalArgumentException("currency mismatch");
            }
            return new Money(currency,
                    Math.addExact(minorUnits, other.minorUnits));
        }
    }
    public static void main(String[] args) {
        var inr = Currency.getInstance("INR");
        var original = new Money(inr, 10_000);
        var fee = new Money(inr, 250);
        var total = original.plus(fee);
        System.out.println(total.currency() + " " + total.minorUnits());
        System.out.println(original.minorUnits());
        check(total.minorUnits() == 10_250);
        check(original.minorUnits() == 10_000);
        check(original.plus(new Money(inr, 0)).equals(original));
        expect(IllegalArgumentException.class, () -> new Money(inr, -1));
        expect(NullPointerException.class, () -> new Money(null, 0));
        expect(IllegalArgumentException.class,
                () -> original.plus(new Money(Currency.getInstance("USD"), 1)));
        expect(ArithmeticException.class,
                () -> new Money(inr, Long.MAX_VALUE).plus(fee));
        System.out.println("All checks passed");
    }
    static void check(boolean condition) {
        if (!condition) throw new AssertionError("check failed");
    }
    static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
```

Run `java PaymentAmountDemo.java`. Expected:

```text
INR 10250
10000
All checks passed
```

Why it works: construction centralizes invariants; the record components are final and their types are immutable; addition creates a new value rather than mutating the original. Overflow is detected rather than silently wrapping. Currency comparison prevents accidental addition of incompatible units. The operation is O(1) time and O(1) space for fixed-width values, creating one result object logically. `var` infers a static type at compile time; it is not dynamic typing.

**Java 8 comparison:** replace the record with a final class, private final fields, validating constructor, accessors, and explicit `equals`, `hashCode`, and `toString`; replace `var` with explicit types. `Math.addExact` is available in Java 8. Records do not automatically make mutable components immutable (defensive copies would be required). This is a domain value example, not a complete payment service: provider rounding, currency-specific scale, idempotency, accounting ledger and concurrency are separate concerns.

### 5.4 Java 8 to Java 21 at a glance

| Feature | Release | Relevance |
|---|---|---|
| Lambdas, streams | 8 | Functional operations; boxing costs matter |
| Modules and jlink | 9 | Explicit runtime dependencies and tailored images |
| Local variable type inference (`var`) | 10 | Less repetition; static type remains |
| Single-file source launcher | 11 | Run small examples without manual compilation |
| Switch expressions | 14 | Expression results; safer branching |
| Records | 16 | Concise value-oriented data carriers |
| Sealed classes | 17 | Restrict permitted subclasses |
| Record patterns, pattern matching for switch | 21 | Destructuring and type-aware branching |
| Virtual threads | 21 | Scalable blocking I/O; not faster CPU computation |

These are final-feature release versions, not claims about professional experience with intermediate JDKs. Java 21 also has preview features; none are required here. Spring Boot 3.x / Spring Framework 6.x require Java 17 or newer; Java 8 examples in this chapter are standalone, not Boot 3 applications. A07 covers evolution in depth.

## 6. Alternatives and trade-offs

| Choice | Prefer when | Limitations |
|---|---|---|
| Primitive long | Required numeric values, counters, minor units | No null; overflow; not a currency model by itself |
| Wrapper Long | Nullable boundary or generic collections | Null unboxing, identity traps, allocation/indirection |
| BigDecimal | Exact decimal operations and explicit rounding | Scale-sensitive equals; higher cost; rounding policy required |
| Mutable object | Controlled local accumulation or lifecycle entity | Aliasing, ownership and thread-safety concerns |
| Immutable value | Shared domain values, safe reasoning, snapshots | May create extra objects; deep immutability must be designed |
| Static utility method | Stateless deterministic operation | Harder to substitute external dependencies if static coupling grows |
| Instance service | Dependency injection and explicit lifecycle | Requires object construction and configuration |
| Full JDK image | Development and diagnostic flexibility | Larger deployment footprint |
| Tailored runtime | Controlled production footprint | Missing modules/tools can complicate troubleshooting |

Avoid universal rules such as “primitives are always faster” or “static methods are always bad.” Profile allocation-sensitive paths and choose domain semantics first. For many service operations, database/network latency dominates language-level micro-optimizations.

## 7. Production considerations and troubleshooting

### 7.1 Diagnostic playbook

| Symptom | Likely cause | Evidence and action |
|---|---|---|
| UnsupportedClassVersionError | Compiled for newer Java than runtime | Compare `java -version`, build target and `javap -verbose`; align build/runtime and dependency targets |
| ClassNotFoundException | Explicit class-loading request cannot find class | Inspect classpath/module path and packaged dependencies |
| NoClassDefFoundError | Missing runtime definition or previous initialization failure | Inspect full exception chain and earliest startup logs; inspect artifact contents |
| NoSuchMethodError | Runtime binary incompatibility | Inspect dependency tree, duplicate versions and actual loaded JARs |
| NullPointerException during arithmetic | Nullable wrapper was unboxed | Locate field/DTO origin; validate required values or define explicit null policy |
| Incorrect negative monetary total | Numeric overflow | Reproduce at bounds; use exact arithmetic and reject invalid amounts |
| StackOverflowError | Recursion or recursive object traversal | Examine repeated frames; fix termination or use iterative traversal |
| OutOfMemoryError | Heap, native memory or another exhausted resource | Inspect exact error detail, GC logs and memory limits; gather evidence before tuning |

Useful commands (run against the appropriate environment and with authorization):

```bash
java -version
javac -version
jar tf application.jar
javap -verbose -classpath out8 ExecutionDemo
# Java 21 class loading and initialization logs
java -Xlog:class+load=info,class+init=info ExecutionDemo
# Running JVM diagnostics, if jcmd and attach permissions are available
jcmd -l
jcmd <pid> VM.version
jcmd <pid> VM.command_line
```

Replace `<pid>` with a real process ID. In containers, inspect the actual runtime image, not only the developer workstation. On Java 8, `-verbose:class` is a portable starting point for class loading logs. Maven projects can use `mvn dependency:tree` and inspect the effective POM. Never dump customer data or secrets into logs; heap dumps may contain sensitive material and require restricted handling. Diagnostic actions can affect performance.

### 7.2 Concurrency and lifecycle

A static counter is shared within one loaded class, not across pods; `count++` is a read-modify-write operation, not atomic. A final reference does not make the referred object thread-safe. For process-local atomic counts use appropriate atomic classes; for distributed business identifiers and durable booking state use a database-backed or other explicitly coordinated design. Class initialization provides synchronization for publication of initialized static state, but it cannot make arbitrary subsequent mutation safe. Avoid leaking `this` during construction and calling overridable methods from constructors.

### 7.3 Anti-patterns and better approaches

- Comparing boxed IDs using `==`: use value equality with explicit null handling.
- Using `double` for currency totals: use minor units or explicit decimal arithmetic.
- Treating `null` as zero without a domain decision: validate required fields; model optional values at the boundary.
- Static initialization that calls remote services: make startup dependencies explicit, time-bounded and observable; use managed lifecycle/readiness in Spring.
- Static mutable caches without bounds: define eviction and concurrency policies; consider lifecycle and tenant isolation.
- Relying on a local JDK version while CI/container uses another: pin toolchain and runtime versions and exercise deployment artifacts in CI.
- Benchmarking cold loops with `System.currentTimeMillis`: use a proper benchmark such as JMH for microbenchmarks and realistic load tests for service performance.

## 8. Interview questions and answers

### Q1. What is the difference between JDK, JRE and JVM?
The JVM executes class files and provides the abstract runtime. The runtime environment includes a JVM plus libraries and supporting components. The JDK includes that environment and development tools. Modern modular JDK distributions do not necessarily ship a separate JRE directory. A deployment can use a compatible tailored runtime while development uses the full JDK.

### Q2. Is Java compiled or interpreted?
Both descriptions can apply at different layers. `javac` compiles source to bytecode. A JVM executes it; HotSpot commonly interprets and adaptively compiles hot code into machine instructions. The JVM specification does not require a specific execution engine. This distinction explains portability, warm-up and why optimization behavior can differ across implementations.

### Q3. Is Java pass-by-reference?
No. Every method argument is passed by value. An object argument copies a reference, so both variables may refer to the same object. Mutation through the reference can affect shared state; assigning a different reference to the parameter does not change the caller's variable. Returning a new value is the normal way to replace an immutable value.

### Q4. Where are primitives and objects stored?
At the abstract JVM level, frames contain locals and operand stacks, and the heap contains objects and arrays. Primitive values can be instance fields or array elements, not only locals; references can likewise be fields. Optimizations may eliminate physical allocations. Avoid equating Java variable type with a universal physical memory location.

### Q5. What is the difference between a static and instance member?
Instance members operate on a particular object; static members are associated with a loaded class identity. Static methods have no `this`, and static method hiding is not dynamic instance overriding. A static field may be shared among threads but is not necessarily thread-safe or globally shared across replicas.

### Q6. Does final mean immutable?
No. A final variable cannot be reassigned once initialized, but a final reference may point to mutable data. A final class prevents subclassing and a final method prevents overriding. Immutability also requires controlling state changes and defensive copying of mutable components. Final-field memory semantics matter for safe construction, discussed in B03.

### Q7. Why can two Integers compare differently using ==?
For two wrapper references, `==` compares reference identity. Boxing and factory caching can reuse small integer objects; values outside the guaranteed range may or may not share references. Use `equals` or `Objects.equals` for value equality. Mixed primitive/wrapper comparisons may unbox, which throws if the wrapper is null.

### Q8. How are classes and objects initialized?
On active use, relevant classes initialize after loading and linking, with superclass initialization before subclass initialization. Instance construction begins from default field values, then executes superclass construction and the subclass's instance initialization and constructor. Static initialization occurs once for a class identity on successful initialization, whereas instance initialization occurs per object. A constructor calling an overridable method risks accessing subclass state before initialization.

### Q9. Why can `long result = a * b` overflow when a and b are ints?
The multiplication is evaluated using int arithmetic first; assignment widens the already-computed result. Widen an operand before multiplication or use exact arithmetic with the intended width. For payment amounts, silent wraparound is a correctness defect, not merely a numeric curiosity.

### Q10. What is the distinction between scope and lifetime?
Scope describes where a variable name is available in source code. Lifetime describes how long runtime state exists; object reachability determines eligibility for collection. A local variable can cease to exist while an object it referenced remains reachable through another reference. A static reference can retain objects for a long time, possibly until class unloading.

### Q11. How do you build Java 8-compatible artifacts using Java 21?
Use `javac --release 8` or equivalent build-tool configuration, ensure all dependencies support Java 8, and test on the actual target. A lower class-file version alone does not prove compatibility with older libraries. Boot 3 cannot be made Java 8 compatible by changing compiler flags because its framework baseline is Java 17.

### Q12. Is autoboxing free, and should we avoid it everywhere?
No. Boxing may reuse an object or create one and involves reference semantics; unboxing may fail on null. Optimizations can sometimes remove the cost. Use primitive arrays and primitive streams on genuinely hot numeric paths, but use wrappers where nullable or generic API contracts require them. Measure before changing readable code solely for performance.

## 9. Scenario-based interview questions and answers

### Scenario 1 — Modernization deploy fails after moving CI to Java 21
A legacy notification application builds successfully, but Java 8 production fails with an unsupported class-version error.

**Answer:** Establish the intended deployment baseline. Check class-file major versions in both application and dependencies and the actual container runtime. If the target remains Java 8, compile with release 8 and remove incompatible language/API/dependency usage; run integration tests on Java 8. If modernization intentionally moves to Boot 3, upgrade runtime to at least Java 17 and plan the framework migration. Roll back the incompatible artifact or runtime combination until a verified pair is available. Add a CI smoke test using the deployment image.

### Scenario 2 — Payment request sometimes returns HTTP 500 on optional fee
A deserialized `Long fee` is null and arithmetic unboxes it.

**Answer:** Trace the request contract and validation. If fee is required, reject null with a client-validation error rather than a generic 500. If omission means no fee, explicitly normalize at the boundary to zero and document the policy. If unknown is distinct from zero, preserve that distinction and delay calculation or reject the operation. Use a validated immutable domain value for arithmetic and test omitted, explicit null, zero, negative and overflow cases. Avoid blindly catching `NullPointerException`.

### Scenario 3 — Booking IDs match in tests but fail in production
Two `Long` booking identifiers are compared with `==`; tests use small values.

**Answer:** Both are references, so identity can accidentally succeed due to caching. Compare by `Objects.equals` if null equality is meaningful; otherwise reject null and compare value. Add tests above the cache range and distinct wrapper instances where relevant. Do not change cache configuration to conceal the defect. Review collection keys and equality contracts in A02.

### Scenario 4 — Notification service assigns sequence numbers using static state
Each Kubernetes replica generates numbers using `static long sequence; return ++sequence;`.

**Answer:** This is unsafe even within a process because increments are not atomic, and replicas have independent state. If only process-local counts are needed, use an atomic counter; if uniqueness must span replicas and restarts, choose a database sequence, suitably generated UUID or a coordinated identifier scheme according to ordering requirements. Neither static nor final supplies distributed guarantees. Handle retry/idempotency separately; uniqueness does not prevent duplicate business operations.

### Scenario 5 — Service never becomes ready after a configuration change
A static initializer reads a missing environment variable and throws; later requests show `NoClassDefFoundError`.

**Answer:** Find the earliest initialization error in logs; subsequent failures may hide the cause. Validate configuration explicitly before accepting traffic, avoid network work in static initialization, and prefer managed configuration and lifecycle hooks. Restore valid configuration and restart the affected process/class-loader context; simply retrying the erroneous class in the same loader will not initialize it again. Add a startup test and readiness monitoring.

## 10. Solved problems

### Problem 1 — Sum notification delivery counts safely

**Statement:** Given a primitive array of nonnegative per-batch counts, return the total as a long. Reject null and negative input. Empty array returns zero. Detect overflow instead of wrapping.

**Runnable — CountTotals.java**

```java
import java.util.Objects;

public class CountTotals {
    static long total(long[] counts) {
        Objects.requireNonNull(counts, "counts");
        long sum = 0;
        for (long count : counts) {
            if (count < 0) throw new IllegalArgumentException("negative count");
            sum = Math.addExact(sum, count);
        }
        return sum;
    }
    public static void main(String[] args) {
        check(total(new long[]{10, 20, 5}) == 35);
        check(total(new long[]{}) == 0);
        check(total(new long[]{Long.MAX_VALUE, 0}) == Long.MAX_VALUE);
        expect(ArithmeticException.class, () -> total(new long[]{Long.MAX_VALUE, 1}));
        expect(IllegalArgumentException.class, () -> total(new long[]{-1}));
        expect(NullPointerException.class, () -> total(null));
        System.out.println("All checks passed");
    }
    static void check(boolean condition) {
        if (!condition) throw new AssertionError("check failed");
    }
    static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
```

**Walkthrough:** start at zero, add 10, then 20 (30), then 5 (35). At each step the accumulator represents the exact total of processed counts, provided no invalid input or overflow was found. Nonnegative inputs mean a partial total cannot exceed the final total and later decrease. An exception rejects a result outside the representation. Complexity O(n) time, O(1) auxiliary space, excluding input. If arbitrary precision is required, use BigInteger and account for growing operand size. Java 8 compatible.

### Problem 2 — Repair a nullable payment fee calculation

**Statement:** Fix `Long total = amount + fee;` where amount is required and fee is optional. For this exercise only, absent fee means zero; values must be nonnegative. Return a primitive long and detect overflow.

**Runnable — FeeCalculator.java**

```java
import java.util.Objects;

public class FeeCalculator {
    static long total(Long amount, Long fee) {
        long base = Objects.requireNonNull(amount, "amount");
        long surcharge = fee == null ? 0L : fee.longValue();
        if (base < 0 || surcharge < 0) {
            throw new IllegalArgumentException("negative amount or fee");
        }
        return Math.addExact(base, surcharge);
    }
    public static void main(String[] args) {
        check(total(100L, null) == 100L);
        check(total(100L, 25L) == 125L);
        check(total(0L, 0L) == 0L);
        expect(NullPointerException.class, () -> total(null, 0L));
        expect(IllegalArgumentException.class, () -> total(100L, -1L));
        expect(IllegalArgumentException.class, () -> total(-1L, 0L));
        expect(ArithmeticException.class, () -> total(Long.MAX_VALUE, 1L));
        System.out.println("All checks passed");
    }
    static void check(boolean condition) {
        if (!condition) throw new AssertionError("check failed");
    }
    static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
```

**Why:** the nullable boundary is normalized before arithmetic. Required amount is checked before unboxing. The core uses primitives, with no accidental null path. O(1) time and space. A real REST layer would map invalid inputs to an appropriate client response and enforce currency and fee policy; it would not expose an internal NPE to clients. Java 8 compatible.

### Problem 3 — Predict initialization order and detect constructor dispatch bugs

**Statement:** Predict output when two instances of Child are created, and explain why a subclass field appears as zero in the parent constructor.

**Runnable — InitOrderDemo.java**

```java
public class InitOrderDemo {
    static class Parent {
        static { System.out.println("P static"); }
        int p = log("P field", 1);
        { System.out.println("P block"); }
        Parent() {
            System.out.println("P constructor");
            show();
        }
        void show() { System.out.println(p); }
    }
    static class Child extends Parent {
        static { System.out.println("C static"); }
        int c = log("C field", 7);
        { System.out.println("C block"); }
        Child() { System.out.println("C constructor"); }
        @Override void show() { System.out.println("c=" + c); }
    }
    static int log(String message, int value) {
        System.out.println(message);
        return value;
    }
    public static void main(String[] args) {
        Child first = new Child();
        first.show();
        new Child();
    }
}
```

Expected output:

```text
P static
C static
P field
P block
P constructor
c=0
C field
C block
C constructor
c=7
P field
P block
P constructor
c=0
C field
C block
C constructor
```

**Reasoning:** static blocks run once on successful class initialization. During parent construction, dynamic dispatch calls Child.show, but Child's explicit field initializer has not yet executed. The field has its default zero value. After construction it is seven. The second object repeats only instance initialization. For reference fields, the premature value might be null; for a blank final field, a method invoked too early may likewise observe a default value.

**Repair (complete standalone alternative — SafeInitDemo.java):**

```java
public class SafeInitDemo {
    static class Parent {
        Parent() { /* establish parent invariants only */ }
        void show() { System.out.println("parent"); }
    }
    static final class Child extends Parent {
        private final int c;
        Child(int c) { this.c = c; }
        @Override void show() { System.out.println("c=" + c); }
    }
    public static void main(String[] args) {
        new Child(7).show();
        new Child(0).show();
    }
}
```

Expected: `c=7` then `c=0`. Invoke polymorphic behavior only after construction. For this fixed hierarchy construction is O(1) time and space per instance, excluding output. For deeper hierarchies, work depends on initializer and constructor behavior. Both programs are Java 8 compatible. The first intentionally demonstrates an anti-pattern rather than recommended design.

## 11. Quick revision cheat sheet

| Topic | Interview-ready fact |
|---|---|
| JDK/JRE/JVM | Tools + runtime / runtime environment / bytecode execution model |
| Compilation | Java source → class files → JVM loading/linking/initialization → execution |
| Versions | Java 8 major 52; Java 21 major 65; use release target plus dependency checks |
| Passing arguments | Always copy values, including reference values |
| Defaults | Fields and array elements have defaults; locals need definite assignment |
| Stack/heap | Frames and logical locals per thread; objects/arrays on logical shared heap |
| Numeric promotion | Widen before arithmetic, not just after assignment |
| Overflow | Use exact operations when overflow must fail |
| Wrappers | Nullable, immutable, identity may be cached; value equality instead of `==` |
| static | Per loaded class identity, not per object or cluster |
| final | Assignment/overriding restrictions, not blanket immutability |
| Initialization | Parent before child; static once on successful initialization; instance per object |
| Source launcher | Java 11+ `java File.java`; Java 8 uses javac then java |
| Boot 3 | Java 17 minimum; this chapter requires no framework |

**Thirty-second talking points:**

- Java is compiled to portable bytecode; execution and optimization are JVM responsibilities. Portability requires compatible runtime and dependencies.
- Object arguments are copied references. Mutation may be shared, but parameter reassignment is local.
- A static final reference can refer to mutable state; final is not a substitute for immutability or concurrency design.
- Production-safe numeric code defines units, validates nullable inputs and handles overflow explicitly.
- Diagnose startup failures from the earliest causal exception, not just the last reported error.

## 12. Official documentation and references

The syllabus determines scope and organization. The technical explanations and fictional examples are supplementary authored material. Core rules were cross-checked against the Java SE 21 specifications and launcher documentation; the following primary references support deeper reading.

- [Java Language Specification, Java SE 21 — Chapter 4: Types, Values and Variables](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html): type system, defaults and final variables.
- [JLS 21 — Chapter 5: Conversions and Contexts](https://docs.oracle.com/javase/specs/jls/se21/html/jls-5.html): boxing, unboxing, numeric promotion and conversion.
- [JLS 21 — Chapter 8: Classes](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): fields, methods and constructors.
- [JLS 21 — Chapter 12: Execution](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html): loading, linking and initialization.
- [JLS 21 — Chapter 15: Expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html): method arguments, arithmetic and evaluation.
- [JVM Specification 21 — Chapter 2: JVM structure](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html): frames and runtime data areas.
- [JVM Specification 21 — Chapter 4: Class file format](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html): class-file versions and structure.
- [Java 21 launcher documentation](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html): source-file mode and runtime options.
- [Java 21 javac documentation](https://docs.oracle.com/en/java/javase/21/docs/specs/man/javac.html): compilation and release targeting.
- [JLS 8 — Chapter 5](https://docs.oracle.com/javase/specs/jls/se8/html/jls-5.html): legacy conversion rules.
- [Java 21 Math API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): exact arithmetic.
- [OpenJDK JEP 286](https://openjdk.org/jeps/286): local variable type inference.
- [OpenJDK JEP 330](https://openjdk.org/jeps/330): single-file source launch.
- [OpenJDK JEP 395](https://openjdk.org/jeps/395): records.
- [OpenJDK JEP 444](https://openjdk.org/jeps/444): virtual threads.

### Example verification

All 7 complete Java programs in this chapter were compiled and executed using OpenJDK 21.0.12.1 source-file mode; their outputs matched the expected results, including the embedded edge-case checks. The 6 Java 8-compatible programs also compiled using `javac --release 8` on JDK 21; they were not executed on a Java 8 runtime. Illustrative fragments, Mermaid rendering, deployment diagnostics and external integrations were not executed. These checks are not a substitute for production integration testing.

## Java 25 LTS addendum

### Entry points and the source launcher

Java 21 previewed a simpler launch model. Java 25 makes **compact source files and instance main methods** permanent. A conventional `public static void main(String[] args)` still works. For a small demonstration you can now omit the explicit class declaration, write an instance method and use `IO.println`. The compiler still produces a class. For an instance main the launcher needs to construct an instance using an eligible no-argument constructor.

**Run on JDK 25** · Save as `Launch25.java` and run `java Launch25.java`. Expected output is `count=3`.

```java
void main() {
    var values = List.of(2, 3, 5);
    IO.println("count=" + values.size());
}
```

A compact source file implicitly imports the public API exported by the java.base module. That is why List needs no explicit import here. In an ordinary source file you can keep explicit imports or use the new `import module java.base;` declaration. Module imports only affect how names are resolved. They do not override access controls.

**Interview check.** Does source-file launch mean the JVM interprets raw Java text? No. The launcher arranges compilation and execution. To see the boundary, run `javac --release 25 Launch25.java` followed by `javap -v Launch25`. Expect class-file major version 69, compared with 65 for Java 21. An older JVM cannot load the newer class.

**Revisit §4.3.** Java 25 also allows a restricted constructor prologue before super or this. See [A02's constructor example](A02-oop-and-object-contracts.md#java-25-lts-addendum) before applying the older initialization sequence to new code.

Sources include [Java language changes by release](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html), [module imports](https://docs.oracle.com/en/java/javase/25/language/module-import-declarations.html), [IO](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/IO.html) and [JVM class-file versions](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.1).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and chapter completion

[Next · A02](A02-oop-and-object-contracts.md)

- Generated: **A01 — Java execution and language fundamentals**.
- Reading status: not confirmed.
- Next recommended: **A02 — OOP and object contracts** (P0): encapsulation, inheritance, abstraction, polymorphism, interfaces vs abstract classes, overloading/overriding, composition, equals/hashCode, Comparable/Comparator, immutability and records.
- `NEXT` generates A02 without marking A01 as read.
- `READ AND NEXT` confirms A01 reading and generates A02.
- `DEEP DIVE <topic>` produces supplemental material without advancing.

No assessment is required to advance.
