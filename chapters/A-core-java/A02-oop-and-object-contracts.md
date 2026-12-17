# A02 — OOP and object contracts

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Flexible constructor bodies. The original examples retain their stated release targets.

## 1. Chapter metadata and learning objectives

| Field | Value |
|---|---|
| Module | A — Core Java and language foundations |
| Priority | P0 — Essential |
| Prerequisite | A01 — Java execution and language fundamentals |
| Baseline | Java 21; standalone Java 8 comparisons |
| Audience | Senior Engineer, Technical Lead, Solution Architect |
| Scope | Encapsulation, inheritance, abstraction, polymorphism, interfaces, abstract classes, overloading, overriding, composition, equality, ordering, immutability and records |

By the end of this reading, you should be able to explain the mechanics of dynamic dispatch, design classes that preserve business invariants, choose an appropriate abstraction, implement consistent equality and ordering, and diagnose failures caused by mutable objects. Examples are fictional enterprise systems, not claims about professional experience. No Spring dependencies are necessary for this chapter; Spring Boot 3.x integration considerations are discussed conceptually.

## 2. Executive overview

Object-oriented programming (OOP) organizes software around objects that combine state and behavior. Its value is not the number of classes or inheritance hierarchies: it is the ability to enforce invariants and isolate change behind stable contracts. A payment service should not allow callers to change a captured payment back to pending merely because a public setter exists. A notification service should be able to introduce another delivery channel without rewriting every caller.

A useful mental model is **state + behavior + contract + substitution**. The class defines the representation, the methods expose permitted operations, the contract specifies observable guarantees, and substitution allows a caller to depend on an abstraction rather than a particular implementation. Interviewers use these concepts to distinguish syntax familiarity from the ability to design maintainable systems.

Identity, equality and ordering are separate notions. Two objects can represent the same business value without being the same instance. Two unequal objects can also compare as equal for a particular ordering. Collections depend on these distinctions, so an apparently small mistake in a domain class can cause lost bookings, duplicate notifications or failed cache lookups.

## 3. Fundamentals

### 3.1 The four pillars

| Pillar | Meaning | Example | Misconception |
|---|---|---|---|
| Encapsulation | Control access to state and preserve invariants | Order exposes `cancel()` instead of arbitrary status setter | Private fields plus unrestricted setters are sufficient |
| Abstraction | Expose relevant behavior while hiding implementation choices | PaymentGateway exposes authorization | Abstraction requires an abstract class |
| Inheritance | Derive a subtype from a parent class | A specialized exception extends RuntimeException | Reuse alone justifies inheritance |
| Polymorphism | Use different implementations through a common contract | Email and SMS implement NotificationChannel | All polymorphism requires inheritance between concrete classes |

Encapsulation also involves ownership. A private list returned directly by a getter can still be mutated by callers. Abstraction, by contrast, concerns the public model: a caller need not know the HTTP client used by a gateway. The two concepts reinforce one another but are not identical.

### 3.2 Access control

| Modifier | Declaring class | Same package | Subclass outside package | Unrelated outside package |
|---|---|---|---|---|
| private | Yes | No* | No* | No |
| package-private | Yes | Yes | No | No |
| protected | Yes | Yes | Restricted | No |
| public | Yes | Yes | Yes | Yes |

*Nested classes within the same enclosing top-level class have special private-access rules. Outside its package, a subclass accesses inherited protected instance members through an appropriately typed subclass receiver, not an arbitrary superclass instance. Module exports can additionally restrict access to public types. Top-level classes can be public or package-private, not protected or private.

Prefer the narrowest useful visibility. Public APIs create compatibility obligations. Protected mutable state exposes representation to subclasses; prefer private state and carefully defined extension methods.

### 3.3 Inheritance and substitutability

Java permits one direct superclass and multiple implemented interfaces. Constructors are not inherited. Every ordinary class except Object has a superclass; absent an explicit extends clause it is generally Object (records and enums have special superclass rules). A subtype should preserve the observable promises of its supertype. For instance, a `RefundablePayment` contract promising that every settled payment can be refunded should not be implemented by a non-refundable payment that always throws UnsupportedOperationException. Model a narrower capability instead.

The Liskov substitution principle concerns behavioral contracts, not merely compiler acceptance. A subtype should not strengthen required preconditions, weaken promised postconditions or violate invariants. Exceptions, side effects and timing guarantees may also be part of a contract.

Composition means holding collaborators and delegating behavior. An order service can contain a payment gateway and a notification sender; it is not itself a gateway. Composition allows runtime replacement and independent testing, but too many tiny collaborators can make navigation difficult.

### 3.4 Interfaces versus abstract classes

| Aspect | Interface | Abstract class |
|---|---|---|
| Instance state | No instance fields | Can hold instance state |
| Constructors | None | Can initialize state |
| Inheritance | Multiple interface types | One superclass |
| Behavior | Abstract, default, static and private methods (private since Java 9) | Abstract and concrete methods with normal visibility |
| Fields | Implicitly public static final | Ordinary fields allowed |
| Typical role | Capability or architectural boundary | Related family sharing invariants or lifecycle |

Java 8 introduced default and static interface methods. Java 9 added private interface methods for internal reuse. Default methods support interface evolution but do not guarantee that every new default method is conflict-free. A concrete superclass method takes precedence over interface defaults; a more specific interface default wins over an inherited less-specific one; unrelated conflicting defaults require an explicit override. A superclass abstract declaration can also require implementation rather than permitting a default to satisfy it. Static interface methods are called using the declaring interface name and are not inherited as instance methods.

Illustrative conflict resolution (Java 8+):

```java
interface Audited { default String label() { return "audit"; } }
interface Traced { default String label() { return "trace"; } }
class Handler implements Audited, Traced {
    @Override public String label() {
        return Audited.super.label() + ":" + Traced.super.label();
    }
}
```

An abstract class can implement an interface only partially. Its constructor runs when a concrete subclass is instantiated. Avoid invoking overridable methods from constructors: subclass fields may not yet be initialized. A final class cannot be extended; an abstract class cannot be final. Java 17 sealed classes and interfaces restrict permitted direct subtypes, useful for closed domain models. A permitted subtype must normally be final, sealed or non-sealed (records are implicitly final).

### 3.5 Overloading, overriding and hiding

Overloading chooses among methods sharing a name using compile-time argument types, applicable conversions and most-specific rules. Return type alone cannot distinguish overloads. The compiler considers fixed-arity strict invocation before loose invocation (boxing/unboxing) and then variable arity. For example, `f(long)` wins over `f(Integer)` for an int argument. `f(null)` is ambiguous if the only candidates accept unrelated reference types such as String and Integer.

Overriding replaces inherited instance behavior with a compatible signature. Runtime receiver type determines the implementation. An override cannot reduce visibility, broaden checked exceptions, or use an incompatible return type; covariant reference return types are allowed. Private methods are not overridden; final methods cannot be overridden; static methods are hidden, not dynamically dispatched. Fields are also selected using compile-time type. Always use `@Override` to catch accidental overloading.

```java
// Illustrative: not a standalone program
class Base {
    String process(Object x) { return "base-object"; }
    String process(String x) { return "base-string"; }
    static String kind() { return "base"; }
}
class Child extends Base {
    @Override String process(Object x) { return "child-object"; }
    static String kind() { return "child"; }
}
// Base b = new Child(); Object x = "hello";
// b.process(x) -> child-object
// b.process("hello") -> base-string
// Base.kind() -> base; Child.kind() -> child
```

The compiler selects the Object signature for `x`; the JVM dispatches that signature to Child. The String signature is selected for the literal and Child inherits Base's implementation. This two-stage reasoning solves many interview puzzles.

### 3.6 Object equality and hashing

`==` compares reference identity for objects (primitive operands follow primitive comparison rules). `Object.equals` defaults to identity, but a class may define logical equality. The contract requires reflexivity, symmetry, transitivity, consistency while relevant state remains unchanged, and false for null. Equal objects must have equal hash codes; unequal objects may collide. A hash code need not be unique, stable across process runs or suitable for cryptography.

Example: a notification's deduplication key might consist of tenant ID and event ID, whereas its delivery status changes independently. A value object representing the key should compare by those stable components. A domain entity may instead compare by stable identity, independent of mutable state. Database-generated IDs require special care because identity may not exist before persistence.

Use `Objects.equals` for nullable fields, `Objects.hash` or explicit hash composition for matching fields. Arrays need `Arrays.equals`/`Arrays.hashCode` for content semantics. `Objects.hash(array)` is not a general substitute for array-content hashing. Avoid using an object's mutable state in a hash key while it resides in a hash collection.

`getClass()` equality enforces exact class identity and is often appropriate for final value classes. `instanceof` can support cross-subtype equality only when all types preserve the same equality definition; otherwise symmetry or transitivity may break. ORM proxies complicate both approaches; define and test equality with the actual persistence model rather than applying a universal recipe.

### 3.7 Natural and external ordering

`Comparable<T>` expresses a natural ordering via `compareTo`. `Comparator<T>` supplies an external ordering. The sign of the result matters, not its exact magnitude. Both require sign symmetry, transitivity and consistent treatment of ties relative to other elements. Consistency with equals is strongly recommended but not required by the ordering interfaces. Sorted sets/maps use comparison zero to identify equivalent elements/keys, so inconsistent ordering changes collection behavior.

`BigDecimal("10.0")` and `BigDecimal("10.00")` compare as zero but are not equal because equals also considers scale. A TreeSet may retain one while a HashSet retains both. Decide whether scale is meaningful in the domain; normalize deliberately, not indiscriminately.

Use `Integer.compare(a,b)`, `Long.compare(a,b)` and comparator factories instead of subtraction, which can overflow. Use `thenComparing` to make tie handling explicit; use `nullsFirst` or `nullsLast` only when null is permitted by the domain.

### 3.8 Immutability and records

An immutable object's observable state cannot change after construction. Typical design: final class (or controlled hierarchy), private final fields, validated construction, no mutators, defensive copies of mutable inputs and outputs, no escape of `this` during construction. Final references prevent reassignment, not mutation of referenced objects. Final fields provide special initialization visibility guarantees when correctly constructed, but do not make mutable collaborators thread-safe or make publication of arbitrary non-final state safe.

Java 8: implement value classes manually; use `Collections.unmodifiableList(new ArrayList<>(input))` for a structural snapshot. `Collections.unmodifiableList(input)` alone is a live read-only view. Java 10 `List.copyOf` creates an unmodifiable snapshot (may reuse an already immutable list); null elements are rejected. Both techniques are shallow and require immutable elements or deeper copying for deep immutability.

Records became final in Java 16 after previews in 14 and 15. They provide component fields, accessors, canonical constructor and component-based equals/hashCode/toString by default. They are implicitly final, extend java.lang.Record, can implement interfaces and cannot declare additional instance fields. A compact constructor validates or normalizes parameters before implicit field assignments. Accessors are `id()` rather than `getId()`. Records are shallowly immutable; arrays and lists may still mutate. Generated equality compares array components by reference, not content. Avoid array components in value keys or implement careful copying and content equality. Record toString may expose secrets. Records are excellent DTOs and value objects, not a universal replacement for entities with lifecycle or proxy requirements.

## 4. Internal mechanics

### 4.1 Dispatch lifecycle

Conceptual flow (not a mandated JVM implementation layout):

```mermaid
flowchart TD
 A[Source method call] --> B[Compiler resolves overload using static types]
 B --> C[Bytecode references selected method signature]
 C --> D{Invocation kind}
 D -->|Static| E[invokestatic]
 D -->|Constructor or explicit super| F[invokespecial]
 D -->|Ordinary class instance| G[invokevirtual]
 D -->|Interface instance| H[invokeinterface]
 G --> I[Runtime receiver selects implementation]
 H --> I
 I --> J[Execute method or optimized equivalent]
```

The JVM resolves symbolic references and selects targets according to invocation rules. HotSpot may use virtual/interface dispatch tables, inline caches, profiling and devirtualization to optimize calls. The JVM specification does not mandate a particular vtable layout. JIT may inline a monomorphic call and deoptimize if assumptions change. Do not choose inheritance or interface design based on presumed nanosecond costs without profiling. `javap -c -p ClassName` shows bytecode; it does not show all optimized machine code.

Generic overriding may involve compiler-generated bridge methods. For example, an implementation of `Comparable<PaymentId>` declares `compareTo(PaymentId)` while erased interface dispatch uses `compareTo(Object)`. A bridge adapts the erased call. See A04 for erasure details.

### 4.2 Hash lookup

```mermaid
flowchart TD
 A[Lookup key] --> B[Compute hash]
 B --> C[Select candidate bucket]
 C --> D{Matching hash and key equality?}
 D -->|Yes| E[Return mapped value]
 D -->|No more candidates| F[Not found]
 D -->|Other candidates| C
```

This is a conceptual HashMap lookup. HashMap uses a spread hash and bucket selection; collisions may involve lists or tree bins in current implementations. Exact thresholds and layouts are implementation details, covered in A05. If a stored key changes its hash or equality semantics, the lookup can examine the wrong bucket or reject a candidate. The map does not automatically reindex mutated keys.

### 4.3 Composition at an architectural boundary

```mermaid
classDiagram
 class CheckoutService {
   -PaymentGateway gateway
   +checkout(request)
 }
 class PaymentGateway {
   <<interface>>
   +authorize(request)
 }
 class SandboxGateway
 class ProviderGateway
 CheckoutService --> PaymentGateway : delegates
 PaymentGateway <|.. SandboxGateway
 PaymentGateway <|.. ProviderGateway
```

The client depends on the payment contract. A real adapter translates provider-specific responses to domain outcomes; the service owns business policy. Dependency injection can supply a collaborator without the service knowing the concrete implementation. In Spring Boot 3.x, constructor injection is a natural fit, but proxies and transactions introduce additional considerations (E01, E03, E06).

## 5. Implementation examples

All complete programs below use the JDK only. Save each in a separate file matching the public class. Run with `java File.java` on Java 21, or `javac File.java && java ClassName`. Java 8 requires compilation and execution separately. Checks throw AssertionError explicitly, so they do not require `-ea`. Outputs are specified next to the programs. No network, payment provider or database is used.

### 5.1 Minimal encapsulation and dispatch (Java 8+)

`DispatchDemo.java`:

```java
public class DispatchDemo {
    interface Channel { String send(String message); }
    static final class Email implements Channel {
        @Override public String send(String message) {
            return "email:" + message;
        }
    }
    static final class Sms implements Channel {
        @Override public String send(String message) {
            return "sms:" + message;
        }
    }
    static final class NotificationService {
        private final Channel channel;
        NotificationService(Channel channel) {
            this.channel = java.util.Objects.requireNonNull(channel);
        }
        String notifyUser(String message) {
            if (message == null || message.trim().isEmpty()) {
                throw new IllegalArgumentException("message required");
            }
            return channel.send(message);
        }
    }
    public static void main(String[] args) {
        System.out.println(new NotificationService(new Email()).notifyUser("Booked"));
        System.out.println(new NotificationService(new Sms()).notifyUser("Booked"));
    }
}
```

Expected output:

```text
email:Booked
sms:Booked
```

The constructor enforces a non-null dependency; the public behavior validates input. Both channel implementations satisfy the same signature. Adding Push requires another implementation and wiring, not a conditional inside the service. This is a deliberately local simulation: real delivery failures, message size limits, retries and provider acceptance semantics require explicit contracts. A string return is sufficient for demonstration, not an ideal real delivery receipt.

### 5.2 Production-oriented payment model (Java 21)

The following complete example separates immutable request values, a stable deduplication identity and a provider boundary. Money is positive and represented in minor units with an explicit currency. It validates identifiers without silently trimming business identity. The sealed outcome models accepted versus declined, and the switch is exhaustive without a default. Java 21 pattern matching for switch is final, not preview. This is a synchronous, in-memory simulation; there is no claim of distributed idempotency or actual payment processing.

`PaymentModelDemo.java`:

```java
import java.util.Currency;
import java.util.Objects;

public class PaymentModelDemo {
    record PaymentKey(String tenant, String requestId) {
        PaymentKey {
            if (tenant == null || tenant.isBlank() ||
                requestId == null || requestId.isBlank()) {
                throw new IllegalArgumentException("tenant and requestId required");
            }
        }
    }
    record Money(long minorUnits, Currency currency) {
        Money {
            if (minorUnits <= 0) throw new IllegalArgumentException("positive amount required");
            Objects.requireNonNull(currency, "currency");
            if (currency.getDefaultFractionDigits() < 0) {
                throw new IllegalArgumentException("unsupported minor unit convention");
            }
        }
    }
    record Request(PaymentKey key, Money amount) {
        Request {
            Objects.requireNonNull(key);
            Objects.requireNonNull(amount);
        }
    }
    sealed interface Outcome permits Accepted, Declined { }
    record Accepted(String providerReference) implements Outcome {
        Accepted {
            if (providerReference == null || providerReference.isBlank())
                throw new IllegalArgumentException("reference required");
        }
    }
    record Declined(String reason) implements Outcome {
        Declined { Objects.requireNonNull(reason); }
    }
    interface Gateway { Outcome authorize(Request request); }
    static final class CheckoutService {
        private final Gateway gateway;
        CheckoutService(Gateway gateway) {
            this.gateway = Objects.requireNonNull(gateway);
        }
        Outcome checkout(Request request) {
            return Objects.requireNonNull(gateway.authorize(Objects.requireNonNull(request)));
        }
    }
    static String describe(Outcome outcome) {
        return switch (outcome) {
            case Accepted a -> "accepted:" + a.providerReference();
            case Declined d -> "declined:" + d.reason();
        };
    }
    public static void main(String[] args) {
        var request = new Request(new PaymentKey("shop", "r1"),
            new Money(12500, Currency.getInstance("INR")));
        Gateway fake = r -> new Accepted("sandbox-1");
        var service = new CheckoutService(fake);
        System.out.println(describe(service.checkout(request)));
        var rejected = new CheckoutService(r -> new Declined("limit"));
        System.out.println(describe(rejected.checkout(request)));
        if (!request.key().equals(new PaymentKey("shop", "r1")))
            throw new AssertionError("key equality");
        try {
            new Money(0, Currency.getInstance("INR"));
            throw new AssertionError("invalid amount accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("invalid amount rejected");
        }
    }
}
```

Expected output:

```text
accepted:sandbox-1
declined:limit
invalid amount rejected
```

The records contain only immutable component types here; generated equality is appropriate. The `PaymentKey` and Request are distinct contracts: two requests sharing a key but different amounts must not silently be treated as the same valid operation. A real service persists the request fingerprint and outcome with a unique constraint on tenant/key, handles concurrent claims and unknown provider outcomes, and reconciles before retrying uncertain authorization. A timeout is not equivalent to a decline; model an additional outcome or typed failure as appropriate. Currency minor-unit rules can vary by provider, so validate against the provider contract rather than relying solely on Currency. Avoid logging whole requests or provider responses containing sensitive data.

```mermaid
sequenceDiagram
 participant C as Checkout caller
 participant S as CheckoutService
 participant G as Gateway interface
 participant P as Provider adapter
 C->>S: Validated immutable Request
 S->>G: authorize(request)
 G->>P: Dispatch concrete implementation
 P-->>S: Accepted or Declined
 S-->>C: Outcome
```

### 5.3 Java 8 equivalent value class

Java 8 has no records, sealed types or pattern matching. The following standalone class expresses the same key semantics manually. It is complete and executable.

`LegacyKey.java`:

```java
import java.util.Objects;

public final class LegacyKey {
    private final String tenant;
    private final String requestId;
    public LegacyKey(String tenant, String requestId) {
        if (tenant == null || tenant.trim().isEmpty() ||
            requestId == null || requestId.trim().isEmpty()) {
            throw new IllegalArgumentException("identifiers required");
        }
        this.tenant = tenant;
        this.requestId = requestId;
    }
    public String getTenant() { return tenant; }
    public String getRequestId() { return requestId; }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof LegacyKey)) return false;
        LegacyKey key = (LegacyKey) other;
        return tenant.equals(key.tenant) && requestId.equals(key.requestId);
    }
    @Override public int hashCode() { return Objects.hash(tenant, requestId); }
    public static void main(String[] args) {
        LegacyKey a = new LegacyKey("shop", "r1");
        LegacyKey b = new LegacyKey("shop", "r1");
        System.out.println(a.equals(b) && a.hashCode() == b.hashCode());
    }
}
```

Expected: `true`. Note the whitespace validation is not identical: `trim()` is older and does not cover all Unicode whitespace that `isBlank()` recognizes. If exact migration compatibility matters, specify and test the accepted identifier grammar. Do not rely on generated record hash values matching old hash values; only the equality/hash contract is guaranteed. Persist canonical business identifiers, not Java hash codes.

## 6. Alternatives and architectural trade-offs

| Choice | Choose when | Avoid or reconsider when |
|---|---|---|
| Interface + composition | Multiple interchangeable providers; separate dependencies | Abstraction merely mirrors one concrete class and has no meaningful boundary |
| Abstract base class | Shared lifecycle/invariants across genuinely related subtypes | Subclasses need unrelated behaviors or fragile protected state |
| Final ordinary class | Controlled representation, custom API, identity semantics | Need a transparent data carrier with little custom behavior |
| Record | Component-based values, DTOs, closed immutable data | Mutable lifecycle, transparent component exposure is inappropriate, proxy subclass required |
| Sealed hierarchy | Closed, centrally owned set of outcomes | Third-party plugin implementations must remain open |
| Enum + switch | Small fixed policy with simple cases | Multiple independent dimensions lead to combinatorial branches |
| Strategy object | Policies vary independently or need injected dependencies | Every tiny expression becomes a separate class without benefit |

A hierarchy is not automatically faster than composition. Extra allocation and indirection may matter in a measured hot path, but JIT optimizations can eliminate some costs. Design for correct ownership and change boundaries first. Avoid speculative abstractions; extract an interface when a contract is meaningful (external I/O, policy variation or architectural dependency inversion), not merely to increase class count.

Version evolution: Java 8 default methods and comparator factories; Java 9 private interface methods and `List.of`; Java 10 `List.copyOf`; Java 16 records and pattern matching for instanceof; Java 17 sealed classes; Java 21 record patterns and pattern matching for switch. These are language/API milestones, not assertions of professional experience. Spring Boot 3 requires at least Java 17, so standalone Java 8 examples are not Boot 3 applications.

## 7. Production considerations and troubleshooting

| Symptom | Likely issue | Evidence and remediation |
|---|---|---|
| HashMap misses a previously inserted key | Key mutated | Reproduce with old/new state; inspect equality/hash fields; replace with stable immutable key; rebuild affected map safely |
| TreeSet loses bookings with same price | Comparator ties unrelated bookings | Compare sign and equality; include appropriate identity tie-breaker or use sorted list |
| Duplicate events appear across services | Local equality mistaken for durable dedupe | Inspect message ID and DB unique constraints; enforce tenant-scoped persistent idempotency |
| Unexpected NullPointerException during construction | Overridable method called before subclass initialization | Inspect constructor stack trace; move work after construction or use private/final helpers |
| ConcurrentModificationException or changing DTO values | Shared mutable collection leaked | Trace alias ownership; take defensive snapshots; ensure input is not concurrently modified during copying |
| Transaction or security advice missing | Proxy boundary bypass or final method/class limitations | Inspect actual proxy type and call path; use appropriate public service boundary; see E03/E06 |
| StackOverflowError during logging | Recursive equals/hashCode/toString across bidirectional graph | Inspect stack; use stable identity or selected fields; exclude cyclic relationships |

### Incident walkthrough: missing reservation cache entry

1. Establish the symptom: cache entry exists in iteration but lookup misses after a reservation update. Record key type and lifecycle, not sensitive customer payloads.
2. Inspect whether equality/hashCode uses status, expiration or mutable collections. Reproduce in a minimal unit test.
3. Separate the immutable reservation ID from mutable reservation state. Do not try to repair an already corrupted hash map by blindly changing the key back under concurrent traffic.
4. Rebuild or invalidate affected entries using a controlled operational procedure; assess downstream stale data and correctness impact.
5. Add regression tests for equal independent keys, lookups after state changes, null policy and concurrency at the actual cache boundary.

Useful local diagnostics: `javap -c -p DispatchDemo`, debugger breakpoints in equals/hashCode, focused unit tests, and `jcmd <pid> Thread.print` if contention or deadlock is suspected. Do not invoke arbitrary getters/toString in a production debugger if they can trigger lazy database access or side effects. Profile allocation and CPU with JFR when evidence suggests equality or comparison is a hotspot. Logs should use stable identifiers and avoid payment secrets or personal data.

Immutable values help with safe sharing, but atomic workflows still require synchronization or database constraints. `final Map` is not an immutable map; unmodifiable collections are not automatically deeply immutable; a thread-safe map does not make mutable keys safe. A singleton Spring bean must not keep mutable per-request state in instance fields without an appropriate concurrency design. These distinctions recur in B03 and E01.

## 8. Interview questions with answers

### Q1. What are the four OOP pillars, and why do they matter?
Encapsulation protects invariants; abstraction exposes stable behavior; inheritance models a subtype relationship; polymorphism enables alternate implementations through a contract. In a payment service I would expose authorization through a gateway abstraction, validate money in a value object, and select a provider via composition. The goal is safe change, not maximizing inheritance.

### Q2. Encapsulation vs abstraction?
Encapsulation controls representation and mutation; abstraction hides irrelevant implementation detail from callers. A private balance plus a validated debit method encapsulates state. A payment gateway interface abstracts provider communication. A class may have private fields yet expose unsafe setters, so visibility alone does not guarantee meaningful encapsulation.

### Q3. Interface vs abstract class?
Use an interface for a role that unrelated implementations can satisfy and for multiple capabilities. Use an abstract class where a genuine family shares construction, state or lifecycle. Java 8 defaults provide behavior in interfaces, but no per-instance state; Java 9 private helpers support reuse. Composition often avoids fragile base classes.

### Q4. Overloading vs overriding?
Overloading resolves at compile time using declared argument types. Overriding selects implementation at runtime based on the receiver. Return type alone cannot overload; overriding can use covariant returns, cannot narrow visibility or broaden checked exceptions. Static methods hide. Explain both stages using Base/Child example from section 3.

### Q5. Can Java support multiple inheritance?
A class extends one superclass but implements multiple interfaces; interfaces can extend multiple interfaces. This permits multiple type inheritance and some default behavior reuse, but not multiple concrete superclass state inheritance. Resolve unrelated default conflicts explicitly. The language avoids ambiguous inherited instance state from multiple classes.

### Q6. What is the equals/hashCode contract?
Equality must be reflexive, symmetric, transitive, consistent under unchanged relevant state and false for null. Equal objects must share a hash; unequal objects may collide. Override both using the same semantic fields. A hash is not a unique ID. Collections rely on this contract to locate logical keys.

### Q7. Why is a mutable HashMap key dangerous?
HashMap indexes a key using its hash at insertion. Changing fields that affect hash or equality can prevent lookup/removal or produce unexpected duplicates. Use immutable keys or fields that remain stable throughout collection membership. Thread-safe maps do not fix broken key semantics.

### Q8. Comparable vs Comparator?
Comparable is the type's natural order; Comparator is an external order and supports multiple views. Compare sign, not magnitude; use compare methods rather than subtraction. In sorted collections comparison zero defines equivalence, so include tie-breakers or use a list if distinct equal-ranked elements must survive. BigDecimal is a standard natural-order inconsistency example.

### Q9. How do you design an immutable class?
Validate inputs, restrict subclassing, use private final fields, avoid mutators and copy mutable input/output. Ensure nested values are immutable or deeply copied when necessary. Prevent constructor escape. Immutability supports sharing but is not a substitute for atomicity of multi-object workflows.

### Q10. Are records immutable and suitable for JPA entities?
Records provide final component references, generated value methods and transparent state. They are shallowly immutable; a list or array can remain mutable. They are excellent DTOs or value projections. Ordinary JPA entity requirements and proxy/lifecycle behavior make records unsuitable as portable entity classes; use regular entity classes and map to records. Provider-specific projection support is a separate question.

### Q11. Why prefer composition over inheritance?
Composition limits coupling to a collaborator's contract and allows independent replacement/testing. Inheritance can be appropriate for a genuine substitutable family with shared invariants. It couples subclasses to parent behavior and initialization. Avoid extending a class merely to reuse a few methods; extract a helper or strategy instead.

### Q12. What happens if an overridden method is called in a constructor?
Dynamic dispatch still occurs, possibly reaching subclass code before its field initializers run. The method may see default values or throw. Prefer private/final initialization helpers and avoid publishing `this` until construction finishes. Factories can perform additional initialization after construction when needed.

## 9. Scenario-based interview questions

### Scenario 1 — Introduce a new notification channel
**Question:** Existing code switches on EMAIL/SMS in five services. How would you introduce push notifications?

**Answer:** Define a channel contract with explicit request, result and failure semantics; move provider-specific behavior into adapters; inject a registry keyed by channel type; validate duplicate/missing registrations at startup. Keep routing policy and retry orchestration separate. A switch may still be reasonable at a single composition boundary for a small closed set. Test each adapter against the shared contract. Do not retry an ambiguous provider timeout blindly; use provider idempotency or reconciliation.

### Scenario 2 — Booking identity versus state
**Question:** Reservation status and expiry change frequently; the object is used as a map key.

**Answer:** Use an immutable `ReservationKey(tenantId, reservationId)` and store mutable or replacement state as the value. Do not include expiry/status in identity equality. Use a stable persisted ID if domain identity exists before persistence; otherwise avoid placing transient entities with unstable equality into hashed collections. Use database constraints and optimistic/pessimistic locking for cross-instance concurrency, not only Java equality.

### Scenario 3 — Legacy migration to records
**Question:** Can all Java 8 DTOs be replaced with records during a Java 21 migration?

**Answer:** Classify DTOs by constructor validation, mutability, serialization conventions and extension requirements. Records are ideal for immutable transparent values. Check Jackson configuration, accessor naming, framework versions, null rules, collection ownership and backward-compatible wire contracts. Retain ordinary classes where setters or framework proxies are genuinely required. Use contract tests against representative payloads; migrate incrementally, not wholesale.

### Scenario 4 — Two payment events share an ID but different amounts
**Question:** A HashSet says an incoming event is already present. Can we acknowledge it as a duplicate?

**Answer:** Not without checking the business contract. Identity equality may intentionally ignore amount, but conflicting payloads under the same idempotency key should be rejected or quarantined. Persist a canonical request fingerprint, enforce uniqueness atomically and distinguish replay of the same request from conflicting reuse. A process-local set cannot survive restart or coordinate replicas. Reconciliation is necessary for unknown external effects.

### Scenario 5 — Sort orders by amount and preserve ties
**Question:** A TreeSet ordered by amount loses orders. What is the fix?

**Answer:** If sorting is presentation only, use a List and sort it; duplicate comparison results do not remove elements. If a sorted set is required, define a total ordering consistent with the chosen equality (for example, immutable amount followed by unique ID, when equality includes both). If entity equality is ID-only but amount changes, use a separate immutable sortable projection and explicit identity index. Reject null amounts or define a documented null policy. Test equal amounts, extreme numeric values and duplicate IDs.

## 10. Solved implementation and debugging problems

### Problem 1 — Fix a mutable deduplication key

**Problem:** A notification consumer records processed event keys in a HashMap. Its key includes a mutable delivery status. A subsequent status update makes the key unreachable through normal lookup. Demonstrate the defect, then design an immutable replacement. Assume tenant and event IDs jointly identify an event; delivery status is state, not identity.

**Approach:** Keep identity immutable and put changing state in the map value. The intentionally broken example chooses small hash values to make the failure reproducible on the target OpenJDK implementation; Map itself does not promise any particular behavior for a mutated key.

`MutableKeyDemo.java` (complete Java 21 program):

```java
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public class MutableKeyDemo {
    static final class BrokenKey {
        private final String id;
        private int status;
        BrokenKey(String id, int status) { this.id = id; this.status = status; }
        @Override public boolean equals(Object o) {
            return o instanceof BrokenKey k && id.equals(k.id) && status == k.status;
        }
        @Override public int hashCode() { return status; }
    }
    record EventKey(String tenant, String id) {
        EventKey {
            Objects.requireNonNull(tenant);
            Objects.requireNonNull(id);
            if (tenant.isBlank() || id.isBlank()) throw new IllegalArgumentException("blank key");
        }
    }
    enum Status { PENDING, SENT }
    public static void main(String[] args) {
        var bad = new HashMap<BrokenKey, String>();
        var key = new BrokenKey("event-1", 1);
        bad.put(key, "pending");
        key.status = 2;
        System.out.println("broken lookup: " + bad.get(key));

        Map<EventKey, Status> good = new HashMap<>();
        var stableKey = new EventKey("shop", "event-1");
        good.put(stableKey, Status.PENDING);
        good.put(stableKey, Status.SENT);
        var equivalent = new EventKey("shop", "event-1");
        check(good.get(equivalent) == Status.SENT, "lookup by equivalent key");
        check(good.size() == 1, "update must not create duplicate");
        check(good.get(new EventKey("other", "event-1")) == null, "tenant isolation");
        check(stableKey.hashCode() == equivalent.hashCode(), "hash agreement");
        check(!stableKey.equals(null), "null inequality");
        try {
            new EventKey("", "event-1");
            throw new AssertionError("blank key accepted");
        } catch (IllegalArgumentException expected) { }
        System.out.println("fixed lookup: " + good.get(equivalent));
        System.out.println("all checks passed");
    }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
```

Expected on OpenJDK 21:

```text
broken lookup: null
fixed lookup: SENT
all checks passed
```

**Walkthrough:** The broken object's hash changes after insertion, whereas the record's fields cannot change. The map update uses the same logical key; a fresh equivalent key retrieves the current status. The tenant is included to avoid collisions in *business identity*, not to guarantee distinct integer hashes.

**Complexity:** With well-distributed hashes and bounded key lengths, lookup and update are expected O(1), with O(n) storage for n entries. Hashing/comparing strings can depend on their lengths (String may cache its hash). Worst-case behavior depends on collisions and the implementation. The local map is not a durable deduplication system; a database uniqueness constraint and processing state are required for multi-replica correctness.

**Edge cases:** Empty map, null/blank IDs, repeated IDs across tenants, duplicate identical events, conflicting payloads, concurrent updates. The included checks cover identity, update, tenant isolation and invalid input; concurrency and conflicting payload handling belong to the distributed design, not this local example.

### Problem 2 — Correct ordering without losing bookings

**Problem:** Display available bookings by increasing price, keeping distinct bookings at the same price. A TreeSet ordered only by price drops one of the same-price bookings. Define both presentation sorting and an ordering suitable for this immutable value projection.

**Assumption:** Each projection consists of booking ID and price in minor units of one common currency. Equality includes both components. If the same ID can appear with different prices, those are different projections; an ID-only uniqueness rule must be enforced separately.

`BookingOrderDemo.java` (complete Java 21 program):

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

public class BookingOrderDemo {
    record Booking(String id, long price) implements Comparable<Booking> {
        Booking {
            Objects.requireNonNull(id);
            if (id.isBlank() || price < 0) throw new IllegalArgumentException("invalid booking");
        }
        @Override public int compareTo(Booking other) {
            int result = id.compareTo(other.id);
            return result != 0 ? result : Long.compare(price, other.price);
        }
    }
    static final Comparator<Booking> BY_PRICE = Comparator.comparingLong(Booking::price);
    static final Comparator<Booking> BY_PRICE_THEN_ID = BY_PRICE.thenComparing(Booking::id);
    public static void main(String[] args) {
        var a = new Booking("A", 500);
        var b = new Booking("B", 500);
        var c = new Booking("C", 200);
        var input = List.of(a, b, c);
        var broken = new TreeSet<>(BY_PRICE);
        broken.addAll(input);
        System.out.println("price-only set size: " + broken.size());
        var sorted = new ArrayList<>(input);
        sorted.sort(BY_PRICE_THEN_ID);
        var fixed = new TreeSet<>(BY_PRICE_THEN_ID);
        fixed.addAll(input);
        check(sorted.equals(List.of(c, a, b)), "sort order");
        check(fixed.size() == 3, "ties preserved");
        check(!fixed.add(new Booking("A", 500)), "equal projection deduplicated");
        check(a.compareTo(new Booking("A", 500)) == 0, "natural equality");
        check(BY_PRICE_THEN_ID.compare(new Booking("X", Long.MAX_VALUE), c) > 0,
              "no numeric overflow");
        var empty = new ArrayList<Booking>();
        empty.sort(BY_PRICE_THEN_ID);
        check(empty.isEmpty(), "empty input");
        System.out.println("sorted: " + sorted.stream().map(Booking::id).toList());
        System.out.println("fixed set size: " + fixed.size());
        System.out.println("all checks passed");
    }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
```

Expected:

```text
price-only set size: 2
sorted: [C, A, B]
fixed set size: 3
all checks passed
```

**Why it works:** Natural ordering is ID then price; the external comparator orders price then ID. Both compare zero precisely when both record components are equal. Sorting a list does not remove ties, even with the price-only comparator. Use a list when duplicates are meaningful or no uniqueness constraint is needed. Java's List.sort is stable; with a price-only comparator, original order within equal prices is preserved, but a tie-breaker makes order independent of input arrangement.

**Complexity:** Copying takes O(n) time and space. Sorting is O(n log n) worst-case comparisons for the standard object-list sort; adaptive behavior can be faster. Sorting auxiliary memory depends on the implementation (up to O(n) for the standard ArrayList object sort), separate from the copied list. TreeSet insertion is O(log n) per item; building by individual insertions is O(n log n) and O(n) storage. Comparisons assume bounded ID length; string comparison may take O(L) for common prefixes of length L.

**Edge cases:** Same price, same ID and price, same ID with changed price, empty input, extreme long values, null/negative prices (null not representable by primitive long). For a multi-currency search, raw minor units are not comparable across currencies: group by currency or convert using an explicitly defined rate and rounding policy.

### Problem 3 — Make a booking snapshot deeply immutable

**Problem:** A record stores a list of mutable seat objects. A caller modifies the input list or an element after constructing the record. Ensure snapshot values do not change and that accessors cannot expose mutable state.

**Approach:** Convert mutable elements into immutable records, then copy the list. Validate at construction. The factory assumes the source list and its elements are not concurrently modified while the snapshot is being created; coordinate access with the owner when that assumption is not valid.

`SnapshotDemo.java` (complete Java 21 program):

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class SnapshotDemo {
    static final class MutableSeat {
        String code;
        MutableSeat(String code) { this.code = code; }
    }
    record Seat(String code) {
        Seat {
            Objects.requireNonNull(code);
            if (code.isBlank()) throw new IllegalArgumentException("blank seat");
        }
    }
    record BookingSnapshot(String id, List<Seat> seats) {
        BookingSnapshot {
            Objects.requireNonNull(id);
            if (id.isBlank()) throw new IllegalArgumentException("blank id");
            seats = List.copyOf(seats);
        }
        static BookingSnapshot from(String id, List<MutableSeat> source) {
            Objects.requireNonNull(source);
            var converted = new ArrayList<Seat>(source.size());
            for (MutableSeat seat : source) {
                converted.add(new Seat(Objects.requireNonNull(seat).code));
            }
            return new BookingSnapshot(id, converted);
        }
    }
    public static void main(String[] args) {
        var seat = new MutableSeat("A1");
        var source = new ArrayList<>(List.of(seat));
        var snapshot = BookingSnapshot.from("booking-1", source);
        seat.code = "B2";
        source.clear();
        check(snapshot.seats().equals(List.of(new Seat("A1"))), "snapshot changed");
        try {
            snapshot.seats().add(new Seat("A2"));
            throw new AssertionError("mutation allowed");
        } catch (UnsupportedOperationException expected) { }
        var direct = new ArrayList<>(List.of(new Seat("C1")));
        var second = new BookingSnapshot("booking-2", direct);
        direct.clear();
        check(second.seats().size() == 1, "constructor aliases input");
        check(BookingSnapshot.from("empty", List.of()).seats().isEmpty(), "empty seats");
        try {
            new BookingSnapshot("invalid", java.util.Arrays.asList((Seat) null));
            throw new AssertionError("null element accepted");
        } catch (NullPointerException expected) { }
        System.out.println(snapshot.seats());
        System.out.println("all checks passed");
    }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
```

Expected:

```text
[Seat[code=A1]]
all checks passed
```

**Walkthrough:** `Seat` contains only an immutable String. The factory captures each source element's current value, then the compact constructor takes an unmodifiable structural snapshot. Even callers using the canonical constructor directly cannot mutate the underlying list afterward. Returning the list is safe because both the collection and its elements have immutable observable state. No extra copy is needed on every accessor call.

**Complexity:** O(n) time and O(n) storage for n seats; copying a collection of immutable elements copies references, not the String contents. Returning the stored list reference is O(1). Equality/hashCode over the list is generally O(n) for bounded seat-code lengths. Repeated hashing of large snapshots may be expensive; use a small dedicated key rather than an entire graph as a cache key.

**Edge cases and limits:** Empty lists are allowed by this example; a real booking may require at least one seat and reject duplicates. Null elements are rejected, and ordering is preserved. Copying without coordinating concurrent writers does not guarantee an atomic snapshot. Java 8 can implement the same model with final classes and `Collections.unmodifiableList(new ArrayList<>(seats))`, plus explicit null checks and manual equality methods.

## 11. Quick revision cheat sheet

| Concept | Interview-ready rule |
|---|---|
| Encapsulation | Protect invariants, not just fields |
| Abstraction | Define behavior without exposing implementation |
| Inheritance | Substitutability first, reuse second |
| Composition | Delegate to collaborators through meaningful boundaries |
| Overload | Compile-time signature selection |
| Override | Runtime implementation selection for instance methods |
| Static | Hiding, not overriding |
| Interface | Multiple capabilities, no instance state |
| Abstract class | Shared state and lifecycle across a genuine family |
| equals | Reflexive, symmetric, transitive, consistent, false for null |
| hashCode | Equal implies same hash; reverse is false |
| Comparable | Natural order |
| Comparator | External order; zero defines equivalence in sorted sets/maps |
| Immutable | No observable state change after construction |
| Record | Transparent shallowly immutable data carrier, final class |
| Sealed | Restrict direct subtypes, useful for closed domain alternatives |

Common traps: overriding equals without hashCode; accidentally overloading equals with a domain-specific parameter; comparing boxed values using reference identity; mutable map keys; comparator subtraction overflow; exposing mutable collections; treating unmodifiable views as snapshots; calling overridable methods from constructors; assuming record equality compares arrays by contents; confusing durable idempotency with local object equality.

Three useful interview talking points:

- "I select the business identity before implementing equals and hashCode, because persistence, collections and deduplication depend on the resulting contract."
- "I use interfaces at meaningful variation or I/O boundaries and composition for independent policies; inheritance is appropriate when the subtype truly preserves the parent's guarantees."
- "I distinguish immutable values from mutable entities and make ownership of nested collections explicit. A record alone is not a deep immutability guarantee."

## 12. Official references

Primary specifications and APIs (Java 21 unless otherwise stated):

- [JLS chapter 8 — Classes](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): inheritance, overriding, overloading, records, sealed classes.
- [JLS chapter 9 — Interfaces](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html): interface methods and inheritance conflicts.
- [JLS chapter 15 — Expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html), especially 15.12: method invocation resolution.
- [JLS chapter 6 — Names](https://docs.oracle.com/javase/specs/jls/se21/html/jls-6.html), especially 6.6: access control.
- [JLS chapter 17 — Threads and Locks](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), especially 17.5: final field semantics.
- [JVMS chapter 6 — Instruction set](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-6.html): invocation instructions.
- [Object API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html): equality and hashing contracts.
- [Comparable API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Comparable.html) and [Comparator API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Comparator.html): ordering contracts.
- [Record API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html) and [Record Classes guide](https://docs.oracle.com/en/java/javase/21/language/records.html): component semantics.
- [List API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html): copying and sorting contracts.
- [Map API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html): key mutation caveats.
- [BigDecimal API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html): equality vs ordering.
- [JEP 395 — Records](https://openjdk.org/jeps/395), [JEP 409 — Sealed Classes](https://openjdk.org/jeps/409), [JEP 441 — Pattern Matching for switch](https://openjdk.org/jeps/441).

The Object, Comparable, Comparator, Record, List and JLS class/interface references were checked against official search results during chapter preparation. Other links are supplementary reading; not every section or link was independently opened and verified. The diagrams are conceptual and not a mandate for JVM implementation layout.

## Java 25 LTS addendum

### Validate before invoking the superclass

Java 21 requires an explicit constructor invocation to come first. **Flexible constructor bodies** went through previews in Java 22–24 and became permanent in Java 25. A constructor can now validate arguments and compute local values before an explicit super or this call. This is useful when the base constructor does work that should never happen for a rejected input.

**Run on JDK 25** · Save as `Constructor25.java` and run `java Constructor25.java`.

```java
public class Constructor25 {
    static class Account {
        static int created;
        final String id;
        Account(String id) { this.id = id; created++; }
    }

    static final class Merchant extends Account {
        Merchant(String raw) {
            if (raw == null || raw.isBlank())
                throw new IllegalArgumentException("missing ID");
            String normalized = raw.strip();
            super(normalized);
        }
    }

    public static void main(String[] args) {
        try {
            new Merchant(" ");
            throw new AssertionError("invalid merchant accepted");
        } catch (IllegalArgumentException expected) {
            if (Account.created != 0) throw new AssertionError();
        }
        Merchant m = new Merchant(" M7 ");
        if (!m.id.equals("M7") || Account.created != 1) throw new AssertionError();
        System.out.println(m.id);
    }
}
```

The output is `M7`. The counter is a single-threaded test probe. Blank input fails before Account executes. On Java 21 a static helper inside `super(validate(raw))` can achieve the same validation order.

**Boundary to remember.** Early construction restricts access to the object under construction. You cannot call its ordinary instance methods or read its instance state there. Certain assignments to fields declared in the current class without initializers are permitted. That narrow permission does not make leaking this safe. Avoid overridable calls from base constructors because subclass invariants may still be incomplete.

**Interview check.** Can an explicit super call go in either branch of an if? No. The invocation still occupies a designated position in the constructor body. Compute the chosen argument first and invoke the constructor once.

See [Java 25 flexible constructor bodies](https://docs.oracle.com/en/java/javase/25/language/flexible-constructor-bodies.html) and [the preview history](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and completion

[Previous · A01](A01-java-execution-and-language-fundamentals.md) · [Next · A03](A03-strings-and-exception-handling.md)

- A01 — Java execution and language fundamentals: generated; reading not confirmed.
- A02 — OOP and object contracts: generated; reading not confirmed.
- Next: **A03 — Strings and exception handling** (P0), covering string pool, immutability, StringBuilder, checked/unchecked exceptions, try-with-resources, suppressed exceptions and custom exception design.
- `NEXT`: generate A03 without marking A02 read.
- `READ AND NEXT`: confirm A02 read and generate A03.
- No assessment is required to continue.

### Verification record

All six complete programs (`DispatchDemo`, `PaymentModelDemo`, `LegacyKey`, `MutableKeyDemo`, `BookingOrderDemo`, `SnapshotDemo`) were executed using OpenJDK 21.0.12.1 source-file mode and exited successfully with the expected outputs. `DispatchDemo` and `LegacyKey` also compiled with `javac --release 8`; execution on a native Java 8 runtime was not tested. Illustrative fragments, Mermaid rendering, Spring integration and real provider/database behavior were not execution-tested.
