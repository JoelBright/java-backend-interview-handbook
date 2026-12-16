# C01 — Complexity, arrays and hashing

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · A04 on generics and A05 on collections are useful. The chapter restates the relevant contracts and complexity assumptions.
- **Environment** · JDK 25, standard library only. Six standalone programs and one cross-check harness. No build tool, third-party library or preview flags are required.
- **Audience** · Senior backend developers and technical leads who need to explain a solution, defend its correctness and adapt it as requirements change.

By the end, you should be able to derive a time bound from the operations performed, choose between an array and a map, explain exactly what a map entry means, and solve both counting and longest-range variants of subarray sum K.

[Complexity](#3-fundamentals) · [Derivations](#4-internal-mechanics) · [Examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Four worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A reconciliation service receives signed adjustments in cents.

```text
index          0    1    2    3    4
adjustment    +3   -1   +2   -2   +3
target         3
```

Three questions sound similar but require different answers.

| Question | Answer | What must be remembered? |
|---|---|---|
| Do two distinct entries add to 3? | No. No earlier entry complements a later entry. | Previously seen values or their positions |
| How many contiguous nonempty ranges sum to 3? | Three. They are [0,1), [2,5) and [4,5). | Count of each previous prefix sum |
| Which of those ranges is longest? | [2,5), covering 2, −2, 3 | Earliest boundary for each prefix sum |

A pair can skip elements. A contiguous subarray cannot. Throughout this chapter `[left, right)` includes left and excludes right. Its length is right − left.

The most useful question to ask before reaching for a HashMap is **what fact about the past would let me answer the current question in one lookup?** Then decide which part of that fact matters. Keeping only the latest index loses earlier candidates. Keeping only distinct keys loses multiplicity. Storing every index wastes memory if a single count is sufficient.

## 3. Fundamentals

### 3.1 What Big-O actually says

Let n be the input length. A time bound describes how the amount of work grows with n under stated assumptions. Big-O gives an asymptotic upper bound, Ω a lower bound and Θ a tight bound. A linear scan is also O(n²), but Θ(n) conveys more information when the entire input must be scanned.

Best, worst, expected and amortized costs answer different questions.

- **Best case.** An early-return search finds the target at its first comparison.
- **Worst case.** The target is missing and the search must inspect every candidate.
- **Expected cost.** The analysis makes an assumption about a distribution or random process. For hashing, explain the assumption of good key dispersion and bounded-cost hash and equality operations.
- **Amortized cost.** Expensive occasional operations are spread across a sequence. An array-backed list can grow by copying many references yet offer amortized constant-time append.

Expected and amortized can both apply to the same algorithm. A growing hash table can have well-distributed keys and still occasionally resize. A particular insertion can be slower than the average over a long sequence.

| Growth | Example | At n = 100,000, illustrative work units |
|---|---|---:|
| O(1) | Read a known valid array index | 1 |
| O(log n) | Repeatedly halve the search range | About 17 halvings |
| O(n) | Accumulate a sum | 100,000 visits |
| O(n log n) | Typical comparison sorting target | About 1.66 million at base 2 |
| O(n²) | Check every distinct unordered pair | 4,999,950,000 pairs |
| O(n³) | Recompute each subarray sum from scratch | About 166.7 trillion element visits |

These are counts for particular algorithms, not timing predictions. A cache-friendly loop can beat a map for a small array. Conversely, no plausible constant-factor improvement makes enumerating five billion candidate pairs a comfortable default for an interactive request.

### 3.2 Derive the cost rather than counting loops

**Triangular work.** A pair loop with i from 0 through n − 1 and j from i + 1 through n − 1 inspects

```text
(n − 1) + (n − 2) + ... + 1 + 0 = n(n − 1) / 2
```

That is Θ(n²) when fully traversed. Early return can reduce the best case. If n is an int, calculate the count as `(long) n * (n - 1) / 2`. Assigning the result of an already overflowed int multiplication to long is too late.

**Independent inputs.** Scanning an expected file of size n and an actual file of size m costs Θ(n + m) visits. Comparing each expected row with each actual row costs Θ(nm). Do not collapse independent sizes into n unless you define the relationship.

**Nested loops can be linear.** Suppose an outer loop advances right once per item, and an inner loop only advances left, never resetting it. If left moves at most n times overall, there are at most 2n pointer advances. The proof depends on monotonic movement. C02 applies this argument to sliding windows.

**Output-sensitive work.** If z matching pairs must be returned, writing them costs Ω(z). With n zeros and target zero, every distinct pair matches. A function returning one pair, a count, or a full list of pairs has three different output contracts.

### 3.3 State the space bound precisely

Distinguish input storage, auxiliary space, retained indexes, output and temporary allocations. Let u denote distinct input values, d distinct prefix sums, R the size of a bounded key domain and z the output size.

| Strategy | Auxiliary or retained state | Output |
|---|---|---|
| Linear scan for maximum | O(1) | O(1) |
| Count values in a dense bounded domain | O(R) | Depends on whether all buckets are returned |
| Find one pair with a hash index | O(u) | O(1) |
| Precompute n + 1 prefix sums | O(n) retained index | O(1) per scalar query |
| Count subarrays with a running prefix and map | O(d) | O(1) |
| Materialize all matching index pairs | Often O(n) index | Θ(z), potentially quadratic |

An algorithm allocating a small temporary object on each iteration can have O(1) peak auxiliary space if previous temporaries are no longer live, yet allocate O(n) objects over the run. B01 and B02 explain why allocation rate and retained size lead to different production behavior.

### 3.4 Java arrays and arithmetic

- An array has a fixed length. Valid indices are 0 through length − 1. A zero-length array is valid. A null reference is a separate input case.
- An int array starts with zeros. If zero is a valid index, an index table needs a distinct missing marker. Fill with −1 or store index + 1. A frequency table can usually use zero directly.
- `int[]` stores primitive elements. `Integer[]` stores references and can contain null. A generic HashMap uses reference types, so boxing, node storage and table capacity matter.
- `int[][]` is an array of references to rows. Rows can differ in length or be null. Traversal cost depends on the total number of visited cells.
- `Arrays.sort(values)` changes the supplied array. Cloning a one-dimensional primitive array copies all elements. Cloning an array of object references shares the referenced objects.
- Java int addition and subtraction can wrap silently. Widen **before** the operation. For example, `long sum = (long) a + b;`. For long inputs requiring overflow detection, consider Math.addExact or a wider representation.

A sum of any contiguous range of a Java int array fits in long because the length is at most Integer.MAX_VALUE and each magnitude is at most 2³¹. The number of nonempty subarrays, n(n + 1)/2, also fits in long for that length range. The intermediate expression must use long arithmetic, for example `(long) n * (n + 1L) / 2`.

A long target can itself approach Long.MIN_VALUE or Long.MAX_VALUE. Computing prefix − target may then wrap despite a safe prefix. The worked subarray solutions reject targets outside a conservative attainable range first. This is an arithmetic guard, not a claim that every target inside that range is attainable.

## 4. Internal mechanics

### 4.1 Direct addressing versus hashing

Suppose every event has a numeric status between 100 and 599. A frequency table of 500 integers can index a category by status − 100. Check the range first. Construction and a complete scan cost O(R), so counting n events and enumerating all categories costs O(n + R). If R is fixed at 500, storage is constant relative to n.

Now suppose the key is a sparse external customer ID. Allocating an array through the largest observed ID can be wasteful or impossible. A HashMap stores mappings for keys that actually occur. A hash narrows the lookup to candidates. Equality distinguishes different keys that land in the same bucket. Equal keys must have equal hashes, but equal hashes need not imply equal keys.

For bounded-cost keys with good distribution, the examples use expected O(1) lookup and expected amortized O(1) insertion. The Java API does not promise a universal constant-time worst case. Poor dispersion or costly comparisons can change the result. A string key's first hash and an equality comparison may depend on its length. For variable-length identifiers, account for input characters and key comparisons as well as row count.

Java 25 offers `HashMap.newHashMap(expectedMappings)` for a credible estimate of distinct mappings. Do not allocate for the full input length by habit when most records repeat. HashMap iteration depends on capacity as well as size. LinkedHashMap is useful when first-seen order forms part of the output contract.

### 4.2 Derive Two Sum by solving for the missing value

For a current value x at index j, an earlier valid value must be target − x. One lookup can replace scanning all earlier positions.

```text
Input [4, 1, 4, 7], target 8

j    x    need    map before lookup     decision
0    4      4     {}                    remember 4 → 0
1    1      7     {4→0}                 remember 1 → 1
2    4      4     {4→0, 1→1}            return (0,2)
```

**Invariant.** Before processing j, the table contains only indices strictly smaller than j. Looking up before inserting is what prevents a single 4 from pairing with itself. A repeated value is legal when it comes from a different position.

If the requirement changes from one pair to the number of pairs, map each earlier value to a frequency. For three copies of 4, the successive contributions are 0, 1 and 2. The count is three index pairs but only one distinct value pair. Always clarify which interpretation the interviewer wants.

### 4.3 Prefix sums turn ranges into differences

Define P[0] = 0 and P[i + 1] = P[i] + a[i]. P[r] is the sum of everything before boundary r. Subtracting P[l] cancels the part before l.

```text
values               3   -1    2   -2    3
boundary          0    1    2    3    4    5
prefix P          0    3    2    4    2    5

sum[1,5) = P[5] − P[1] = 5 − 3 = 2
sum[2,5) = P[5] − P[2] = 5 − 2 = 3
```

For target k, rearrange the equality.

```text
P[r] − P[l] = k
P[l]        = P[r] − k     with l < r
```

This is the same complement idea as Two Sum, applied to earlier cumulative totals. The initial zero represents the boundary before any input has been consumed. Without it, ranges starting at index zero disappear.

### 4.4 Walk through count and longest together

For the opening array and target 3, start with frequency {0 → 1} and earliest boundary {0 → 0}. At each boundary query both maps **before** recording the new prefix.

| Right boundary r | P[r] | Needed P[l] | Earlier matching boundaries | Added count | Longest ending here |
|---:|---:|---:|---|---:|---|
| 1 | 3 | 0 | 0 | 1 | [0,1) |
| 2 | 2 | −1 | None | 0 | None |
| 3 | 4 | 1 | None | 0 | None |
| 4 | 2 | −1 | None | 0 | None |
| 5 | 5 | 2 | 2 and 4 | 2 | [2,5) |

The count is three. The longest is [2,5), length three. The two copies of prefix 2 are essential for counting. For maximizing length, only its first occurrence at boundary 2 matters. Overwriting it with boundary 4 would shorten the candidate to length one.

| Question about a range ending at r | Map value for each earlier prefix |
|---|---|
| Does any valid range exist? | Membership in a set |
| How many valid ranges exist? | Frequency |
| Which is the longest? | Earliest boundary |
| Which is the shortest nonempty match for this r? | Latest strictly earlier boundary |
| Which are all the matching ranges? | All earlier boundaries, with output-sensitive cost |

### 4.5 Why a familiar window rule fails on signed input

For nonnegative values, extending a window cannot decrease its sum. With signed values that property disappears. Consider [5, −2] with target 3. A rule that immediately drops 5 because the sum exceeds 3 loses the only solution. A prefix-frequency lookup works regardless of the sign of the next element.

Even for nonnegative inputs, zeros create multiplicity. In [0, 0, 3], three different nonempty ranges ending at the final position sum to 3. A window implementation that adds one per right endpoint undercounts. Use a method whose proof matches the input and the desired output.


## 5. Implementation

Save each complete listing in a file named after its public class in one empty directory. For the first two programs, run the following with a JDK 25 toolchain.

```sh
javac --release 25 -Xlint:all -Werror RangeSums.java Reconcile.java
java RangeSums
java Reconcile
```

### 5.1 RangeSums.java — repeated queries on one snapshot

A scan is ideal for one total. For q queries covering most of the same array, repeated scans can cost Θ(nq). Build a prefix index once for Θ(n + q) total time and Θ(n) retained space. Each query takes constant time and returns a single long. Empty ranges are legal here.

```java
import java.util.Objects;

public class RangeSums {
    private final long[] prefix;

    public RangeSums(int[] values) {
        Objects.requireNonNull(values);
        prefix = new long[Math.addExact(values.length, 1)];
        for (int i = 0; i < values.length; i++) {
            prefix[i + 1] = prefix[i] + values[i];
        }
    }

    public long sum(int left, int right) {
        Objects.checkFromToIndex(left, right, prefix.length - 1);
        return prefix[right] - prefix[left];
    }

    public static void main(String[] args) {
        int[] input = {3, -1, 2, -2, 3};
        RangeSums index = new RangeSums(input);
        input[2] = 99;
        if (index.sum(2, 5) != 3 || index.sum(5, 5) != 0
                || new RangeSums(new int[0]).sum(0, 0) != 0
                || new RangeSums(new int[]{Integer.MAX_VALUE, 1})
                        .sum(0, 2) != 2147483648L) {
            throw new AssertionError();
        }
        try {
            index.sum(2, 6);
            throw new AssertionError("Invalid boundary accepted");
        } catch (IndexOutOfBoundsException expected) {
            System.out.println("RangeSums OK");
        }
    }
}
```

The program prints `RangeSums OK`. The constructor reads the source once and retains only derived totals. Later changes to the input have no effect. Concurrent mutation during construction could still mix versions. The extra boundary requires a representable, allocatable array of length n + 1. Checked length arithmetic catches integer overflow. Available heap and JVM array limits remain separate constraints.

### 5.2 Reconcile.java — missing and extra deliveries

Two batch manifests contain event identifiers. A retry can repeat an identifier. Comparing sets would declare [A, A, B] and [A, B] equal. Instead, return **expected occurrences minus delivered occurrences** per ID. Positive means missing, negative means extra. Omit balanced IDs. Preserve first appearance across the expected manifest followed by the delivered manifest.

```java
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class Reconcile {
    public static Map<String, Long> differences(
            List<String> expected, List<String> delivered) {
        var delta = new LinkedHashMap<String, Long>();
        for (String id : expected) {
            delta.merge(Objects.requireNonNull(id), 1L, Long::sum);
        }
        for (String id : delivered) {
            delta.merge(Objects.requireNonNull(id), -1L, Long::sum);
        }
        delta.values().removeIf(value -> value == 0L);
        return Collections.unmodifiableMap(delta);
    }

    public static void main(String[] args) {
        var result = differences(List.of("B", "A", "A", "C"),
                                 List.of("A", "B", "B", "D"));
        if (!result.equals(Map.of("B", -1L, "A", 1L, "C", 1L, "D", -1L))
                || !List.copyOf(result.keySet()).equals(List.of("B", "A", "C", "D"))
                || !differences(List.of("A"), List.of("A")).isEmpty()) {
            throw new AssertionError();
        }
        System.out.println(result);
    }
}
```

Expected output is `{B=-1, A=1, C=1, D=-1}`. B briefly reaches zero on its first delivery. Removing it immediately would move it behind C when the second B arrives. Filtering once at the end preserves the required order. The wrapper exposes a read-only view of a locally owned map whose mutable reference never escapes separately.

For n expected rows, m delivered rows and u distinct bounded-length IDs, expected time is O(n + m), with O(u) working state. The result contains z nonzero mappings. The backing table may retain capacity for u keys even when z is small. With long-lived sparse results, consider copying the survivors into a fresh insertion-ordered map.

## 6. Alternatives and trade-offs

| Requirement | Approach | Cost and limitation |
|---|---|---|
| One range query | Scan the range | Θ(length) time, O(1) space |
| Many queries over fixed data | Prefix array | Θ(n) build, O(1) query. One edit may invalidate a whole suffix |
| Frequent point updates and range totals | Fenwick tree | O(log n) per update or prefix query, O(n) storage |
| Pair in sorted values | Move two ends inward | O(n) time and O(1) extra space. Tie policy may require extra handling |
| Pair in unsorted values | Earlier index by value | Expected O(n) time, O(u) space. Keeps original indices |
| Dense bounded frequencies | Primitive counters | O(n + R) including initialization. Validate keys before indexing |
| Sparse frequencies in sorted key order | TreeMap | O(log u) per operation for bounded-cost comparisons. Comparator defines key equivalence |
| Signed ranges with a given sum | Prefix map | Expected O(n) time and O(d) space. Choose the stored value according to the question |

Sorting a copy can simplify a pair search, but recovering original positions requires carrying indices or reconstructing them. A two-pointer scan over sorted values can return a different valid answer from a scan ordered by original right index.

**Java 8 comparison.** Map.merge, putIfAbsent, getOrDefault, Optional and OptionalInt already exist in Java 8. For a Java 8 port, use explicit local types, ordinary immutable result classes with value equality, manual bounds checks and older collection factories. Use a regular HashMap constructor in place of newHashMap. The algebra and invariants stay the same.

## 7. Production considerations

1. **Bound work before allocation.** Limit payload bytes, rows, key lengths and distinct IDs. Validate dense key ranges using widened arithmetic before allocating a table. A tiny request describing a huge numeric interval can otherwise trigger a huge allocation.
2. **Make identity explicit.** Keep key fields used by equals and hashCode stable. Specify case, whitespace and tenant boundaries. Combining two tenants' event IDs can hide discrepancies. Keep raw identifiers out of metric labels and routine logs.
3. **Preserve sequence semantics.** A local map per call avoids shared updates. A concurrent map alone cannot enforce the order of a prefix scan. Give each scan a stable ordered snapshot. For cross-batch queries, explicitly retain the running total and earlier boundaries or define a reset point.
4. **Measure distinctness.** Monitor rows, distinct prefixes, result size, elapsed time and rejected batches. If memory rises, compare inputs of equal length consisting of zeros and of ones. They produce one and n + 1 distinct prefixes respectively. Inspect allocation profiles for boxing and map entries.
5. **Define failure behavior.** A partial count presented as final is misleading. Reject an oversized job or route it to bounded offline processing. For reconciliation, partition both inputs by the same ID rule. For contiguous ranges, arbitrary partitioning by value destroys order.
6. **Revisit numeric assumptions for streams.** A single int array has a length bound. An unbounded stream of long amounts has neither that bound nor the same arithmetic guarantees. Define a retention window, use checked arithmetic or wider totals, and specify what happens on overflow.

## 8. Interview questions and answers

### 1. Is Big-O synonymous with worst case?

No. First specify the function being bounded, such as expected lookup cost or worst-case scan cost. Big-O supplies an asymptotic upper bound on that function. A tight bound makes a stronger statement.

### 2. Can two loops be faster than one?

Yes. Two complete scans of an array perform 2n visits. A single loop that calls a linear search over the input on every iteration can take quadratic time. Count the work hidden inside each operation.

### 3. Why can a HashMap lookup be slower than expected?

Poor dispersion concentrates candidate keys. Long or expensive comparisons increase work per candidate. Even with well-distributed keys, memory locality can favor an array. I would state the hashing assumptions and measure with representative key distributions.

### 4. When would you prefer a frequency array?

When the domain is small, dense and validated. An array avoids boxed keys and values. For a very large sparse domain, initialization and storage can outweigh the scan itself.

### 5. Why does Two Sum inspect the map first?

The lookup must see only earlier positions. With [4] and target 8, inserting first would let index zero match itself. With [4, 4], the second item correctly finds the first.

### 6. Can you solve first unique with one pass over the input?

Yes, if I store count per key in an insertion-ordered map and then scan its entries. With a replayable array I prefer a plain frequency map and a second input pass. Neither version can declare the first item unique before later repetitions are ruled out.

### 7. Why store an empty prefix when the answer excludes empty ranges?

The empty prefix represents a valid left boundary at zero. Looking up before recording the current boundary guarantees positive length. These rules handle different ends of the range.

### 8. Why can a frequency exceed the number of elements?

There are n + 1 prefix boundaries. All zeros produce the same prefix at every boundary. Moreover, the number of matching ranges can grow quadratically. I use long for both frequency and answer.

### 9. How would you return every matching range?

Store a list of earlier boundaries per prefix and emit one result for each matching boundary. Expected work is O(n + z) with O(n) index space and Θ(z) materialized output. A callback can reduce retained output if the consumer keeps up.

### 10. How do you defend the correctness of the longest-range solution?

For a fixed right boundary, every valid start has exactly the required prefix. The smallest matching start maximizes length. Retaining the first start for each prefix therefore preserves the best candidate for every possible end. Comparing these candidates yields a global optimum.

## 9. Production scenarios

### 1. A retry doubled one delivery, but both manifests contain the same IDs. What would you check?

Confirm whether the report counts delivery attempts or distinct business events. For attempts, compare signed frequencies and report extras. For business events, deduplicate by the agreed event identity first. Preserve the raw attempt count for investigation and flag conflicting payloads under one identity.

### 2. A report fails only when a batch contains refunds. Why?

Check whether the implementation discards a range as soon as its sum exceeds the target. Replay [5, −2] at target 3. If refunds are legal, replace that rule with prefix differences and compare the repaired report against a direct enumeration on small historical samples. Recompute affected reports from the same ordered snapshot.

### 3. Splitting one file among workers reduced the count. Can you just add their answers?

Only if ranges must stay inside a chunk. In [1] followed by [2], neither worker sees the sum 3 locally. For a global count, start with a sequential scan across the chunk boundary. If parallelism is essential, count crossing ranges by matching nonempty left suffix sums with complementary nonempty right prefix sums, multiplying their frequencies. Combine adjacent chunks in order and account for the extra summary storage.

### 4. A dashboard serves stale totals after corrections. How would you fix it?

Tag the prefix index with the source revision. For occasional edits, rebuild off the request path and atomically publish the completed index with its revision. If rebuilding fails, expose the last successful revision or reject requests requiring newer data. For heavy updates consider a tree with coordinated reads and writes, then measure query latency and update contention.

## 10. Solved problems

All four programs accept a non-null int array and leave it unchanged. Null is a caller error and throws NullPointerException. Each result has O(1) output size. Expected time assumes well-dispersed hashes for fixed-width keys. The direct search versions appear together in the test harness.

### 10.1 TwoSum.java — return original indices

Find two distinct indices i < j whose values sum to k. Prefer the earliest j, then the earliest i. Return an empty Optional if no pair exists. For [2, 2, 7, 7] at 9 return (0,2).

Try each right index and all smaller left indices in ascending order for O(n²) time and constant auxiliary space. Replace the inner scan with the earliest index for each value. Reject impossible targets before subtraction. A long complement outside the int domain cannot be present, and narrowing it could create a false hit.

```java
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;

public class TwoSum {
    public record Pair(int left, int right) {}

    public static Optional<Pair> find(int[] a, long k) {
        Objects.requireNonNull(a);
        if (k < 2L * Integer.MIN_VALUE || k > 2L * Integer.MAX_VALUE) {
            return Optional.empty();
        }
        var first = new HashMap<Integer, Integer>();
        for (int j = 0; j < a.length; j++) {
            long need = k - a[j];
            if (need >= Integer.MIN_VALUE && need <= Integer.MAX_VALUE) {
                Integer i = first.get((int) need);
                if (i != null) return Optional.of(new Pair(i, j));
            }
            first.putIfAbsent(a[j], j);
        }
        return Optional.empty();
    }

    public static void main(String[] args) {
        int max = Integer.MAX_VALUE;
        if (!find(new int[]{2, 2, 7, 7}, 9).orElseThrow().equals(new Pair(0, 2))
                || find(new int[]{4}, 8).isPresent()
                || find(new int[]{max, 1}, Integer.MIN_VALUE).isPresent()
                || find(new int[]{max, max}, 2L * max).isEmpty()
                || find(new int[]{1, 2}, Long.MIN_VALUE).isPresent()) {
            throw new AssertionError();
        }
        System.out.println("TwoSum OK");
    }
}
```

The second 2 leaves the original mapping 2 → 0 intact. The first 7 finds it at j = 2. No earlier right endpoint succeeded, so both tie rules hold. Expected O(n) time and O(u) auxiliary space.

### 10.2 FirstUnique.java — first value occurring once

Return the smallest index whose value occurs exactly once, or −1 if none exists. For [7, 9, 7, 4] return 1. The answer is an index, so negative input values remain legal.

A direct approach compares each candidate with all other positions in O(n²) worst-case time. Instead, count all occurrences and revisit the input in its original order.

```java
import java.util.HashMap;
import java.util.Objects;

public class FirstUnique {
    public static int index(int[] a) {
        Objects.requireNonNull(a);
        var counts = new HashMap<Integer, Integer>();
        for (int value : a) counts.merge(value, 1, Integer::sum);
        for (int i = 0; i < a.length; i++) {
            if (counts.get(a[i]) == 1) return i;
        }
        return -1;
    }

    public static void main(String[] args) {
        if (index(new int[]{7, 9, 7, 4}) != 1 || index(new int[0]) != -1
                || index(new int[]{0, 0}) != -1 || index(new int[]{-1}) != 0) {
            throw new AssertionError();
        }
        System.out.println("FirstUnique OK");
    }
}
```

The completed counts are 7 → 2, 9 → 1 and 4 → 1. The first scan establishes final frequencies. The second skips 7 and reaches 9 before 4, independently of map iteration order. A value occurs at most n times, so int counters suffice. Expected O(n) time and O(u) auxiliary space.

### 10.3 SubarrayCount.java — count nonempty ranges with sum K

Count all contiguous ranges summing to k, including overlaps. For [1, −1, 1] at 1 return 3. A direct scan extends each start with a running sum in Θ(n²) time and O(1) auxiliary space. The optimized scan groups all eligible starts by prefix total.

```java
import java.util.HashMap;
import java.util.Objects;

public class SubarrayCount {
    public static long count(int[] a, long k) {
        Objects.requireNonNull(a);
        if (k < (long) a.length * Integer.MIN_VALUE
                || k > (long) a.length * Integer.MAX_VALUE) return 0;
        var frequency = new HashMap<Long, Long>();
        frequency.put(0L, 1L);
        long prefix = 0, answer = 0;
        for (int value : a) {
            prefix += value;
            answer += frequency.getOrDefault(prefix - k, 0L);
            frequency.merge(prefix, 1L, Long::sum);
        }
        return answer;
    }

    public static void main(String[] args) {
        if (count(new int[]{1, -1, 1}, 1) != 3
                || count(new int[]{3, -1, 2, -2, 3}, 3) != 3
                || count(new int[65536], 0) != 2147516416L
                || count(new int[]{Integer.MAX_VALUE, 1}, 2147483648L) != 1
                || count(new int[]{1}, Long.MAX_VALUE) != 0) {
            throw new AssertionError();
        }
        System.out.println("SubarrayCount OK");
    }
}
```

The prefixes after each value are 1, 0, 1. The contributions are 1, 0, 2. The last boundary matches both earlier zero prefixes. Each valid range is counted once at its unique right boundary. Expected O(n) time and O(d) auxiliary space.

**Why the guard works.** Every possible range total and prefix lies in the closed interval from n × Integer.MIN_VALUE to n × Integer.MAX_VALUE. After filtering k, the absolute difference is at most n × (2³² − 1), below Long.MAX_VALUE for n ≤ 2³¹ − 1. The next solution uses the same bound.

### 10.4 LongestRange.java — recover the longest matching range

Return a nonempty half-open range summing to k. Prefer the smaller left boundary on equal lengths. Return an empty Optional when no range qualifies. For [1, −1, 1, −1] at zero return [0,4).

An exhaustive scan can retain the longest match while testing every range. To eliminate the inner loop, retain the earliest boundary for each prefix.

```java
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;

public class LongestRange {
    public record Range(int left, int right) {
        public int length() { return right - left; }
    }

    public static Optional<Range> find(int[] a, long k) {
        Objects.requireNonNull(a);
        if (k < (long) a.length * Integer.MIN_VALUE
                || k > (long) a.length * Integer.MAX_VALUE) {
            return Optional.empty();
        }
        var first = new HashMap<Long, Integer>();
        first.put(0L, 0);
        long prefix = 0;
        Range best = null;
        for (int i = 0; i < a.length; i++) {
            prefix += a[i];
            int right = i + 1;
            Integer left = first.get(prefix - k);
            if (left != null && (best == null || right - left > best.length())) {
                best = new Range(left, right);
            }
            first.putIfAbsent(prefix, right);
        }
        return Optional.ofNullable(best);
    }

    public static void main(String[] args) {
        if (!find(new int[]{1, -1, 1, -1}, 0).orElseThrow().equals(new Range(0, 4))
                || !find(new int[]{3, -1, 2, -2, 3}, 3).orElseThrow()
                        .equals(new Range(2, 5))
                || !find(new int[]{2, 9, 2}, 2).orElseThrow().equals(new Range(0, 1))
                || find(new int[0], 0).isPresent()
                || find(new int[]{-1}, Long.MIN_VALUE).isPresent()) {
            throw new AssertionError();
        }
        System.out.println("LongestRange OK");
    }
}
```

Prefix zero appears at boundaries 0, 2 and 4. Keeping boundary 0 allows the final lookup to produce length four. The strict improvement check preserves the earliest left boundary because equal lengths encountered at later right boundaries necessarily start later. Expected O(n) time and O(d) auxiliary space.

### CrossCheck.java — compare with independent searches

An optimized answer can have a valid sum and still violate the requested tie rule. Compare full results. The harness enumerates base-five digits mapped to −2 through 2. It checks every length from zero through six, including leading zero digits, and every integer target from −5 through 5. The direct range scan visits starts in increasing order, which independently enforces the tie rule.

```java
import java.util.Arrays;
import java.util.Optional;

public class CrossCheck {
    static Optional<TwoSum.Pair> pair(int[] a, long k) {
        for (int j = 0; j < a.length; j++) {
            for (int i = 0; i < j; i++) {
                if ((long) a[i] + a[j] == k) {
                    return Optional.of(new TwoSum.Pair(i, j));
                }
            }
        }
        return Optional.empty();
    }

    static int unique(int[] a) {
        for (int i = 0; i < a.length; i++) {
            int hits = 0;
            for (int x : a) if (x == a[i]) hits++;
            if (hits == 1) return i;
        }
        return -1;
    }

    static void check(int[] a, long k) {
        long count = 0;
        LongestRange.Range best = null;
        for (int i = 0; i < a.length; i++) {
            long sum = 0;
            for (int j = i; j < a.length; j++) {
                sum += a[j];
                if (sum != k) continue;
                count++;
                if (best == null || j + 1 - i > best.length()) {
                    best = new LongestRange.Range(i, j + 1);
                }
            }
        }
        if (!pair(a, k).equals(TwoSum.find(a, k))
                || count != SubarrayCount.count(a, k)
                || !Optional.ofNullable(best).equals(LongestRange.find(a, k))) {
            throw new AssertionError(Arrays.toString(a) + " k=" + k);
        }
    }

    static void expectNullFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Accepted null");
        } catch (NullPointerException expected) {
            // Required by the input contract.
        }
    }

    public static void main(String[] args) {
        expectNullFailure(() -> TwoSum.find(null, 0));
        expectNullFailure(() -> FirstUnique.index(null));
        expectNullFailure(() -> SubarrayCount.count(null, 0));
        expectNullFailure(() -> LongestRange.find(null, 0));
        int arrays = 0, cases = 0;
        for (int n = 0, limit = 1; n <= 6; n++, limit *= 5) {
            for (int code = 0; code < limit; code++) {
                int[] a = new int[n];
                int digits = code;
                for (int i = 0; i < n; i++) {
                    a[i] = digits % 5 - 2;
                    digits /= 5;
                }
                int[] original = a.clone();
                if (unique(a) != FirstUnique.index(a)) {
                    throw new AssertionError(Arrays.toString(a));
                }
                arrays++;
                for (int k = -5; k <= 5; k++) {
                    check(a, k);
                    cases++;
                }
                if (!Arrays.equals(a, original)) throw new AssertionError("Mutation");
            }
        }
        System.out.println(arrays + " arrays, " + cases + " target cases OK");
    }
}
```

Compile the five files together and run each class.

```sh
javac --release 25 -Xlint:all -Werror TwoSum.java FirstUnique.java SubarrayCount.java LongestRange.java CrossCheck.java
java TwoSum
java FirstUnique
java SubarrayCount
java LongestRange
java CrossCheck
```

Expected output

```text
TwoSum OK
FirstUnique OK
SubarrayCount OK
LongestRange OK
19531 arrays, 214841 target cases OK
```

The harness deliberately spends quadratic time per target on tiny arrays. Its exhaustive coverage ends at the stated bounds. Keep explicit arithmetic and large-count tests alongside it.

## 11. Quick revision

| If the interviewer asks for… | Remember… | Common mistake |
|---|---|---|
| Original pair indices | First index per value | Inserting before lookup |
| First unique item | Final counts and input order | Trusting HashMap iteration order |
| Repeated fixed range totals | P[right] − P[left] | Mixing inclusive and exclusive endpoints |
| Count of ranges | Frequency, seeded with 0 → 1 | Losing repeated prefixes |
| Longest range | Earliest boundary, seeded with 0 → 0 | Replacing a useful older start |
| Every result | Output size z | Promising linear total time for quadratic output |

**Interview opening.** “Can values be negative or repeated? Do we need indices, a count or every result? How should ties and missing answers be handled?”

**Correctness argument.** “At each right boundary I query only earlier boundaries. The map contains exactly the information I need about those starts. I record the current boundary after counting its matches.”

**Cost argument.** “With good hash dispersion I expect linear time. Memory grows with distinct keys. I widen arithmetic before addition and test repeated zeros because the result can exceed the int range.”

## 12. References

- [Java 25 HashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/HashMap.html) covers lookup assumptions, capacity, iteration and sizing. [Map](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Map.html) documents merge and putIfAbsent.
- [Java 25 LinkedHashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/LinkedHashMap.html) specifies encounter order. [Objects](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Objects.html) covers null and half-open range checks.
- [Java 25 Arrays](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Arrays.html) documents sorting, filling and equality. The Java Language Specification covers [integer operations](https://docs.oracle.com/javase/specs/jls/se25/html/jls-4.html#jls-4.2.2) and [array semantics](https://docs.oracle.com/javase/specs/jls/se25/html/jls-10.html).

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · B07 — Performance investigation](../B-jvm-concurrency/B07-performance-investigation.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C01 generated.** Next is **C02 — Strings, pointers and windows** (P0). Use `NEXT` to generate C02 or `READ AND NEXT` to confirm C01 as read and generate C02.

**Verification.** All seven listings compiled with Temurin 25.0.5.1+2 using `--release 25 -Xlint:all -Werror` without preview features. The example checks and bounded differential tests passed. Complexity estimates are analytical. No production benchmark was run.
