# A04 — Generics and type system

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Typed context with ScopedValue. The original examples retain their stated release targets.

## 1. Metadata and learning objectives

- **Module A** · Core Java and language foundations · **P0** (essential)
- **Background** · A01 on references and casting, A02 on inheritance and overriding, or equivalent knowledge. The failure examples use A03 exception handling.
- **Baseline** · Java 21, standard library only. Java 8 comparisons appear alongside the relevant examples. No preview features.
- **Audience** · Senior backend developers, technical leads and architects designing or maintaining shared APIs.

By the end, you should be able to choose between a named type parameter and a wildcard, derive a safe method signature from data flow, explain a compiler-generated cast or bridge, and repair a legacy boundary without spreading unchecked casts.

[Rules](#3-fundamentals) · [Internals](#4-internal-mechanics) · [Programs](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Scenarios](#9-production-scenarios) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A payment service accepts a batch of card payments. The audit service knows how to handle **any** payment. Can you connect the two without copying the batch, casting elements or making the audit service card-specific?

Yes. Give each parameter the narrowest set of operations the method needs. Here is an illustrative signature with a complete method body.

```java
static <T> void dispatch(Iterable<? extends T> batch,
                         Consumer<? super T> audit) {
    for (T item : batch) audit.accept(item);
}
```

With a `List<CardPayment>` and a `Consumer<Payment>`, the compiler can choose `CardPayment` for `T`. Every item can flow safely into the consumer. Reverse the inputs to a batch of arbitrary payments and a card-only consumer and there is no such guarantee. A bank transfer could reach a handler that requires a card.

Generics let a declaration express relationships between types. The compiler checks those relationships at each call. Interviewers often start with the syntax and then change one requirement, such as allowing a broader destination or accepting input from an old library. Explain **what crosses the boundary, in which direction, and who checks it**.

## 3. Fundamentals

### 3.1 Read a declaration

```java
// Illustrative
final class Box<T> {
    private final T value;
    Box(T value) { this.value = value; }
    T get() { return value; }
    static <U> Box<U> of(U value) { return new Box<>(value); }
}
Box<String> label = Box.of("paid");  // inside a method
```

- `T` is a **type parameter** declared by the class. `String` is the **type argument** in the parameterized type `Box<String>`.
- The static factory declares its own `U` before its return type. A static method has no enclosing instance to supply the class's `T`. Reusing the name `T` here is legal but can obscure the separate scopes.
- The diamond `<>` requests inference. A raw `new Box("paid")` opts out of important checks. An unbounded `Box<?>` retains checks while leaving the argument unknown.
- Type arguments are reference types. Use `Box<Integer>` for a boxed integer. `Box<int[]>` also works because an array is an object. Unboxing a stored null still throws `NullPointerException`.
- The field is final. If it points at a mutable list, callers can still change that list. Generics convey no ownership or deep immutability guarantee.

A generic method declares its own type parameters. A method such as `int size(List<?> xs)` uses a generic class but declares no method type parameter. Use a name when the same unknown type must appear in multiple positions.

### 3.2 Why the obvious assignment fails

Imagine Java permitted the second line.

```java
// Illustrative counterexample. Line 2 deliberately fails compilation.
List<Integer> counts = new ArrayList<>();
List<Number> numbers = counts;
numbers.add(2.5);
Integer first = counts.get(0);
```

Both variables would point to the same list. The third line is legal through a genuine `List<Number>`. It would break the promise made to the fourth line. Java prevents this at the assignment. This is **invariance**. Even though `Integer` extends `Number`, the two exact list types have no corresponding subtype relationship.

Inheritance still applies to the container itself. `ArrayList<Integer>` is a `List<Integer>`. Wildcards let the caller expose a more limited view of that list.

```text
Conceptual subtype relationships (arrows point to a supertype)

ArrayList<Integer> → List<Integer> → List<? extends Number> → List<?>
                     List<Number>  → List<? extends Number>
                     List<Number>  → List<? super Integer>  → List<?>
                     List<Object>  → List<? super Integer>
```

### 3.3 A wildcard names a range of possibilities

Assume an ordinary mutable list, a valid index and no heap pollution. The table describes what the compiler permits through this particular reference.

| Declared view | Possible actual element type | Safe read type | Examples of permitted non-null writes |
|---|---|---|---|
| `List<Integer>` | Integer | Integer | Integer |
| `List<Number>` | Number | Number | Integer, Double |
| `List<Object>` | Object | Object | Integer, String, any object |
| `List<?>` | Unknown | Object | No arbitrary value |
| `List<? extends Number>` | Number, Integer, Double, … | Number | No arbitrary number |
| `List<? super Integer>` | Integer, Number, Object, … | Object | Integer |

An unknown element type stays consistent for a particular captured list. A `List<?>` might refer to a `List<String>`. A `List<Object>` must allow a string and an integer as far as the type checker is concerned. In either case, the implementation can independently reject mutation.

**Producer extends, consumer super (PECS)** describes the argument's role from inside the method.

1. If you take values out as `T`, accept `? extends T`.
2. If you put values in as `T`, accept `? super T`.
3. If you do both with caller-supplied values of the same type, start with `List<T>`.
4. If you only need operations such as `size()`, use `Collection<?>`. There is no meaningful relationship to name.

An upper bound does **not** freeze the container. You can call `clear()`, remove by index, or pass null to `add` at compile time. A particular list can reject those operations. Conversely, a lower bound says nothing about the origin of existing elements. A `List<Object>` receiving integer counts may already contain a string.

### 3.4 Bounds, inference and relationships

```java
// Illustrative
static <T extends Number & Comparable<? super T>> T larger(T a, T b) {
    return a.compareTo(b) >= 0 ? a : b;
}
```

The intersection requires both capabilities. A class bound, if present, comes first. Interfaces also use the keyword `extends` in a type parameter declaration. The compiler can call both `doubleValue()` and `compareTo` on a `T` here. Remove `Number` if all you need is ordering. That single change also admits dates and strings.

Why `Comparable<? super T>`? Suppose `PriorityJob` extends `Job` and inherits `Comparable<Job>`. Two priority jobs can compare through the base contract. Requiring `Comparable<PriorityJob>` would unnecessarily exclude them. Problem 2 works through this case.

A lower bound such as `<T super Integer>` is illegal. Use a wildcard at the use site. Also, repeating `T` does not force identical runtime classes. For `<T> void pair(T a, T b)`, inference can find a common supertype for mixed arguments. A parameter such as `List<T>` can impose a stronger equality constraint on the inferred type.

Java 8 already supports target typing in generic invocations. In Java 21, `List<String> names = new ArrayList<>();` infers String from the target. With `var names = new ArrayList<>();` there is no such target, so the result is `ArrayList<Object>`. Write `var names = new ArrayList<String>();` if that is the intended contract. Local `var` arrived in Java 10.

### 3.5 Wildcard capture

The compiler assigns a fresh internal type to an unknown argument during capture conversion. Diagnostics may call it `CAP#1`. The following expression can fail even though the value came from the same list.

```java
// Illustrative, deliberately rejected
static void restore(List<?> xs) {
    xs.set(0, xs.get(0));
}
```

The separate uses can have distinct captures. Introduce one helper type variable to hold the relationship across both operations. Problem 1 demonstrates a useful version. Two independent `List<?>` parameters could hold completely different types, so a helper cannot simply declare them equivalent.

## 4. Internal mechanics

### 4.1 What survives compilation?

```text
Illustrative source       List<String> ids = ...; String id = ids.get(0);
                                 |
javac                      checks element operations and infers types
                                 |
Erased invocation          List.get(int) returns Object
                                 |
Bytecode                   checkcast java/lang/String
                                 |
Runtime                    String or null passes, incompatible value throws
```

**Erasure** maps a parameterized type to its raw class or interface. A type variable erases to the erasure of its leftmost bound, normally Object when unbounded. For the earlier `larger`, the erased parameter and return types are Number. The compiler can insert a cast to Comparable to invoke the second bound's method. Changing the first bound in a published API can therefore change a JVM descriptor and break already compiled clients.

The JVM still checks ordinary class identity. Two instances created with `new ArrayList<String>()` and `new ArrayList<Integer>()` share the ArrayList class. There is no per-element String check inside ordinary `ArrayList.add`. An unchecked write can succeed long before a typed read fails. Discarding the result of `get` may require no cast at all.

Generic declarations can survive as class-file **Signature** metadata. Reflection can inspect the declared type of a field such as `List<Invoice> invoices` using `getGenericType()`. Calling `getClass()` on its value cannot certify that every element is an invoice. This distinction matters to serializers and dependency injection frameworks.

### 4.2 Bridges and overloads

Consider `Sink<T>.accept(T)` implemented by `TextSink.accept(String)`. The interface method erases to `accept(Object)`. To keep polymorphic calls working, javac emits a synthetic **bridge** in TextSink. Conceptually it casts the argument to String and forwards to the typed method. A bad raw caller can therefore fail at the bridge before the implementation body runs.

By contrast, overloading `send(List<String>)` and `send(List<Long>)` in one class produces the same erased parameter signature. No bridge can distinguish these overloads. Give the operations domain names such as `sendEmails` and `sendAccountIds`, or use distinct wrapper types.

### 4.3 Arrays, reifiability and varargs

A **reifiable** type has enough information available at runtime for the corresponding runtime type check. Examples include String, raw List and `List<?>`. A `List<String>` is non-reifiable.

| Expression | Result and reason |
|---|---|
| `Object[] a = new String[1]; a[0] = 42;` | Compiles through array covariance. The array knows its component class and throws `ArrayStoreException`. |
| `new List<String>[3]` | Rejected. An array store check could verify List but could not verify the String argument. |
| `new List<?>[3]` | Legal. Every List qualifies. |
| `new T()`, `new T[3]`, `T.class` | Rejected for a type variable. Supply a factory, array constructor reference or class token as appropriate. |
| `value instanceof List<?> xs` | Java 21 pattern for checking list shape. Elements still need validation. |
| `value instanceof List<String>` with Object input | Rejected because it would need an unchecked element-type test. |

One interview nuance since Java 16 is that some parameterized `instanceof` checks are legal. Given a `List<Integer> xs`, `xs instanceof ArrayList<Integer>` can test the implementation because the static type already constrains the argument. The runtime still does not inspect element types.

Generic varargs combine erased types with arrays. Consider this intentionally unsafe illustration.

```java
static String broken(List<String>... batches) {
    Object[] alias = batches;
    alias[0] = List.of(42);       // runtime component type is List for a normal call
    return batches[0].get(0);     // compiler expects String
}
```

For `broken(List.of("ok"))` the store succeeds, then the read fails. This is **heap pollution**. A parameterized reference now points to a value inconsistent with its declared type. Raw aliases and unchecked conversions are another common route.

Prefer a collection of batches. If varargs are genuinely useful, review all writes and escapes of the array. A method that only iterates its arguments and never exposes the array is a good candidate for `@SafeVarargs`. The annotation is a promise by the author. It adds no runtime guard. It is available for constructors and static or final methods, plus private instance methods since Java 9.

## 5. Implementation

Each named Java block is a complete independent file. Put the files in one empty folder with no package declaration. All examples are fictional. No Maven, Spring context or network access is needed.

### 5.1 Minimal program — ErasureDemo.java

```java
import java.util.Collections;
import java.util.List;

public class ErasureDemo {
    interface Sink<T> { void accept(T value); }

    static final class TextSink implements Sink<String> {
        public void accept(String value) { System.out.println(value); }
    }

    static String first(List<String> ids) { return ids.get(0); }

    public static void main(String[] args) throws Exception {
        Sink<String> sink = new TextSink();
        sink.accept(first(Collections.singletonList("pay-17")));
        boolean bridge = TextSink.class.getDeclaredMethod("accept", Object.class)
                                       .isBridge();
        if (!bridge) throw new AssertionError("Missing bridge");
        System.out.println("bridge=" + bridge);
    }
}
```

Run in PowerShell. Single quotes preserve the nested class name.

```powershell
javac --release 21 -Xlint:all -Werror ErasureDemo.java
java ErasureDemo
javap -c -p ErasureDemo
javap -c -p -v 'ErasureDemo$TextSink'
```

Expected program output

```text
pay-17
bridge=true
```

Look for `List.get:(I)Ljava/lang/Object;` followed by `checkcast` in `first`. In the nested class, locate `accept(java.lang.Object)` with `ACC_BRIDGE` and `ACC_SYNTHETIC`. It checks String and calls `accept(java.lang.String)`. These two casts protect different directions of data flow, a return from an erased collection and an argument entering a specialized implementation. The example assumes at least one ID. An empty input would fail at index zero.

### 5.2 Enterprise example — PaymentBatch.java

A reconciliation job converts authorized card payments into audit entries. Its source is card-specific, the mapper works on any payment, and the destination stores all audit events. Start with a simple loop for a single job. Extract a generic method when several jobs share the same ordering, failure and ownership rules.

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

public class PaymentBatch {
    interface Payment { String id(); }
    record Card(String id, long cents) implements Payment {}
    interface Event {}
    record Audited(String id) implements Event {}

    static <I, O> List<O> mapBatch(Iterable<? extends I> source,
                                   Function<? super I, ? extends O> mapper) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(mapper, "mapper");
        List<O> result = new ArrayList<>();
        for (I item : source) {
            O out = mapper.apply(Objects.requireNonNull(item, "item"));
            result.add(Objects.requireNonNull(out, "output"));
        }
        return List.copyOf(result);
    }

    public static void main(String[] args) {
        List<Card> cards = List.of(new Card("a", 900), new Card("b", 500));
        Function<Payment, Audited> audit = p -> new Audited(p.id());
        List<Event> events = mapBatch(cards, audit);
        if (!events.equals(List.of(new Audited("a"), new Audited("b"))))
            throw new AssertionError("order or content");
        if (!mapBatch(List.<Card>of(), audit).isEmpty())
            throw new AssertionError("empty batch");
        try {
            mapBatch(cards, c -> null);
            throw new AssertionError("accepted null result");
        } catch (NullPointerException expected) {
            if (!"output".equals(expected.getMessage())) throw expected;
        }
        System.out.println(events);
    }
}
```

```powershell
javac --release 21 -Xlint:all -Werror PaymentBatch.java
java PaymentBatch
```

Expected output is `[Audited[id=a], Audited[id=b]]`.

Read the signature from left to right. The source produces I. The mapper consumes I and produces O. The return type gives callers a concrete `List<O>`. In this call, the target requires O to be Event. A mapper producing Audited is acceptable because each Audited is an Event. Replacing the mapper with `Function<I,O>` would lose that flexibility for this target.

**Failure contract.** Encounter order and duplicates are preserved. A null item, null result or thrown mapper exception prevents a result from being returned. The private buffer keeps partial results away from callers. Previous mapper side effects would still be visible. Keep the mapper pure if all-or-nothing transformation matters. Validate business constraints such as positive amounts separately.

**Cost.** For n items, time is O(n) plus the total mapping cost. The buffer takes O(n) references and the returned snapshot can take another O(n). The snapshot is shallow and unmodifiable. For a large export, map bounded pages and define how a failed page resumes. A page boundary changes the failure contract.

**Java 8.** Replace records with ordinary classes implementing value equality, use `Arrays.asList` or `Collections.emptyList`, and wrap a defensive copy with `Collections.unmodifiableList(new ArrayList<>(result))`. Keep explicit null checks. An unmodifiable view of a shared mutable input would still reflect later mutations.

## 6. Alternatives and trade-offs

| Requirement | Prefer | Cost or limitation |
|---|---|---|
| Count any collection | `Collection<?>` | No element-specific operations |
| Read numbers from heterogeneous numeric sources | `Iterable<? extends Number>` | Cannot assume one particular numeric subtype or precision |
| Connect producer and consumer | Named T with PECS | Extra syntax earns its place only if callers benefit |
| Preserve a subtype in the result | `<T extends Payment> T choose(T a, T b)` | Mixed inputs may infer a broader type |
| Construct values with arguments or dependencies | `Function<Input,T>` or a domain factory | Caller supplies behavior and failure policy |
| Check one concrete runtime class | `Class<T>.cast` | Cannot validate nested element types, accepts null |
| Guard new writes through a legacy view | `Collections.checkedList(list, String.class)` | Existing items and writes through other aliases remain unchecked |
| Store many primitive counts | `int[]` or a primitive stream | Less flexible than generic collections, avoids per-element boxing |

For a public API, keep wildcards at inputs where they expand the set of valid callers. Returning `List<? extends Payment>` can be appropriate for an intentionally unknown subtype, but forces clients to handle capture. A snapshot of `List<Payment>` often gives a simpler contract. Neither return signature specifies mutability.

## 7. Production considerations

### Trace a delayed ClassCastException

1. Read the actual and expected classes in the exception. If their names look identical, compare their defining class loaders.
2. Locate the cast with `javap -c -p`. Check for an inserted cast on a read or a bridge on a callback.
3. Trace writers, including aliases held by caches, old adapters and deserializers. A stack trace usually points to detection. The corrupting call may have finished much earlier.
4. Compile the boundary with `-Xlint:rawtypes,unchecked`. Remove raw declarations, isolate genuinely unavoidable conversions and document what proves each safe. A class-wide suppression hides future violations.
5. Reproduce with a mixed batch. Add a test that fails at ingestion with the offending index. Monitor rejection counts by schema version and reason. Keep sensitive payloads and high-cardinality IDs out of metric labels.

### Boundaries the compiler cannot enforce

- **External data.** A cast to `List<Order>` cannot turn parsed maps into orders. Use a decoder configured with the full target type, then check required fields and business invariants. For untrusted input, use an allowlisted mapping from event kinds to known decoders and enforce input size limits.
- **Shared state.** A `List<T>` can still be changed concurrently. Validate and copy while the source is stable, using ownership or appropriate synchronization. A copy of references leaves mutable elements shared.
- **Library upgrades.** Compare old and new erased descriptors with `javap -s`. Recompile representative callers for source compatibility and run an already compiled client against the new binary for linkage compatibility. Both checks matter.
- **Performance.** Type parameters alone do not imply one specialized machine-code implementation per argument. Look first at boxing, copying, allocation rate and access patterns. Measure representative workloads before trading type safety for speed.

## 8. Interview questions and answers

### 1. What problem does a generic method solve beyond accepting Object?

It carries information from one position to another. With `<T> T identity(T x)`, a caller passing a String can receive a String without an explicit cast. With `Object identity(Object x)`, the signature loses that connection. The generic signature still cannot promise that the returned value is non-null or the very same instance.

### 2. Why can I pass a String array as Object[] but not a List<String> as List<Object>?

Arrays are covariant and enforce store checks against a runtime component class. An Object array reference can therefore fail on a write to a String array. Ordinary generic lists share erased implementations. Invariance prevents the equivalent unsafe alias at compile time. Use `List<?>` if the intended operation only inspects elements as objects.

### 3. How do raw List, List<?> and List<Object> differ?

A raw List exists for compatibility with pre-generics code and permits unchecked calls. A wildcard view safely hides an element type. A List of Object explicitly accepts arbitrary objects. Migrating raw parameters to wildcards is a useful first pass because the compiler reveals which methods actually require typed writes.

### 4. Can a producer be modified?

Yes. PECS describes type flow. A `List<? extends Payment>` can be cleared or have an element removed if its implementation permits. Adding a particular Card is unsafe because the list may hold only transfers. Use an unmodifiable snapshot if callers must be prevented from changing its structure.

### 5. Why does a consumer return Object when read?

For `List<? super Integer>`, one legal argument is `List<Object>`. The first element could be a URI. The lower bound guarantees that an Integer fits, and cannot guarantee that every pre-existing element is an Integer. If the method requires that guarantee, ask for `List<Integer>`.

### 6. When is a type variable better than a wildcard?

Use a name when it connects inputs, outputs or operations. A copy method needs a common T between source and destination. A method printing collection size needs no such relationship. A private helper can name the captured type for one operation while the public method keeps a simple wildcard signature.

### 7. Does erasure remove all generic information?

No. Executable method descriptors use erased types, but generic declarations may remain in metadata. Reflection can discover a declared `List<String>` field. It cannot establish that a particular list received through a raw API contains only strings. The distinction is between the declaration and the object currently referenced.

### 8. Why might a stack trace mention a method that appears twice in reflection?

A compiler may emit a bridge to preserve overriding after erasure. Check `Method.isBridge()` and `isSynthetic()`. A framework scanning handlers should resolve the user method and avoid registering one logical handler twice. A bridge can also explain a cast failure before the first line of the typed body.

### 9. Why can’t I catch a generic exception type?

A generic class cannot directly or indirectly extend Throwable. Catch dispatch needs runtime exception classes. A generic method can still declare `<E extends Exception> ... throws E` to propagate a caller-specific checked exception. A catch parameter cannot be the type variable E.

### 10. Is an unchecked cast ever defensible?

Sometimes a heterogeneous registry stores values under typed keys and the representation cannot express the key-to-value relationship. Prefer a private map and `key.cast(value)` on lookup for concrete class keys. If richer tokens require an unchecked operation, keep it local, explain how every writer preserves the invariant and test invalid registrations. A successful sample read proves little about other entries.

## 9. Production scenarios

### 1. A queue consumer receives maps where it expects orders

**Assumption.** The JSON decoder was given only `List.class`. The first call to `order.id()` fails.

**Response.** Inspect the decoder target and a sanitized failing fixture. Supply a full list-of-order type to the decoder or decode each item into the approved DTO explicitly. Validate IDs and schema versions. Record the failing index and route malformed messages to the configured rejection path. Replaying identical malformed bytes indefinitely wastes capacity. Retry infrastructure failures separately.

### 2. A shared library accepts only a list of base events

**Assumption.** The implementation iterates once and sends each event to an existing handler. Teams currently copy lists of subtypes just to satisfy the signature.

**Response.** Try `Iterable<? extends Event>` for a fixed event handler, or the generic dispatch signature from section 2 for caller-supplied handlers. If an existing public parameter changes from List to Iterable, preserve a forwarding List overload for binary compatibility. If the method actually appends a fallback event, keep the exact mutable contract or return a fresh result. Test both a subtype batch and a broader handler.

### 3. A vendor library appends unrelated values to a shared list

**Assumption.** Its raw API cannot yet be changed. The integration needs a list of strings.

**Response.** Hand the vendor a checked view of a fresh, private list. An incompatible write through the view fails immediately. Discard the temporary list on failure because earlier writes may have succeeded. If the vendor returns its own list, validate and copy every element as in problem 3. Neither strategy can stop mutations through an independently retained alias to shared storage.

### 4. A cache keyed by Class mixes two list payloads

**Assumption.** Both order lists and customer lists use `List.class` as their key.

**Response.** Use separate typed caches or domain wrappers such as `OrderBatch` and `CustomerBatch`. For a flexible registry, include full type information and schema version in the key and bind a validator to it. Evict or migrate incompatible entries. A class token for the outer container alone cannot distinguish these payloads.

## 10. Solved problems

### Problem 1 — Rotate a retry queue using wildcard capture

**Requirement.** A scheduler receives a non-null, exclusively owned `List<?>` that supports replacement. Move the oldest item to the end without losing duplicates or allocating a second list. Preserve empty and singleton lists. Example input `[A, B, A, C]` becomes `[B, A, C, A]`.

**Approach.** For production code, `Collections.rotate(xs, -1)` already expresses this operation. To understand capture, implement the shift explicitly. Removing index zero and appending fails on fixed-size lists. Repeated indexed access can also be quadratic on a linked list. Use two iterators, with the reader one position ahead.

**Complete program — RotateDemo.java**

```java
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;

public class RotateDemo {
    static void rotate(List<?> xs) { shift(xs); }

    private static <T> void shift(List<T> xs) {
        ListIterator<T> read = xs.listIterator();
        if (!read.hasNext()) return;
        T first = read.next();
        if (!read.hasNext()) return;
        ListIterator<T> write = xs.listIterator();
        while (read.hasNext()) {
            T next = read.next();
            write.next();
            write.set(next);
        }
        write.next();
        write.set(first);
    }

    public static void main(String[] args) {
        List<String> a = Arrays.asList("A", "B", "A", "C");
        rotate(a);
        if (!a.equals(Arrays.asList("B", "A", "C", "A")))
            throw new AssertionError(a);
        List<Integer> b = new LinkedList<>(Arrays.asList(1, null));
        rotate(b);
        if (!b.equals(Arrays.asList(null, 1))) throw new AssertionError(b);
        List<Integer> empty = new LinkedList<>();
        rotate(empty);
        List<Integer> one = Arrays.asList(7);
        rotate(one);
        if (!empty.isEmpty() || !one.equals(Arrays.asList(7)))
            throw new AssertionError();
        System.out.println(a);
    }
}
```

**Walkthrough.** The helper binds T once. Save A, then read B before overwriting slot zero. The intermediate contents are `[B,B,A,C]`, `[B,A,A,C]`, then `[B,A,C,C]`. The last write restores the saved A. Each replacement uses a value of the captured type, including null when supported.

**Cost and limits.** O(n) time and O(1) auxiliary space for ArrayList and LinkedList with constant-time iterator moves and replacement. Requires nonstructural replacement compatible with concurrent use of the two iterators in one thread. An unmodifiable list or a copy-on-write iterator may reject `set`. For a true FIFO workload, prefer a deque supporting efficient end operations.

### Problem 2 — Select the highest-priority job without losing its subtype

**Requirement.** Given jobs in encounter order, return the earliest job with maximal priority. A caller passing priority jobs should get an `Optional<PriorityJob>`, even if natural ordering is inherited from Job. Reject null jobs. Empty input returns an empty Optional.

**Approach.** Sorting a copy costs O(n log n) for general comparison sorting. A single scan remembers the current best. Accept a comparator defined on a supertype and offer a natural-order overload. This separates the business policy from the traversal.

**Complete program — BestJob.java**

```java
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

public class BestJob {
    static class Job implements Comparable<Job> {
        final String id;
        final int priority;
        Job(String id, int priority) { this.id = id; this.priority = priority; }
        public int compareTo(Job other) {
            return Integer.compare(priority, other.priority);
        }
    }

    static final class PriorityJob extends Job {
        PriorityJob(String id, int p) { super(id, p); }
    }

    static <T> Optional<T> best(Iterable<? extends T> jobs,
                                Comparator<? super T> order) {
        Objects.requireNonNull(order, "order");
        T winner = null;
        for (T job : jobs) {
            Objects.requireNonNull(job, "job");
            if (winner == null || order.compare(job, winner) > 0)
                winner = job;
        }
        return Optional.ofNullable(winner);
    }

    static <T extends Comparable<? super T>> Optional<T> best(
            Iterable<? extends T> jobs) {
        return best(jobs, Comparator.naturalOrder());
    }

    public static void main(String[] args) {
        PriorityJob a = new PriorityJob("A", Integer.MIN_VALUE);
        PriorityJob b = new PriorityJob("B", Integer.MAX_VALUE);
        PriorityJob c = new PriorityJob("C", Integer.MAX_VALUE);
        Optional<PriorityJob> top = best(Arrays.asList(a, b, c));
        if (top.get() != b) throw new AssertionError("tie");
        Comparator<Job> lowFirst = Comparator.reverseOrder();
        if (best(Arrays.asList(a, b), lowFirst).get() != a)
            throw new AssertionError("reverse");
        if (best(Collections.<PriorityJob>emptyList()).isPresent())
            throw new AssertionError("empty");
        try {
            best(Arrays.asList(a, null));
            throw new AssertionError("null accepted");
        } catch (NullPointerException expected) {
            if (!"job".equals(expected.getMessage())) throw expected;
        }
        System.out.println(top.get().id);
    }
}
```

**Walkthrough.** A starts as winner. B replaces A. C compares equal, so the strict positive check retains B. The output is `B`. Subtraction could overflow at these extreme priorities. `Integer.compare` handles both boundaries. The reverse comparator makes A maximal under the alternative order.

**Cost and limits.** O(n) time for constant-cost comparisons, n − 1 comparisons for n positive, O(1) extra space. Equal priority does not imply equal job identity. This natural ordering is inconsistent with identity-based equality, so a TreeSet using it could collapse distinct jobs. For a domain with multiple ranking policies, prefer explicit comparators and a unique tie-breaker where uniqueness matters.

### Problem 3 — Repair a polluted legacy batch

**Requirement.** An old integration returns Object. Accept only a list whose elements are non-null instances of the supplied reference class. Return an independent, unmodifiable snapshot. A batch such as `["ok", 42]` must fail at index 1 before any item reaches downstream processing.

**Approach.** An unchecked cast of the whole list would postpone failure. Check its shape, walk the elements once and use the token to check each value. Publish only the completed copy.

**Complete program — LegacyBatch.java**

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class LegacyBatch {
    static <T> List<T> decode(Object payload, Class<T> type) {
        Objects.requireNonNull(type, "type");
        if (type.isPrimitive())
            throw new IllegalArgumentException("reference type required");
        if (!(payload instanceof List<?> values))
            throw new IllegalArgumentException("expected list");
        List<T> copy = new ArrayList<>();
        int index = 0;
        for (Object value : values) {
            if (!type.isInstance(value))
                throw new IllegalArgumentException("invalid item " + index);
            copy.add(type.cast(value));
            index++;
        }
        return List.copyOf(copy);
    }

    static void reject(Object payload, String message) {
        try {
            decode(payload, String.class);
            throw new AssertionError("accepted bad payload");
        } catch (IllegalArgumentException ex) {
            if (!message.equals(ex.getMessage())) throw ex;
        }
    }

    public static void main(String[] args) {
        List<Object> source = new ArrayList<>(List.of("x", "x"));
        List<String> snapshot = decode(source, String.class);
        source.clear();
        if (!snapshot.equals(List.of("x", "x"))) throw new AssertionError();
        if (!decode(List.of(), String.class).isEmpty()) throw new AssertionError();
        reject(List.of("ok", 42), "invalid item 1");
        source.add(null);
        reject(source, "invalid item 0");
        reject("x", "expected list");
        reject(null, "expected list");
        try {
            snapshot.add("y");
            throw new AssertionError("mutable");
        } catch (UnsupportedOperationException expected) {
            System.out.println("validated " + snapshot);
        }
    }
}
```

**Walkthrough.** The pattern binds a wildcard list. For the mixed input, the first item passes and enters the private buffer. Integer fails the String check. The exception includes the zero-based index and leaves the payload out of the message. For valid input, clearing the original list does not change the returned `[x, x]`. The program prints `validated [x, x]`.

**Cost and limits.** O(n) time for ordinary list traversal, O(n) temporary space and O(n) output references. The source must remain stable during traversal. The token checks assignability, so Number accepts Integer. Use `Integer.class` for boxed integers because `int.class` has no object instances. For nested lists, apply a second validation layer. A class token cannot encode `List<String>`.

### Run all three solutions

```powershell
javac --release 21 -Xlint:all -Werror RotateDemo.java BestJob.java LegacyBatch.java
java RotateDemo
java BestJob
java LegacyBatch
```

Expected output in order

```text
[B, A, C, A]
B
validated [x, x]
```

## 11. Quick revision

| If the interviewer asks… | Start with… |
|---|---|
| Why invariance? | A broader writable alias could insert a sibling type. |
| Which wildcard? | Draw an arrow from source to method to destination. Source extends, destination super. |
| Why name T? | Preserve a relationship that independent question marks lose. |
| What is CAP#1? | A compiler name for one captured unknown. Bind it in a helper. |
| Where did the cast come from? | Inspect the typed read or synthetic bridge after erasure. |
| Why did a bad write succeed? | Look for raw aliases, unchecked casts or generic arrays. |
| What survives at runtime? | Ordinary classes and possibly declaration metadata. Validate external values separately. |

**A 30-second answer to the opening question**

“I can pass a batch of cards to a payment auditor because every card is a payment. I declare the batch as a producer and the auditor as a consumer, joined by one type variable. That lets the compiler reject a card-only auditor for a mixed payment batch. If the data arrives from outside Java, I validate it before it enters this typed API.”

**Common traps** include using `List<Object>` to mean any list, treating an upper bound as an immutability guarantee, suppressing warnings across a whole module and expecting a class token to check nested types.

## 12. References

- [Java SE 21 Language Specification, chapter 4](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html#jls-4.4) covers bounds, arguments, erasure, reifiability, raw types and subtyping in §§4.4–4.10. [§4.12.2](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html#jls-4.12.2) explains heap pollution.
- [JLS §5.1.10](https://docs.oracle.com/javase/specs/jls/se21/html/jls-5.html#jls-5.1.10) defines capture conversion. [Chapter 18](https://docs.oracle.com/javase/specs/jls/se21/html/jls-18.html) details type inference.
- [JLS §8.4.8.3](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.4.8.3) covers overriding and erasure restrictions. [§15.20.2](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.20.2) explains the modern instanceof rule.
- [JVM Specification §4.7.9](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.7.9) describes Signature attributes. [Oracle's bridge method example](https://docs.oracle.com/javase/tutorial/java/generics/bridgeMethods.html) illustrates dispatch with Java 8 syntax.
- Java 21 API documentation for [Class](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Class.html), [Collections](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collections.html), [List](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html) and [SafeVarargs](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/SafeVarargs.html) gives the runtime contracts.

## Java 25 LTS addendum

### Typed request context and the limits of inference

**ScopedValue<T>** became permanent in Java 25 after previews in Java 21–24. A useful example for §3 is a typed request key shared down a call stack. The type parameter checks values at compile time. The scoped binding controls which value a caller sees at runtime.

**Run on JDK 25** · Save as `Scope25.java` and run `java Scope25.java`.

```java
public class Scope25 {
    record Tenant(String id) {}
    private static final ScopedValue<Tenant> CURRENT = ScopedValue.newInstance();

    static String tenantId() { return CURRENT.get().id(); }

    public static void main(String[] args) {
        ScopedValue.where(CURRENT, new Tenant("A")).run(() -> {
            ScopedValue.where(CURRENT, new Tenant("B")).run(() -> {
                if (!tenantId().equals("B")) throw new AssertionError();
            });
            System.out.println(tenantId());
        });
        if (CURRENT.isBound()) throw new AssertionError("binding leaked");
    }
}
```

The inner binding temporarily hides A. Its exit restores A, which the program prints. On leaving the outer call there is no binding. Calling get unbound throws NoSuchElementException. The key's type prevents binding a String where a Tenant is required. Keeping the key private limits who can rebind it. The bound object can still be mutable, so choose an immutable context.

**Inference trap.** With `var key = ScopedValue.newInstance();` there is no target to constrain T, so javac infers `ScopedValue<Object>`. Use the explicit field type above or `var key = ScopedValue.<Tenant>newInstance();` for a local. Unlike a method parameter, this context is implicit. Prefer ordinary parameters when only one or two callers need the value. Do not assume arbitrary executor submissions inherit bindings.

**Interview check.** Did primitive patterns introduce `List<int>`? No. Primitive patterns are still preview in Java 25. Type arguments remain reference types and erasure still applies. The new generic API changes how context is bound, not how objects retain generic arguments.

See [ScopedValue and binding lifetime](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ScopedValue.html) and [Java 25 language feature status](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Next · A05](A05-collections-and-internals.md)

[Previous · A03 — Strings and exception handling](A03-strings-and-exception-handling.md) · [Volume A progress](../../PROGRESS.md)

**A04 generated.** Reading status is tracked separately. Next recommended chapter is **A05 — Collections and internals** (P0). Use `NEXT` to generate A05 or `READ AND NEXT` to confirm A04 as read and generate A05.

**Verification.** All five complete programs compiled with Temurin 21.0.5 using `--release 21 -Xlint:all -Werror` and passed their self-checks. Bytecode inspection confirmed the String casts and synthetic bridge. Separate compiler probes reproduced the capture, invariance and overload errors. ErasureDemo, RotateDemo and BestJob also compiled with `--release 8`. No Java 8 runtime, external service or performance benchmark was used.
