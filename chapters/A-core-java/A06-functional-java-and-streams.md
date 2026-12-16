# A06 — Functional Java and Streams

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Stream gatherers and bounded concurrency. The original examples retain their stated release targets.

## 1. Metadata and learning objectives

**Volume A · Core Java and language foundations · P0 (essential)**

- **Background** · A04 on generic functions and A05 on collection order. The examples revisit the relevant rules.
- **Baseline** · Java 21, with Java 8 alternatives. All named programs are standalone, use only the JDK and include self-checks. Other fragments illustrate individual expressions.
- **Audience** · Senior backend developers, technical leads and architects reviewing batch processing and service code.

By the end, you should be able to read a lambda from its target type, trace demand through a pipeline, choose an aggregation strategy, prove a reduction works after splitting, and explain when a loop is easier to operate in production.

[Fundamentals](#3-fundamentals) · [Execution](#4-internal-mechanics) · [Programs](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked solutions](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A team adds an audit callback to a report. Tests show the right count, yet no audit records appear.

```java
// Illustrative. Assume orders is an ArrayList.
long total = orders.stream().peek(audit::record).count();
```

The list already knows its size. Since peek cannot change the number of elements, a stream implementation can compute the count without visiting a single order. Even a sequential pipeline can skip every callback here.

A stream describes a computation over a source. The terminal operation determines what result must be produced. Intermediate functions describe how to get there. **If an action is essential, give it an explicit execution and failure policy.** For the report, separate the count from the required audit writes. Decide what to do if write 17 fails after 16 successes.

Interviewers often change an apparently simple requirement. What happens if the input is empty, two rows share an ID, the stream runs in parallel, or a fallback makes a remote call? The hard part is preserving the business rule through those changes.

## 3. Fundamentals

### 3.1 Functional interfaces and target typing

A functional interface has one abstract function contract. Default and static methods do not add abstract operations. Abstract declarations corresponding to public Object methods do not count toward that contract. For instance, Comparator can declare equals and still take a lambda for compare. The optional `@FunctionalInterface` annotation asks the compiler to reject changes that break this property.

| Interface | Method shape | Backend example |
|---|---|---|
| `Predicate<T>` | `test(T) → boolean` | Is the invoice overdue? |
| `Function<T,R>` | `apply(T) → R` | Extract a customer ID |
| `Consumer<T>` | `accept(T) → void` | Write a record |
| `Supplier<T>` | `get() → T` | Build a fallback value on demand |
| `UnaryOperator<T>` | `T → T` | Normalize a name |
| `BinaryOperator<T>` | `(T,T) → T` | Merge two summaries |
| `BiFunction<T,U,R>` | `(T,U) → R` | Combine a quote and a discount |
| `ToLongFunction<T>` | `T → long` | Read an amount without boxing the result |

A lambda gets its parameter and result types from the surrounding context. The same expression can satisfy different interfaces.

```java
// Illustrative, using java.util.function and java.util.List
Function<String, Integer> boxed = String::length;
ToIntFunction<String> primitive = String::length;
Predicate<String> valid = s -> s != null && !s.isBlank();
Function<String, String> clean = String::strip;
Function<String, Integer> width = clean.andThen(String::length);
```

`width.apply("  ok ")` strips first, then measures, giving 2. `f.andThen(g)` applies f before g. `f.compose(g)` applies g before f. Predicate.and and Predicate.or short-circuit, so a null check can protect the next predicate.

The declaration `var length = String::length` lacks a target type. An overloaded method accepting two unrelated functional interfaces of the same shape can also leave a lambda ambiguous. Assign the function to a named, explicitly typed local or redesign the overloads.

### 3.2 Method references and captured state

| Form | Equivalent lambda for this use |
|---|---|
| Static `Integer::parseInt` | `s -> Integer.parseInt(s)` |
| Bound receiver `prefix::concat` | `s -> prefix.concat(s)` for a stable, non-null prefix |
| Unbound receiver `String::startsWith` | `(s, p) -> s.startsWith(p)` |
| Constructor `ArrayList<String>::new` | `() -> new ArrayList<String>()` when targeting a Supplier |

A bound reference evaluates its receiver when the reference is created. If `prefix` is null, creating `prefix::concat` fails immediately. A lambda accessing a null receiver in its body can instead fail when invoked. Prefer a lambda when it makes such timing or argument order clearer.

Captured local variables must be final or effectively final. A captured list reference can stay fixed while its contents change. That mutation can still race. A lambda uses the enclosing meaning of `this`. An anonymous inner class introduces its own instance.

A standard Function.apply cannot propagate an arbitrary checked IOException. At an I/O boundary, use a loop with explicit exception handling, a domain-specific throwing interface, or a deliberate translation preserving the cause. Returning null on every error can turn failed imports into silently missing records.

### 3.3 From source to result

| Operation | Cardinality for each input | What it expresses |
|---|---|---|
| `filter` | Zero or one | Retain matching values |
| `map` | One | Transform each value, possibly producing null |
| `flatMap` | Zero to many | Replace each input with the contents of a stream |
| `mapToLong` | One primitive | Continue as a LongStream |
| `distinct` | At most one per equality class overall | Remove duplicates by equality |
| `sorted` | Same total | Establish encounter order by comparison |
| `limit(k)` | At most k overall | Bound the output |

If each order has a list of lines, `orders.stream().map(Order::lines)` produces a stream of lists. Adding `.flatMap(List::stream)` produces individual lines. An empty list contributes nothing. If an order's lines field itself is null, invoking List.stream on it fails. Decide whether that case means malformed input or an empty order before flattening.

`mapToLong(Row::cents).sum()` avoids boxing each mapped amount. It still uses long arithmetic, which can wrap on overflow. Primitive streams offer sum, average and summaryStatistics. An empty IntStream.sum returns zero, while average returns an empty OptionalDouble. An empty average and a measured average of zero have different meanings.

### 3.4 Optional as a result contract

Use `Optional<T>` when a method may legitimately find no value and its caller must decide how to proceed. A method promising Optional should return an Optional instance even for absence.

```java
// Illustrative. findAddress returns Optional<Address>.
Optional<String> city = findCustomer(id)
    .flatMap(Customer::findAddress)
    .map(Address::city)
    .filter(s -> !s.isBlank());
String display = city.orElseGet(() -> lookupDefaultCity(id));
```

- `of` rejects null. `ofNullable` converts it to empty. Optional.map also converts a null mapper result to empty. Optional.flatMap requires a non-null Optional result and avoids an extra wrapper.
- `orElse(load())` evaluates load before the method call even when a value is present. `orElseGet(this::load)` invokes load only for absence. A Supplier can run again on another call. It does not cache the result.
- `orElseThrow(() -> new MissingCustomer(id))` expresses a mandatory value. Preserve infrastructure failures as errors if absence has a distinct business meaning.
- `Stream<Optional<T>>` can be flattened with `flatMap(Optional::stream)` from Java 9 onward. On Java 8, use `filter(Optional::isPresent).map(Optional::get)` together. Keep the presence check close to the access.

Avoid using an empty Optional to represent every failure mode. For a payment provider, declined, timed out and unknown payment ID need different recovery decisions.

## 4. Internal mechanics

### 4.1 Lazy evaluation and short-circuiting

A collection holds values. Calling stream creates a single-use traversal pipeline. Intermediate calls usually build stages without walking the source. A terminal operation such as collect, count, findFirst or anyMatch requests a result. After consuming a stream, obtain a fresh one from the source for a second computation. Reuse may raise IllegalStateException.

Consider a sequential ordered pipeline filtering even numbers, multiplying them by ten, and selecting the first result greater than 30.

```text
Conceptual trace, one possible traversal

input      even?      times 10      > 30?      first match
  1         no
  2         yes          20          no
  3         no
  4         yes          40          yes          40
  6         traversal can stop before this element
```

Stateless stages can be fused so each element flows through several functions without a temporary list between them. This trace illustrates demand. It is no guarantee of an exact callback count, especially in parallel.

Stateful stages change the picture. A general sorted operation on unsorted data needs to see the whole input before producing the first result. Distinct remembers seen elements and can emit early in a sequential traversal. On an ordered parallel stream, preserving the first representative may require substantial coordination.

For an increasing infinite sequence, `limit(10).sorted()` finishes. Placing sorted before limit can prevent any output. On a finite unsorted source, sorting the first ten and finding the globally smallest ten answer different questions. For a global minimum use min. For a small global top K, consider the bounded heap in A05.

### 4.2 Splitting work

A Spliterator traverses elements and can hand off part of its remaining input through trySplit. Characteristics such as ORDERED, SIZED and SUBSIZED allow execution strategies to account for order and known lengths. An array-backed source can usually divide into similar-sized ranges cheaply. Uneven work per element can still leave workers idle.

```text
Conceptual parallel sum

                [2, 4, 6, 8]
                 /        \
             [2, 4]       [6, 8]
               6            14
                 \        /
                   20
```

The most recent parallel or sequential mode setting determines the mode of the whole pipeline at execution. A mid-pipeline sequential call does not create a materialized boundary. To run separate phases with different policies, finish the first computation and explicitly start another.

Parallel execution on a normal application thread commonly uses the shared ForkJoinPool common pool in OpenJDK. The Stream API does not offer a per-pipeline executor parameter. Avoid relying on worker identity or automatic propagation of request-scoped ThreadLocal values.

### 4.3 Reduction laws an interviewer can test

`reduce` combines values into a result. A correct split must give the same answer as a single pass under the chosen equivalence rule.

1. **Identity.** For addition use zero. With a seed of 10, summing [1, 2] in one pass gives 13, while splitting and adding (10 + 1) and (10 + 2) gives 23. Apply a one-time fee after reduction.
2. **Associativity.** Regrouping must preserve the answer. (10 − 3) − 2 gives 5, but 10 − (3 − 2) gives 9. A sequential subtraction fold can appear correct until the reduction splits.
3. **Order.** Associativity permits regrouping. Commutativity permits swapping. String concatenation is associative but order-sensitive. An ordered reduction can preserve sequence without requiring commutativity.
4. **Compatibility.** In `reduce(identity, accumulator, combiner)`, the accumulated result type U can differ from input T. For any partial result u and element t, combining u with the result of accumulating t into the identity must equal accumulating t directly into u.

```java
// Illustrative. Integer result, String elements.
int length = words.parallelStream().reduce(
    0, (subtotal, word) -> subtotal + word.length(), Integer::sum);
```

For subtotal 7 and word "cat", direct accumulation gives 10. Combining 7 with (0 + 3) also gives 10. Here `mapToInt(String::length).sum()` says the same thing more simply.

Floating-point addition can change with grouping because each step rounds. Even checked long addition can fail for one grouping of mixed signs while another grouping stays in range. For exact totals use a proven numeric bound or exact arithmetic and apply the agreed rounding policy at the appropriate business boundary.

### 4.4 Mutable reduction with collectors

A Collector<T,A,R> accepts elements of type T, stores partial state in A and produces R. For an ordinary non-concurrent parallel reduction, the framework can confine each mutable container to one task while collecting. The partial containers are then merged.

| Component | Job | Example for a list snapshot |
|---|---|---|
| Supplier | Create a fresh container | New ArrayList |
| Accumulator | Incorporate one input | Append |
| Combiner | Merge partial states | Append right list to left and return left |
| Finisher | Produce the public result | List.copyOf |
| Characteristics | Declare valid execution assumptions | No IDENTITY_FINISH when a copy is required |

`CONCURRENT` means the same accumulation container can accept concurrent updates. `UNORDERED` means the collection operation does not require encounter order. `IDENTITY_FINISH` allows the finisher to be skipped. These characteristics make promises about correctness. Declaring CONCURRENT on an ordinary ArrayList accumulator is unsafe.

Using a mutable ArrayList as the identity in parallel reduce is a separate mistake. The same identity reference can participate in several partial reductions. A collector supplier provides distinct containers. If a built-in collector already expresses the result, prefer it over implementing these contracts manually.

## 5. Implementation

Each named block is a complete file. Save the five files together without a package declaration. Section 10 includes the compile commands and expected output. All domains are fictional.

### 5.1 Minimal example — DemandDemo.java

This program checks the computed results. It prints the peek observation separately because a particular number of invocations is not portable.

```java
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class DemandDemo {
    public static void main(String[] args) {
        List<Integer> inputs = Arrays.asList(1, 2, 3, 4, 6);
        AtomicInteger visits = new AtomicInteger();
        long size = inputs.stream().peek(x -> visits.incrementAndGet()).count();
        int first = inputs.stream()
                .filter(x -> x % 2 == 0)
                .map(x -> x * 10)
                .filter(x -> x > 30)
                .findFirst().orElse(-1);
        if (size != 5 || first != 40) throw new AssertionError();

        AtomicInteger calls = new AtomicInteger();
        Supplier<String> load = () -> {
            calls.incrementAndGet();
            return "default";
        };
        Optional<String> cached = Optional.of("hit");
        String eager = cached.orElse(load.get());
        String lazy = cached.orElseGet(load);
        if (!eager.equals(lazy) || calls.get() != 1) throw new AssertionError();
        if (!Optional.<String>empty().orElseGet(load).equals("default")
                || calls.get() != 2) throw new AssertionError();
        System.out.println("size=" + size + ", first=" + first +
                           ", peek=" + visits.get() + ", loads=" + calls.get());
    }
}
```

The first load is wasted because the present value wins. The present orElseGet does no work. The empty orElseGet performs the second load. The AtomicInteger is a diagnostic probe. Making its increment atomic cannot force execution of peek.

### 5.2 Enterprise report — SettlementReport.java

A reconciler receives validated, deduplicated rows in one currency. For each merchant, return the total captured amount and the count of rejected rows. Include merchants with only rejected rows. The last requirement determines where the filter belongs.

```java
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import static java.util.stream.Collectors.*;

public class SettlementReport {
    record Row(String merchant, long cents, boolean captured) {
        Row {
            if (merchant == null || merchant.isBlank() || cents < 0 ||
                    cents > 1_000_000_000L)
                throw new IllegalArgumentException("invalid settlement");
        }
    }
    record Totals(long cents, long rejected) {}

    static Map<String, Totals> report(Stream<Row> rows) {
        return rows.collect(groupingBy(Row::merchant, TreeMap::new,
            teeing(filtering(Row::captured, summingLong(Row::cents)),
                   filtering(r -> !r.captured(), counting()),
                   Totals::new)));
    }

    public static void main(String[] args) {
        List<Row> rows = List.of(new Row("B", 700, false),
                                 new Row("A", 500, true),
                                 new Row("A", 250, true),
                                 new Row("A", 300, false));
        Map<String, Totals> expected = Map.of("A", new Totals(750, 1),
                                              "B", new Totals(0, 1));
        Map<String, Totals> actual = report(rows.stream());
        if (!expected.equals(actual) || !actual.equals(report(rows.parallelStream())))
            throw new AssertionError(actual);
        if (!report(Stream.empty()).isEmpty()) throw new AssertionError();
        System.out.println(actual);
    }
}
```

**Walkthrough.** groupingBy creates a group for B before either downstream filter runs. Its amount collector receives no captured rows and yields zero. Its rejection count is one. A gets 500 + 250 cents, with the rejected 300 excluded. The two collectors run over the same group and teeing hands their finished values to the Totals constructor.

An upstream `filter(Row::captured)` would remove B altogether and destroy the rejection counts. Moving an operation earlier for efficiency can change which groups exist.

**Assumptions and costs.** The report accepts at most one million rows per batch by upstream contract. With the per-row maximum enforced above, the largest sum is 10¹⁵ cents, within long range. The method itself does not limit stream length. Enforce the batch limit at ingestion or use an exact sum for unbounded sources. For n rows and g merchants, sequential TreeMap grouping takes O(n log(g + 1)) time with bounded key comparisons and O(g) state. Parallel execution can allocate multiple partial maps and pay extra merging costs.

**Version choices.** Java 8 already has groupingBy, counting and summingLong. Downstream filtering arrived in Java 9 and teeing in Java 12. On Java 8 a loop with computeIfAbsent and a small mutable accumulator per merchant can preserve all groups. Use an ordinary value class for the final totals. When the source is a database, compare this design with a grouped query that returns only the required totals.

## 6. Alternatives and trade-offs

| Requirement | Prefer | Detail to defend |
|---|---|---|
| Transform each record | map | One result per record, including possible nulls |
| Expand orders to lines | flatMap | Preserve the order ID explicitly if later stages need it |
| Return one scalar | sum, min, max or reduce | Define empty input behavior |
| Group all rows by merchant | groupingBy | Storing lists retains every row |
| Count rows by merchant | groupingBy with counting | Keep one count per observed key |
| Split success and failure | partitioningBy | Both Boolean keys exist, even on empty input |
| Index by unique ID | toMap | Duplicate keys throw unless a merge rule is supplied |
| Build a mutable list | toCollection(ArrayList::new) | Explicitly choose mutability and implementation |
| Build an unmodifiable list | Stream.toList() in Java 16+ | Preserves encounter order when defined, can contain nulls |
| Reject null elements in an unmodifiable result | Collectors.toUnmodifiableList() in Java 10+ | Fails on null |
| Perform remote calls with retries | Explicit orchestration | Bound concurrency, handle timeouts and track partial failure |

Collectors.toList() makes no guarantee of mutability or concrete type. Migrating code that appends to its result to Stream.toList() can expose an UnsupportedOperationException. Choose a collection contract explicitly.

A groupingBy result normally contains only observed classifier keys. With partitioningBy, even an empty source gives true and false entries. For a downstream counting collector, both counts start at zero. Avoid assuming a concrete map type or iteration order unless the collector contract or supplied map factory establishes it.

## 7. Production considerations

### Decide whether to parallelize

1. Establish a sequential baseline and check whether CPU work dominates. Parallel streams are plausible for large, easily split sources with expensive independent computation.
2. Inspect the cost of merging. Grouping a few highly skewed keys can create contention in a concurrent collector. Combining many partial maps can cost more than traversal. groupingByConcurrent is unordered, and the resulting lists are not guaranteed safe for later concurrent mutation.
3. Check ordering and short-circuit requirements. findFirst on ordered data preserves the first match. findAny can accept any match. Calling unordered relaxes an order constraint without shuffling the data.
4. Measure under representative request concurrency. Compare throughput, tail latency, CPU utilization, allocation, pool contention and result equivalence. Use a proper microbenchmark for CPU kernels and a service load test for shared resource effects.

### Protect effects and resources

- A stateful predicate such as `filter(x -> seen.add(x.id()))` depends on traversal history. A concurrent set can prevent corruption and still choose a different winning payload in a parallel run. Define the winner explicitly.
- A parallel forEach can run actions concurrently and out of encounter order. forEachOrdered preserves the terminal action order of an ordered pipeline. Upstream functions may still run on workers. Neither operation adds rollback or retry semantics.
- Avoid assuming that a Spring transaction, logging context or security context follows work onto another thread. For blocking work use explicit concurrency controls tied to downstream capacity. A stream of repository calls can also hide an N+1 query pattern.
- For file-backed streams, close the owner even after a short-circuit or exception. A terminal operation consumes a stream but need not close it.

```java
// Illustrative method body, with Path file and an IOException policy.
try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
    return lines.filter(s -> !s.isBlank()).findFirst();
}
```

An ordinary collection stream generally owns no external resource. For a file, returning the lazy pipeline from inside the try block would let the caller receive a closed stream. Return the result, or document and transfer resource ownership explicitly.

## 8. Interview questions and answers

### 1. Can the same lambda be both a Function and a Consumer?

An expression like `s -> list.add(s)` can target a Consumer that ignores the boolean result or a Function returning Boolean. The target determines whether the result is used. A block with an explicit return can clarify the value-returning form, while a block ending in a statement expresses the void form.

### 2. Why does Java require captured locals to be effectively final?

The lambda can outlive the invocation that created it. A captured local supplies a value, including a reference value. Java prevents reassignment of that local after capture in ways that would require a shared mutable local variable. Object state behind the captured reference can still change, so thread safety needs its own argument.

### 3. What does laziness buy us?

Several stateless transformations can operate on one element at a time and stop when the terminal result is known. This can avoid intermediate collections and unnecessary work. A stateful stage such as a global sort can force materialization, and a size-based count can skip transformations altogether.

### 4. How does Optional.map differ from Stream.map?

Optional represents zero or one present non-null value. A null mapping result becomes empty. A reference stream can contain null elements, so mapping a value to null can leave a null in the pipeline. Selecting that null with findFirst can throw because Optional cannot represent a present null.

### 5. Why does allMatch return true for an empty stream?

There is no element that violates the predicate. Similarly noneMatch is true and anyMatch is false. A rule requiring at least one approver and unanimous approval must check both non-emptiness and agreement. For a reusable collection, check isEmpty before starting the stream.

### 6. When would you use reduce without an identity?

When there is no honest default answer. Finding a maximum score with a seed of zero gives a false result for all-negative input. Use max or the identity-free reduce overload and let the caller handle an empty Optional.

### 7. Is a parallel collector safe if its accumulator is an ArrayList?

It can be. A non-concurrent collector can accumulate into independently supplied lists and merge them after each partial computation. Mutating one captured ArrayList from parallel forEach has no such isolation. Check container ownership and the collector characteristics.

### 8. Does a parallel stream always produce unordered output?

No. An ordered source can retain encounter order through map and toList even if workers finish out of order. A terminal forEach has different guarantees. Distinguish the order of the final data, the order of callback execution and the order of externally visible writes.

### 9. How do you choose a merge function for toMap?

Start with the business reason keys can repeat. Reject invalid duplicates, sum independent quantities or select a winner by an explicit total ordering. The merge must support regrouping for parallel reduction. A latest-timestamp policy also needs a deterministic tie rule if timestamps can match.

### 10. When is a loop preferable?

When control flow is the main concern. A file importer may need a line number, a capped error list, checked exception translation, checkpoints and a stop-after-N-errors policy. A loop can make those decisions explicit. Pure transformations of the validated rows can still use streams.

## 9. Production scenarios

### 1. A report loses merchants with zero sales

**Assumption.** The source contains rejected rows for those merchants. Compare upstream filtering with downstream filtering in SettlementReport. Group first and filter inside the aggregate. If a merchant has no rows at all, initialize from the merchant directory or use an outer join. A collector cannot invent a missing merchant.

### 2. A deployment raises latency after a parallelStream change

**Assumption.** The mapper calls a remote pricing service. Compare pool activity, remote timeouts and downstream connection waits before and after the change. Restore the sequential baseline if it is safer. Evaluate a batch API or bounded execution with deadlines and cancellation. Retry only operations with understood failure and idempotency semantics.

### 3. A support team sees inconsistent customer names after deduplication

**Assumption.** Several events for one ID carry different names. A shared set in a parallel filter chooses whichever thread reaches it first. Replace that policy with maximum version and a stable secondary key. If identical versions can represent conflicting facts, flag the conflict for reconciliation instead of arbitrarily choosing a name.

### 4. A lookup cache reports a high hit rate but the database remains busy

**Assumption.** The fallback uses `cached.orElse(repository.load(id))`. Instrument the repository call separately from hits. Change to `orElseGet(() -> repository.load(id))` when the lookup is required only on a miss. Test both branches. Concurrent misses can still trigger several loads, so investigate request coalescing if necessary.

## 10. Solved problems

### Problem 1 — Flatten approved orders and count units

**Problem.** Approved orders contain lists of product lines. Sum quantities by SKU, ignore cancelled orders and emit keys alphabetically. In the sample, approved orders contain A×2, B×1 and A×3. A cancelled order contains B×9. Expected totals are A×5 and B×1.

**Approach.** Filter whole orders first. Flatten only their lines. Use toMap with an explicit addition rule and a TreeMap factory. A plain two-argument toMap would throw on the second A.

**Complete program — Units.java**

```java
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class Units {
    record Line(String sku, long units) {
        Line {
            if (sku == null || sku.isBlank() || units <= 0)
                throw new IllegalArgumentException("invalid line");
        }
    }
    record Order(boolean approved, List<Line> lines) {
        Order { lines = List.copyOf(lines); }
    }

    static Map<String, Long> totals(List<Order> orders) {
        return orders.stream()
                .filter(Order::approved)
                .flatMap(o -> o.lines().stream())
                .collect(Collectors.toMap(Line::sku, Line::units,
                                          Math::addExact, TreeMap::new));
    }

    public static void main(String[] args) {
        List<Order> input = List.of(
            new Order(true, List.of(new Line("A", 2), new Line("B", 1))),
            new Order(false, List.of(new Line("B", 9))),
            new Order(true, List.of()),
            new Order(true, List.of(new Line("A", 3))));
        Map<String, Long> result = totals(input);
        if (!result.equals(Map.of("A", 5L, "B", 1L))) throw new AssertionError();
        if (!totals(List.of()).isEmpty()) throw new AssertionError();
        try {
            totals(List.of(new Order(true, List.of(
                new Line("A", Long.MAX_VALUE), new Line("A", 1)))));
            throw new AssertionError("overflow missed");
        } catch (ArithmeticException expected) {
            System.out.println(result);
        }
    }
}
```

**Walkthrough.** The cancelled order disappears before expansion. The empty order contributes zero lines. The first A installs 2 and the next A merges 3 into that value. The output is `{A=5, B=1}`. Because units are strictly positive, any intermediate sum exceeding long range also implies the final total exceeds the range. Reject the batch on overflow.

**Cost.** For n orders, l approved lines and u observed SKUs, traversal and aggregation cost O(n + l log(u + 1)) with bounded SKU comparisons. The result takes O(u) space. No list of all flattened lines is created.

### Problem 2 — Select a deterministic latest event per account

**Problem.** An unordered feed contains multiple status updates per account. Pick the highest version. For equal versions, the domain defines the lexicographically greatest event ID as the winner. Assume an event ID identifies immutable content. Return winners in account order.

**Approach.** The last encountered item is unreliable on an unordered feed. Define a comparator over version and ID, then merge by maximum. A maximum under this ordering is associative, commutative for the stipulated immutable events, and unchanged by an exact repeat.

**Complete program — LatestEvent.java**

```java
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class LatestEvent {
    record Event(String account, long version, String id) {
        Event {
            if (account == null || account.isBlank() || version < 0 ||
                    id == null || id.isBlank())
                throw new IllegalArgumentException("bad event");
        }
    }

    static Map<String, Event> winners(Stream<Event> events) {
        Comparator<Event> rank = Comparator.comparingLong(Event::version)
                                            .thenComparing(Event::id);
        return events.collect(Collectors.toMap(Event::account,
                Function.identity(), BinaryOperator.maxBy(rank), TreeMap::new));
    }

    public static void main(String[] args) {
        Event a = new Event("A", 4, "e1");
        Event b = new Event("A", 4, "e2");
        Event c = new Event("B", 1, "e3");
        List<Event> input = List.of(a, b, c, b, new Event("A", 3, "e9"));
        Map<String, Event> expected = Map.of("A", b, "B", c);
        if (!winners(input.stream()).equals(expected) ||
            !winners(input.reversed().parallelStream().unordered()).equals(expected) ||
            !winners(Stream.empty()).isEmpty()) throw new AssertionError();
        winners(input.stream()).forEach((key, e) ->
                System.out.println(key + "=" + e.id()));
    }
}
```

**Walkthrough.** For A, e2 beats e1 on the secondary key. Its repeated delivery leaves the winner unchanged. Version 3 loses despite ID e9. B has only e3. Sorting the output keys by account is independent of how each winner was chosen.

**Edge cases and cost.** Lexical order makes e9 greater than e10. Use a numerical sequence if numeric order is required. If an ID can carry conflicting content, validate that invariant separately. For n events and u accounts, sequential time is O(n log(u + 1)) and result space is O(u) with bounded key lengths. Parallel execution adds partial maps and merge work.

### Problem 3 — Fix a parallel average

**Problem.** A latency dashboard averages shard averages. Shard one contains 10 and 20 ms. Shard two contains 90 ms. The unweighted average of 15 and 90 is 52.5 ms. The correct result is (10 + 20 + 90) / 3 = 40 ms. Empty input should produce no measurement.

**Approach.** For ordinary data, start with `stream.mapToLong(Long::longValue).average()`. To expose the merge law and detect integer overflow, implement a collector storing a sum and count. Merge by adding corresponding fields and divide once in the finisher.

**Complete program — MeanLatency.java**

```java
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalDouble;
import java.util.stream.Collector;

public class MeanLatency {
    static final class Stats {
        long sum;
        long count;

        void add(long millis) {
            if (millis < 0) throw new IllegalArgumentException("latency");
            sum = Math.addExact(sum, millis);
            count = Math.incrementExact(count);
        }

        Stats merge(Stats other) {
            sum = Math.addExact(sum, other.sum);
            count = Math.addExact(count, other.count);
            return this;
        }

        OptionalDouble finish() {
            return count == 0 ? OptionalDouble.empty()
                              : OptionalDouble.of((double) sum / count);
        }
    }

    static Collector<Long, Stats, OptionalDouble> mean() {
        return Collector.of(Stats::new, Stats::add, Stats::merge, Stats::finish);
    }

    public static void main(String[] args) {
        List<Long> values = Arrays.asList(10L, 20L, 90L);
        double sequential = values.stream().collect(mean()).getAsDouble();
        double parallel = values.parallelStream().collect(mean()).getAsDouble();
        if (sequential != 40.0 || parallel != sequential) throw new AssertionError();
        if (Collections.<Long>emptyList().stream().collect(mean()).isPresent())
            throw new AssertionError();
        Stats left = new Stats();
        left.add(10);
        left.add(20);
        Stats right = new Stats();
        right.add(90);
        if (left.merge(right).finish().getAsDouble() != 40.0)
            throw new AssertionError("unequal shards");
        try {
            Arrays.asList(Long.MAX_VALUE, 1L).stream().collect(mean());
            throw new AssertionError("overflow missed");
        } catch (ArithmeticException expected) {
            System.out.println("mean=" + parallel);
        }
    }
}
```

**Walkthrough.** The partial states are (30, 2) and (90, 1). Their merge yields (120, 3). An empty state (0, 0) leaves any state unchanged. Each supplier returns a fresh Stats and the collector has no CONCURRENT characteristic. The direct merge test exercises a specific split regardless of the machine's worker count.

**Limits and cost.** Nonnegative observations make checked overflow consistent across regroupings. The double conversion may round very large values. Reject a failed batch and discard its partial state. Running time is O(n), sequential extra space O(1), and parallel state O(p) for p simultaneously retained partial containers. A mean alone cannot recover percentiles.

### Run all five programs

```powershell
javac --release 21 -Xlint:all -Werror DemandDemo.java SettlementReport.java Units.java LatestEvent.java MeanLatency.java
java DemandDemo
java SettlementReport
java Units
java LatestEvent
java MeanLatency
```

Example output on Java 21. The peek count is implementation-dependent.

```text
size=5, first=40, peek=0, loads=2
{A=Totals[cents=750, rejected=1], B=Totals[cents=0, rejected=1]}
{A=5, B=1}
A=e2
B=e3
mean=40.0
```

## 11. Quick revision

| Interview cue | Answer to lead with |
|---|---|
| Lambda type | Look for the target functional interface. |
| Missing audit callback | The result may be computed without traversing peek. |
| Nested values | map preserves a wrapper, flatMap flattens a level. |
| No match | Express absence separately from zero or an execution failure. |
| Wrong parallel total | Test identity, regrouping and accumulator/combiner compatibility. |
| Wrong parallel mean | Merge sum and count, divide once. |
| Empty groups | Downstream filtering preserves observed keys. |
| Two Boolean buckets | partitioningBy supplies both, even for empty input. |
| Duplicate map keys | Specify rejection, aggregation or deterministic selection. |
| Stream list mutability | Request ArrayList explicitly if callers need to append. |

**Interview-ready answer.** “I start with the result contract and a sequential implementation. For a merchant report I group before filtering so rejected-only merchants remain visible. I verify the collector on empty input and uneven partitions, then compare sequential and parallel results. I would parallelize only after measuring the CPU benefit and merge cost under concurrent traffic. Audit and payment writes need explicit failure handling.”

## 12. References

- The Java 21 [stream package guide](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/package-summary.html) covers laziness, side effects, ordering and reduction. The [Stream API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/Stream.html) specifies count optimizations, terminal operations and reduction laws.
- The [Collector contract](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/Collector.html) defines equivalence after splitting and the rules for mutable state. [Collectors](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/Collectors.html) describes grouping, partitioning, merging and downstream collectors.
- The [functional interface package](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/function/package-summary.html) lists function shapes and primitive specializations. [Optional](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Optional.html) specifies mapping and fallback behavior. [Spliterator](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Spliterator.html) covers traversal, splitting and characteristics.
- For deeper study, see [JLS §9.8 on functional interfaces](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html#jls-9.8), [§15.13 on method references](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.13) and [§15.27 on lambda expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.27).

## Java 25 LTS addendum

### Stateful intermediate operations with stream gatherers

Stream gatherers were previewed in Java 22 and 23 and became permanent in Java 24. A **Collector** finishes a pipeline by producing a result. A **Gatherer** is an intermediate operation that can keep state and emit zero or more results for downstream operations. Consider grouping invoice IDs into batches before mapping each batch to a request.

**Run on JDK 25** · Save as `Windows25.java` and run `java Windows25.java`.

```java
import java.util.List;
import java.util.stream.Gatherers;

public class Windows25 {
    public static void main(String[] args) {
        var ids = List.of(1, 2, 3, 4, 5);
        var batches = ids.stream().gather(Gatherers.windowFixed(2)).toList();
        var pairs = ids.stream().gather(Gatherers.windowSliding(2)).toList();
        if (!batches.equals(List.of(List.of(1, 2), List.of(3, 4), List.of(5))))
            throw new AssertionError(batches);
        if (pairs.size() != 4 || !pairs.get(1).equals(List.of(2, 3)))
            throw new AssertionError(pairs);
        var shortInput = ids.stream().limit(1)
                .gather(Gatherers.windowSliding(2)).toList();
        if (!shortInput.equals(List.of(List.of(1)))) throw new AssertionError();
        System.out.println(batches);
    }
}
```

Output is `[[1, 2], [3, 4], [5]]`. Fixed windows do not overlap. Sliding windows give [1,2], [2,3], [3,4], [4,5]. A nonempty input shorter than the requested sliding window still produces one short window. Filter by size if a calculation requires complete pairs. Empty input produces no windows.

**Cost and effects.** For n items and window width w, retaining every full sliding window can keep O(nw) references. Process windows incrementally if the final list is unnecessary. `Gatherers.mapConcurrent(limit, mapper)` uses virtual threads, caps concurrent mapper calls and preserves encounter order. A slow early result can delay ordered output. Cancellation of work already in progress is best effort. Keep idempotency and retry decisions separate from the concurrency limit.

**Interview check.** Can a gatherer replace a database page limit? No. If the source already materialized a million entities, downstream windows cannot recover that memory. Bound retrieval at the source as well.

See [JDK 24 stream changes](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html), [Gatherer](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/stream/Gatherer.html) and [the built-in Gatherers](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/stream/Gatherers.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · A05 — Collections and internals](A05-collections-and-internals.md) · [Volume A progress](../../PROGRESS.md)

**A06 generated.** Next is [A07 — Java 8 to 25 evolution](A07-java-8-to-25-evolution.md) (P0). See [progress](../../PROGRESS.md) for the next ungenerated chapter.

**Verification.** All five standalone programs extracted from this file compiled with javac 21.0.5 using `--release 21 -Xlint:all -Werror`. Their checks passed and the output matched section 10. DemandDemo and MeanLatency also compiled with `--release 8`. No native Java 8 run, service load test or performance benchmark was performed.
