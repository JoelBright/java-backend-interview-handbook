# C04 — Sorting, search, heaps and intervals

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · C01 introduces complexity and half-open ranges. C03 explains queues. The ordering and heap rules used here are developed from first principles.
- **Environment** · JDK 25, standard library, UTF-8 source files, no preview features. Six runnable examples and a cross-check harness. The room-count example reuses the interval type from the preceding example.
- **Goals** · Specify a deterministic comparison, prove a binary search terminates, merge overlapping intervals, count concurrent bookings and retain the best k records using bounded working memory.

[Ordering](#3-fundamentals) · [Search and heap mechanics](#4-internal-mechanics) · [Examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

Four jobs reserve identical workers for the following intervals. A job occupies its worker at the start and releases it at the end.

```text
Time       1   2   3   4   5   6   7   8   9
A          [-------------------)                 [1,6)
B              [-------)                         [2,4)
C                  [-----------)                 [3,6)
D                              [-----------)     [6,9)
```

**How many workers are required?** Three. A, B and C all run at time 3. D can reuse a worker at time 6.

**When is at least one worker busy?** There is uninterrupted coverage from 1 to 9. A report that coalesces touching intervals returns [1,9). A report that merges only strictly overlapping intervals returns [1,6) and [6,9). Both cover exactly the same instants.

**Can we calculate peak concurrency from the merged report?** No. One job from 1 to 9 has the same coverage and a peak of one. Merging discards multiplicity.

This is a recurring interview decision. Work backward from the information the answer must preserve.

| Required answer | Order or state worth keeping |
|---|---|
| First eligible record | A sorted index with a single false-to-true boundary |
| All records in rank order | A complete sort with explicit tie rules |
| Best k records | A heap whose head is the weakest retained record |
| Next event across sorted partitions | One eligible head per partition |
| Busy intervals | Current merged start and furthest end |
| Peak simultaneous reservations | All active end times or a sequence of signed events |

## 3. Fundamentals

### 3.1 A comparator defines what a tie means

A Comparator returns a negative integer when its first argument ranks earlier, zero for a tie and a positive integer when the second ranks earlier. Only the sign matters. For all supported elements, the comparison must satisfy three rules.

1. Swapping the arguments reverses the sign.
2. Ordering is transitive. If A precedes B and B precedes C, A precedes C.
3. When A and B compare as zero, comparing either to C gives the same sign.

Subtraction can break these rules. With int arithmetic, `Integer.MIN_VALUE - 1` wraps to Integer.MAX_VALUE. A comparator returning `a - b` can place the smallest int after 1. Use `Integer.compare`, `Long.compare`, `comparingInt` or `comparingLong`. Casting a long difference to int also loses information.

Suppose an incident with a higher severity ranks earlier, then the smaller ticket ID wins. The intended order is `Comparator.comparingInt(Ticket::severity).reversed().thenComparingLong(Ticket::id)`. Calling reversed at the very end would reverse the ID ordering too.

**Comparator equality and object equality.** Two tickets with equal severity and different IDs compare as zero under a severity-only comparator. A sorted set using that comparator treats them as the same key. A priority queue can hold both, but either may surface first. A stable sort retains their input order. Choose behavior that matches the data contract.

### 3.2 Stability, determinism and input ownership

A stable sort preserves the original relative order of elements that compare as zero. A deterministic report across repeated runs additionally requires deterministic input order among those ties or a tie-breaker that distinguishes them. Stability alone cannot repair nondeterministic arrival order from parallel workers.

Java 25 List.sort and the object-array sorting overloads of Arrays.sort guarantee stability. Sorting changes the supplied storage. Copy a list into an ArrayList before sorting if the caller owns its order or supplies an unmodifiable list. A shallow copy shares the elements. Use immutable ranking fields or capture a stable snapshot of the keys.

| Algorithm | Typical reason to discuss it | Time | Extra storage for a conventional implementation |
|---|---|---|---|
| Insertion sort | Small or nearly sorted input | Θ(n) best, Θ(n²) worst | O(1) |
| Array merge sort | Stable merging of sorted runs | Θ(n log n) for standard full merging | O(n) buffer plus recursion if recursive |
| Two-way quicksort | Partitioning and pivot selection | Expected O(n log n) with suitable randomization on distinct keys, O(n²) worst | Expected O(log n) recursive stack, O(n) worst with naive recursion |
| In-place heapsort | Predictable worst-case comparison bound | O(n log n) worst | O(1) with iterative sifting |
| Counting sort | Small bounded integer domain of size R | Θ(n + R) | O(R) counters plus any stable output buffer |

For n distinct keys, a comparison sort must distinguish n! permutations. A binary decision tree needs height at least log₂(n!), giving an Ω(n log n) worst-case comparison bound. Counting sort uses integer keys as addresses, so the comparison-only argument does not apply.

The table describes algorithms, not promises about which implementation each Java overload uses. A runtime can change its internal strategy while retaining the public contract. For variable-length keys, also account for the cost of comparing common prefixes or computing derived scores.

### 3.3 Binary search needs an ordered predicate

For a nondecreasing int array, lower bound finds the first position with a value ≥ target. Upper bound finds the first position with a value > target. If no such value exists, the answer is n, a legal boundary outside the valid element indices.

```text
values                1   3   3   3   8
indices               0   1   2   3   4    end = 5
value >= 3            F   T   T   T   T    lower = 1
value >  3            F   F   F   F   T    upper = 4
```

All matches occupy [lower,upper). The count is upper − lower. When the target is absent, both boundaries agree. Searching for the last occurrence requires checking that the count is positive before returning upper − 1.

Arrays.binarySearch can return any matching index among duplicates. On a miss it returns `-insertionPoint - 1`. Decode a negative result with `-(result + 1)`. For the array above, searching for 4 returns −5, so insertion belongs at index 4. Searching unsorted input has no supported result.

For an array of records sorted by customer ID then time, a search by customer ID alone has contiguous groups. A search by time alone may alternate between true and false across customers. A sorted array is useful only when the chosen predicate is monotone in that order.

### 3.4 A heap provides an extreme element

A binary min-heap is a complete binary tree in which each parent compares no greater than its children. Transitivity places a least element at the root. Sibling subtrees have no mutual ordering requirement.

```text
Conceptual heap                 One valid array representation
          2                     [2, 6, 3, 9, 8, 4]
        /   \
       6     3
      / \   /
     9   8 4
```

At zero-based index i, the children are 2i + 1 and 2i + 2 when present. The parent for i > 0 is floor((i − 1)/2). A complete tree has logarithmic height.

- **Offer** appends at the next position, then moves the new element upward while it outranks its parent.
- **Poll** removes the root, moves the last element to the root and sifts it down toward the smaller child.
- **Peek** reads the root without changing the heap.

Java PriorityQueue places a least element according to its comparator at the head. If several tie for least, any one can be selected. Iteration and toArray provide no sorted traversal guarantee. Repeated poll follows priority order and consumes the queue.

| Operation | Java 25 PriorityQueue cost with constant-time comparisons |
|---|---|
| peek, size | O(1) |
| offer, poll | O(log n) heap work, with occasional backing-array growth on insertion |
| contains, remove(Object) | O(n) search in general |
| Drain in priority order | O(n log n) total |

Bottom-up construction can heapify in O(n). About half the nodes are leaves and do no downward work. The number of nodes able to travel at least h levels falls geometrically, so the total possible downward movement is bounded by a geometric sum. Inserting n items separately instead gives an O(n log n) worst-case upper bound.

## 4. Internal mechanics

### 4.1 Binary search as a shrinking unknown region

Maintain [lo,hi) with every position before lo known false and every position from hi onward known true. The first true boundary lies between lo and hi inclusive. The upper endpoint n acts as a fallback answer without ever reading a[n].

For the lower bound of 3 in [1,3,3,3,8] the trace is as follows.

| lo | hi | mid | Value | Action |
|---:|---:|---:|---:|---|
| 0 | 5 | 2 | 3 | Keep 2 as a possible answer by setting hi to 2 |
| 0 | 2 | 1 | 3 | Set hi to 1 |
| 0 | 1 | 0 | 1 | Discard 0 by setting lo to 1 |
| 1 | 1 | — | — | Return 1 |

With `mid = lo + (hi - lo) / 2`, nonnegative valid boundaries avoid overflow. Each iteration strictly reduces hi − lo. Setting lo to mid on a false result can stall when only one candidate remains. Setting hi to mid − 1 on a true result can discard the answer.

An O(n) sortedness check inside every lookup defeats a logarithmic query budget. Validate or build the index when publishing it. For q queries, compare O(nq) scanning with O(n log n + q log n) sorting and searching. Include rebuild cost if updates are frequent.

### 4.2 Merge intervals by the furthest reachable end

Sort by start and then end. Track a current span. For nonempty half-open intervals [start,end), the next sorted interval overlaps the current one exactly when its start is smaller than the current end. If the business rule coalesces touching spans, allow equality as well.

```text
Current        [1,10)
Next             [2,3)
Later                   [8,12)
```

After the second interval, keep end 10. Assigning end 3 would create a false gap before 8. The update is `max(currentEnd, nextEnd)`. Once a gap occurs, every future start is at least as large, so no later interval can bridge that gap. Emitting the current span is safe.

For closed intervals [a,b], endpoints are occupied. [1,3] and [3,5] share 3. Avoid simulating a closed end by blindly adding one. The largest representable endpoint can overflow, and continuous time may have no meaningful successor unit.

### 4.3 Top-K puts the eviction candidate at the head

Keep the two best scores, breaking ties by smaller ID. The following trace displays the retained records in **report order** and names the separate heap head. ID 9 with score 70 is written as 9/70.

| Arrival | Retained in report order | Weakest at head | Reason |
|---|---|---|---|
| 9/70 | 9/70 | 9/70 | Space available |
| 5/90 | 5/90, 9/70 | 9/70 | Space available |
| 8/70 | 5/90, 8/70 | 8/70 | Lower ID wins the score tie |
| 2/90 | 2/90, 5/90 | 5/90 | Evict the last 70 |
| 7/90 | 2/90, 5/90 | 5/90 | Incoming ID loses the cutoff tie |

Define one comparator for the report and reverse the entire comparator for the heap. This reversal is intentional. Among equally low scores the largest ID must be the first eviction candidate. Reversing only the score would evict the wrong record.

### 4.4 Peak concurrency preserves every active end

For jobs ordered by start, repeatedly remove every end ≤ the next start, then insert the new end. The heap now stores exactly those jobs occupying a worker at that instant.

| Arrival | Expired ends | Active ends shown sorted | Peak |
|---|---|---|---:|
| [1,6) | None | 6 | 1 |
| [2,4) | None | 4, 6 | 2 |
| [3,6) | None | 4, 6, 6 | 3 |
| [6,9) | 4, 6, 6 | 9 | 3 |

The expired ends must be removed in a loop for this exact active-set invariant. An alternative allocation algorithm keeps one end per room ever created and reuses at most one room per incoming job. That algorithm can return the final allocated room count, but its heap size no longer measures current occupancy.

## 5. Implementation

Save each complete listing in a file named after its public class in the same directory. Use JDK 25.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror TicketOrder.java EventMerge.java
java TicketOrder
java EventMerge
```

### 5.1 TicketOrder.java — build and test a ranking

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class TicketOrder {
    public record Ticket(long id, int severity) {}

    public static final Comparator<Ticket> ORDER =
            Comparator.comparingInt(Ticket::severity).reversed()
                      .thenComparingLong(Ticket::id);

    public static void main(String[] args) {
        var input = List.of(new Ticket(9, Integer.MIN_VALUE), new Ticket(5, 7),
                            new Ticket(2, 7), new Ticket(4, Integer.MAX_VALUE));
        var copy = new ArrayList<>(input);
        copy.sort(ORDER);
        var ids = copy.stream().map(Ticket::id).toList();
        if (!ids.equals(List.of(4L, 2L, 5L, 9L)) || input.get(0).id() != 9) {
            throw new AssertionError();
        }
        System.out.println(ids);
    }
}
```

Expected output is `[4, 2, 5, 9]`. Equal severity places 2 before 5. Extreme values exercise comparison without subtraction. The copy protects the input order. Sorting n tickets costs O(n log n) comparisons in the worst case and the copy stores O(n) references.

### 5.2 EventMerge.java — combine sorted audit partitions

An export receives p partitions. Each contains event timestamps in nondecreasing order. Emit every event in ascending timestamp order, breaking ties by partition number and then position within that partition. Equal timestamps are legal. Empty partitions contribute nothing. Validate all inputs before returning a report.

Concatenating and sorting N events costs O(N log N) comparisons. With sorted partitions, only the next unread event of each partition can win. Keep those candidates in a min-heap. The immutable event record also serves as a cursor.

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

public class EventMerge {
    public record Event(long time, int partition, int index) {}

    public static List<Event> merge(long[][] parts) {
        Objects.requireNonNull(parts);
        var heap = new PriorityQueue<>(Comparator.comparingLong(Event::time)
                .thenComparingInt(Event::partition).thenComparingInt(Event::index));
        for (int p = 0; p < parts.length; p++) {
            long[] row = Objects.requireNonNull(parts[p]);
            for (int i = 1; i < row.length; i++) {
                if (row[i] < row[i - 1]) throw new IllegalArgumentException("partition " + p);
            }
            if (row.length > 0) heap.offer(new Event(row[0], p, 0));
        }
        var result = new ArrayList<Event>();
        while (!heap.isEmpty()) {
            Event event = heap.remove();
            result.add(event);
            int p = event.partition();
            int next = event.index() + 1;
            if (next < parts[p].length) heap.offer(new Event(parts[p][next], p, next));
        }
        return result;
    }

    public static void main(String[] args) {
        var events = merge(new long[][]{{2, 5, 5}, {}, {1, 5}});
        if (!events.equals(List.of(new Event(1, 2, 0), new Event(2, 0, 0),
                new Event(5, 0, 1), new Event(5, 0, 2), new Event(5, 2, 1)))
                || !merge(new long[0][]).isEmpty()) throw new AssertionError();
        System.out.println(events.stream().map(Event::time).toList());
    }
}
```

Expected output is `[1, 2, 5, 5, 5]`. Removing the first 5 from partition 0 exposes another 5 from that partition. It still precedes partition 2 under the tie rule. The checks compare full event identities because timestamps alone would hide a tie-order bug.

For r nonempty partitions, each event is inserted and removed once. Including validation, time is O(p + N log(r + 1)), heap storage O(r), and materialized output O(N). This version assumes the output fits in an ArrayList. For large exports, write each removed event to a sink and retain only cursors. With live sources, a temporarily empty partition may later deliver earlier events. Require an ordering guarantee, an end signal or a lower bound on future timestamps before committing output.

## 6. Alternatives and trade-offs

| Need | Approach | Main cost or constraint |
|---|---|---|
| One lookup in unsorted data | Linear scan | O(n) time with O(1) storage |
| Many exact lookups | Hash index | Expected O(1) query under suitable hashing, extra memory and no rank order |
| Repeated ranges on static data | Sorted array and bounds | O(log n + z) to locate and emit z matches, O(n) to insert in the middle |
| Full ranking | Sort once | O(n log n) worst-case comparisons with the object sort used here |
| Small k over a one-way input | Bounded heap | O(n log(k + 1)) processing for k ≥ 1, O(k) retained entries |
| Kth value in mutable batch data | Randomized quickselect | Expected O(n), O(n²) worst case with poor pivots. Partitioning changes the input |
| Peak overlap only | Sort starts and ends separately | O(n log n), two sorted sequences, no need to recover job identity |
| Repeated overlap queries on changing data | Augmented interval tree | More implementation and update complexity. Track subtree endpoint metadata |

Quickselect partitions around a pivot and continues only into the side containing the desired rank. A three-way partition groups equal keys to avoid repeated work on duplicates. Selecting a cutoff alone does not decide which tied records belong in an exact-k report. Sorting the selected k records adds O(k log k) work when ordered output is required.

**Java 8 and 21.** Comparator factories, thenComparing, PriorityQueue and List.sort are available in Java 8. For a Java 8 port use immutable value classes with equality methods, explicit local types, older list factories and collectors in place of records, var, List.of and Stream.toList. The examples also use List.copyOf, which needs an appropriate defensive copy in that port. The listed algorithms use no Java 25 preview features.

## 7. Production considerations

1. **Publish a coherent index.** Sort a snapshot and publish it with its revision. Searching a structure while another thread reorders it invalidates the predicate. Derive comparison keys from immutable fields. A changing clock or network lookup inside compare can make the same pair change order during a sort.
2. **Bound request sizes.** Validate k and input sizes before reserving memory. Avoid constructing a queue with an untrusted initial capacity. PriorityQueue grows automatically and is unsynchronized. A concurrent priority queue alone cannot make a separate peek, compare, evict and insert sequence atomic.
3. **Keep heap keys stable.** Changing a queued record's priority does not trigger automatic repositioning. Remove and reinsert it when updates are rare. For frequent changes consider an indexed heap or versioned replacement entries with a stale-entry cleanup policy. Measure stale count and retained memory.
4. **Define time and boundary semantics.** Normalize timestamps to the chosen instant and precision, validate start < end and document whether adjacent reservations conflict. Rounding before comparison can create empty intervals or artificial overlaps. Test daylight-saving transitions when converting local schedules.
5. **Keep reports reproducible.** Use a tie-breaker unique within the data snapshot when stable pagination is required. Carry every ordering field and the snapshot revision in a cursor. For new data between requests, explicitly choose a snapshot or a documented live view.
6. **Diagnose cost by phase.** Measure ingestion, validation, sorting, heap processing and serialization separately. Track n, k, active peak, comparator invocations in diagnostic runs and rejected inputs. Profile extraction of expensive comparison keys before optimizing heap operations. Avoid logging sensitive event payloads.

## 8. Interview questions and answers

### 1. Why is a stable sort insufficient for reproducible pagination?

It preserves the input order of ties. If the input arrives in a different order on the next request, tied rows can move between pages. I add a unique final key and use a consistent snapshot when the contract requires repeatability.

### 2. What does compare returning zero imply?

It means the elements tie under this ordering. A sorted map uses that tie to identify a key, even when equals disagrees. A priority queue permits both elements and makes no FIFO promise for equal priority. I decide whether ties represent the same logical key before choosing the collection.

### 3. How would you find the first duplicate using Arrays.binarySearch?

A successful call gives one match. Walking backward can cost O(n) if everything is equal. I use a lower-bound search, then verify the position is below n and the element equals the target. That preserves logarithmic query time on arrays.

### 4. Is binary search always logarithmic on a LinkedList?

The comparison count can be logarithmic while moving between positions remains expensive. Collections.binarySearch can use linear link traversal on large sequential lists. For many queries I would copy a stable snapshot to random-access storage and include the copy in the cost.

### 5. Why use a min-heap for the k largest numbers?

Once k values have been retained, the minimum is the cheapest candidate to evict. A value no larger than that threshold cannot improve the retained multiset. For records I compare the complete rank, including tie-breakers, before eviction.

### 6. Does iterating a PriorityQueue produce sorted output?

No. The root is constrained relative to the rest. Siblings need no mutual order. I can drain a copy with poll or sort a copy with the desired report comparator. Both approaches preserve the original queue if required.

### 7. When is sorting better than a bounded heap?

If the caller wants most records in order, a full sort is simpler and can benefit from existing ordered runs. A bounded heap is useful for small k or a stream that cannot be replayed. I would measure realistic k-to-n ratios and account for the cost of ordering the final output.

### 8. Why sort intervals by start?

Once the next start is beyond the current merged end, all remaining starts are at least that far away. That proves the current span is complete. While overlaps continue, retaining the maximum end handles nesting.

### 9. How does an endpoint tie affect room count?

For half-open bookings, a worker released at time t can immediately be reassigned at t. Process ends before starts at equal timestamps. For closed intervals, a shared endpoint is occupied by both bookings, so the tie order reverses.

### 10. Can each partition send only its local top k?

Yes for disjoint records ranked by one common total order with a fixed exact-k result. A record missed locally already has k records ahead of it globally. This proof can fail when scores have to be aggregated across partitions or duplicates are collapsed after ranking.

## 9. Production scenarios

### 1. A leaderboard flickers at the cutoff. What would you inspect?

Compare the full sort and heap comparators on a group tied at the threshold. Check whether the ID direction was reversed along with score in the eviction order. Confirm whether the business wants exactly k records or all ties at rank k. The latter can return the entire population and may require replay after computing the cutoff.

### 2. A maintenance report estimates one worker although three were needed. Why?

Inspect whether the pipeline merged reservations before counting concurrency. Reproduce the opening example. Calculate the active peak from the original bookings and derive coverage separately. If only merged coverage was retained, recover the source events before publishing a corrected count.

### 3. A partition restarts during a sorted export. How can the job resume?

Use stable per-partition positions tied to a specific snapshot. Checkpoint committed positions with sink progress. Reconstruct one head per partition from the next uncommitted event. If atomic checkpointing is unavailable, give each output record a replay-safe identity and deduplicate retries. Stop or explicitly flag an incomplete export if a partition cannot supply the promised revision.

### 4. A sorted lookup misses records after an online update. How do you narrow it down?

Replay the query against a captured revision and compare it with a linear scan using the same equality rule. Check adjacent keys for ordering violations, inspect null handling and compare the sort predicate with the lookup predicate. Rebuild the index from a consistent source if ranking fields changed in place. Quarantine a malformed revision instead of silently publishing partial search results.

## 10. Solved problems

The following solutions reject null containers. Objects and arrays passed to them retain their original order. The final harness compares exact answers against independent methods on bounded inputs.

### 10.1 Bounds.java — first and last occurrence without a linear scan

**Problem.** Given a nondecreasing int array, return the half-open range containing every occurrence of a target. For [1,3,3,3,8] and 3, return [1,4). For 4, return [4,4). If asked for inclusive indices, convert a nonempty result to (from,to − 1) and return a separate missing marker for an empty result.

A scan costs O(n) time. Search for the first value ≥ target and the first value > target separately. Avoid computing target + 1 because the target can be Integer.MAX_VALUE.

```java
import java.util.Objects;

public class Bounds {
    public record Range(int from, int to) {
        public int count() { return to - from; }
    }

    public static Range equalRange(int[] sorted, int target) {
        Objects.requireNonNull(sorted);
        return new Range(boundary(sorted, target, false), boundary(sorted, target, true));
    }

    private static int boundary(int[] a, int target, boolean upper) {
        int lo = 0, hi = a.length;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (a[mid] < target || (upper && a[mid] == target)) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    public static void main(String[] args) {
        int[] a = {1, 3, 3, 3, 8};
        int max = Integer.MAX_VALUE;
        if (!equalRange(a, 3).equals(new Range(1, 4))
                || !equalRange(a, 4).equals(new Range(4, 4))
                || !equalRange(new int[]{max, max}, max).equals(new Range(0, 2))
                || equalRange(new int[0], 1).count() != 0) throw new AssertionError();
        System.out.println("Bounds OK");
    }
}
```

The lower search retains index 2 as a candidate when it sees a 3. The upper search discards it and everything to its left. At termination each search has exhausted its unknown region, leaving precisely the boundary defined in §4.1. Two searches cost O(log(n + 1)) comparisons and O(1) auxiliary and output space. Sortedness is a caller precondition.

### 10.2 BusyTimes.java — merge reservations under an explicit policy

**Problem.** Accept unordered nonempty half-open spans with long endpoints. Return sorted spans combined according to either strict overlap or overlap plus touching. Reject a reversed or empty span. Input order must survive.

A direct method repeatedly finds any mergeable pair and replaces it with its union. Repeated full pair scans can cost O(n³). Sorting once allows a single forward pass.

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public class BusyTimes {
    public record Span(long start, long end) {
        public Span {
            if (start >= end) throw new IllegalArgumentException("empty or reversed");
        }
    }

    public enum Policy { OVERLAP_ONLY, INCLUDE_TOUCHING }

    public static List<Span> sortedCopy(List<Span> input) {
        var sorted = new ArrayList<>(input);
        for (Span span : sorted) Objects.requireNonNull(span);
        sorted.sort(Comparator.comparingLong(Span::start).thenComparingLong(Span::end));
        return sorted;
    }

    public static List<Span> merge(List<Span> input, Policy policy) {
        Objects.requireNonNull(policy);
        var sorted = sortedCopy(input);
        if (sorted.isEmpty()) return List.of();
        var output = new ArrayList<Span>();
        long start = sorted.get(0).start(), end = sorted.get(0).end();
        for (int i = 1; i < sorted.size(); i++) {
            Span next = sorted.get(i);
            if (next.start() < end || (next.start() == end && policy == Policy.INCLUDE_TOUCHING)) {
                end = Math.max(end, next.end());
            } else {
                output.add(new Span(start, end));
                start = next.start();
                end = next.end();
            }
        }
        output.add(new Span(start, end));
        return List.copyOf(output);
    }

    public static void main(String[] args) {
        var jobs = List.of(new Span(6, 9), new Span(2, 4), new Span(1, 6), new Span(3, 6));
        if (!merge(jobs, Policy.OVERLAP_ONLY).equals(List.of(new Span(1, 6), new Span(6, 9)))
                || !merge(jobs, Policy.INCLUDE_TOUCHING).equals(List.of(new Span(1, 9)))
                || !merge(List.of(new Span(1, 10), new Span(2, 3), new Span(8, 12)),
                          Policy.OVERLAP_ONLY).equals(List.of(new Span(1, 12)))) {
            throw new AssertionError();
        }
        System.out.println("BusyTimes OK");
    }
}
```

After sorting the opening data, the first three jobs extend no further than 6. The fourth starts at 6. Strict overlap emits the previous span immediately. Including touching extends it to 9. A final flush emits the active span even when there was never a gap.

**Invariant.** Emitted spans are complete. The active span contains the entire remaining connected group seen so far, with its greatest end. Sorting costs O(n log n) time and scanning costs O(n). Allow O(n) auxiliary space for the copy and sorting workspace and O(z) output for z spans. With preordered input a streaming version needs only one active span besides the output.

### 10.3 Rooms.java — minimum simultaneous workers

**Problem.** Each booking occupies one interchangeable worker for its entire half-open interval. A released worker can be reused immediately. Return the minimum worker count. Duplicate bookings are separate demands. Save BusyTimes.java from §10.2 alongside this file.

A direct solution counts active bookings at every start time in O(n²). A peak can occur only when a job starts. Sorting by start makes it possible to reuse the previous active set.

```java
import java.util.List;
import java.util.PriorityQueue;

public class Rooms {
    public static int required(List<BusyTimes.Span> jobs) {
        var ends = new PriorityQueue<Long>();
        int peak = 0;
        for (var job : BusyTimes.sortedCopy(jobs)) {
            while (!ends.isEmpty() && ends.peek() <= job.start()) {
                ends.remove();
            }
            ends.offer(job.end());
            peak = Math.max(peak, ends.size());
        }
        return peak;
    }

    public static void main(String[] args) {
        var a = new BusyTimes.Span(1, 6);
        var b = new BusyTimes.Span(2, 4);
        var c = new BusyTimes.Span(3, 6);
        var d = new BusyTimes.Span(6, 9);
        if (required(List.of(d, b, a, c)) != 3 || required(List.of(a, d)) != 1
                || required(List.of(a, a)) != 2 || required(List.of()) != 0) {
            throw new AssertionError();
        }
        System.out.println("Rooms OK");
    }
}
```

At start 3 the heap contains 4, 6 and 6. At start 6 every one of those jobs has ended, so D needs just one active worker. The recorded peak remains three.

**Why the peak is sufficient.** Every simultaneous job needs a different worker, giving a lower bound. Assign a free worker at each start and create one only when all existing workers are busy. Each creation coincides with a new peak, so that many workers suffice. To return actual assignments, associate each active end with a worker ID and maintain a pool of available IDs.

Sorting dominates the O(n log n) total time. Each end enters once and leaves at most once. The heap uses O(h) space for peak h. The sorted copy brings total auxiliary space to O(n). Output is O(1).

### 10.4 TopK.java — highest scores with deterministic ties

**Problem.** For a finite iterable of rows, retain up to k records ordered by descending score then ascending ID. A negative k is invalid. Zero returns an empty list without reading the iterable. When k exceeds the input size, return all rows. Each occurrence competes independently, including duplicate records. Reject a null row when encountered.

Sorting everything and taking the first k is the simplest reference. For a stream, maintain the best k seen so far and order those records only after consuming the input.

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

public class TopK {
    public record Row(long id, int score) {}

    private static final Comparator<Row> BEST_FIRST =
            Comparator.comparingInt(Row::score).reversed().thenComparingLong(Row::id);

    public static List<Row> select(Iterable<Row> rows, int k) {
        Objects.requireNonNull(rows);
        if (k < 0) throw new IllegalArgumentException("negative k");
        if (k == 0) return List.of();
        var kept = new PriorityQueue<>(BEST_FIRST.reversed());
        for (Row row : rows) {
            Objects.requireNonNull(row);
            if (kept.size() < k) {
                kept.offer(row);
            } else if (BEST_FIRST.compare(row, kept.element()) < 0) {
                kept.remove();
                kept.offer(row);
            }
        }
        var result = new ArrayList<>(kept);
        result.sort(BEST_FIRST);
        return List.copyOf(result);
    }

    public static void main(String[] args) {
        var rows = List.of(new Row(9, 70), new Row(5, 90), new Row(8, 70),
                           new Row(2, 90), new Row(7, 90));
        var best = select(rows, 2);
        var extreme = new Row(Long.MIN_VALUE, Integer.MAX_VALUE);
        if (!best.equals(List.of(new Row(2, 90), new Row(5, 90)))
                || !select(rows, 0).isEmpty() || select(rows, 99).size() != 5
                || !select(List.of(extreme, extreme), 2).equals(List.of(extreme, extreme))
                || !select(List.of(new Row(Long.MAX_VALUE, Integer.MAX_VALUE),
                                  new Row(0, Integer.MIN_VALUE), extreme), 1)
                       .equals(List.of(extreme))) throw new AssertionError();
        System.out.println(best);
    }
}
```

At the final arrival, 7/90 competes against 5/90. Both scores are 90. Under BEST_FIRST the incoming row compares positive, so the retained pair remains 2/90 and 5/90.

**Proof by induction.** While fewer than k records have arrived, keeping them all is correct. Once full, the head is the worst retained row. A newcomer ranking behind it cannot displace any member. A better newcomer displaces exactly that weakest member. The invariant holds after every row. A separate sort restores report order.

Let r = min(k,n). For k > 0 the scan costs O(n log(r + 1)) time for nonempty input, followed by O(r log(r + 1)) for the report. The heap and sorting workspace use O(r) extra space and the result retains O(r) references. The k = 0 path takes constant time. Avoid preallocating k slots when k can greatly exceed the input size.

### OrderCheck.java — compare against independent references

The test harness uses three small domains. They deliberately include many duplicates and ties.

- Enumerate arrays of lengths zero through seven with values −1, 0 and 1. Sort copies and scan for both boundaries at targets −2 through 2. Use the original values as scores with IDs in reverse arrival order and compare every k from zero through n + 1 with a full sort.
- Enumerate ordered booking lists of lengths zero through four from the ten possible nonempty integer spans with endpoints 0 through 4. Measure occupancy on each unit segment. For strict overlap, join adjacent occupied segments across a boundary only if an original booking crosses it. Also check the touching policy and peak demand.
- Combine three sorted partitions chosen from a small catalog containing empty rows, duplicates and extreme timestamps. Compare every event with a full sort of the flattened data.

```java
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class OrderCheck {
    private static void check(boolean ok, String context) {
        if (!ok) throw new AssertionError(context);
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void arrays() {
        int searches = 0, selections = 0;
        for (int n = 0, limit = 1; n <= 7; n++, limit *= 3) {
            for (int code = 0; code < limit; code++) {
                int digits = code;
                int[] a = new int[n];
                var rows = new ArrayList<TopK.Row>();
                for (int i = 0; i < n; i++) {
                    a[i] = digits % 3 - 1;
                    digits /= 3;
                    rows.add(new TopK.Row(n - i, a[i]));
                }
                Arrays.sort(a);
                for (int x = -2; x <= 2; x++) {
                    int less = 0, same = 0;
                    for (int v : a) {
                        if (v < x) less++;
                        if (v == x) same++;
                    }
                    check(Bounds.equalRange(a, x).equals(new Bounds.Range(less, less + same)),
                            Arrays.toString(a) + " target " + x);
                    searches++;
                }
                var full = new ArrayList<>(rows);
                full.sort((x, y) -> x.score() == y.score()
                        ? Long.compare(x.id(), y.id()) : Integer.compare(y.score(), x.score()));
                for (int k = 0; k <= n + 1; k++) {
                    check(TopK.select(rows, k).equals(full.subList(0, Math.min(k, n))),
                            "n=" + n + " code=" + code + " k=" + k);
                    selections++;
                }
            }
        }
        System.out.println(searches + " searches, " + selections + " selections OK");
    }

    private static void intervals() {
        var catalog = new ArrayList<BusyTimes.Span>();
        for (int i = 0; i < 4; i++) {
            for (int j = i + 1; j <= 4; j++) catalog.add(new BusyTimes.Span(i, j));
        }
        int cases = 0;
        for (int n = 0, limit = 1; n <= 4; n++, limit *= catalog.size()) {
            for (int code = 0; code < limit; code++) {
                int digits = code;
                var jobs = new ArrayList<BusyTimes.Span>();
                int[] active = new int[4];
                boolean[] crosses = new boolean[4];
                for (int i = 0; i < n; i++) {
                    var job = catalog.get(digits % catalog.size());
                    digits /= catalog.size();
                    jobs.add(job);
                    for (int t = 0; t < 4; t++) {
                        if (job.start() <= t && t < job.end()) active[t]++;
                        if (job.start() < t && t < job.end()) crosses[t] = true;
                    }
                }
                var original = List.copyOf(jobs);
                check(Rooms.required(jobs) == Arrays.stream(active).max().orElseThrow(),
                        "rooms " + code);
                for (var policy : BusyTimes.Policy.values()) {
                    var expected = new ArrayList<BusyTimes.Span>();
                    int t = 0;
                    while (t < 4) {
                        if (active[t] == 0) {
                            t++;
                            continue;
                        }
                        int start = t++;
                        while (t < 4 && active[t] > 0
                                && (crosses[t] || policy == BusyTimes.Policy.INCLUDE_TOUCHING)) {
                            t++;
                        }
                        expected.add(new BusyTimes.Span(start, t));
                    }
                    check(BusyTimes.merge(jobs, policy).equals(expected),
                            "merge n=" + n + " code=" + code + " " + policy);
                }
                check(original.equals(jobs), "mutated " + code);
                cases++;
            }
        }
        System.out.println(cases + " booking lists OK");
    }

    private static void partitions() {
        long[][] choices = {{}, {0}, {0, 0}, {-1, 1}, {Long.MIN_VALUE, Long.MAX_VALUE}};
        int cases = 0;
        for (long[] a : choices) {
            for (long[] b : choices) {
                for (long[] c : choices) {
                    long[][] parts = {a, b, c};
                    var expected = new ArrayList<EventMerge.Event>();
                    for (int p = 0; p < parts.length; p++) {
                        for (int i = 0; i < parts[p].length; i++) {
                            expected.add(new EventMerge.Event(parts[p][i], p, i));
                        }
                    }
                    // Stable sorting preserves partition and position order for ties.
                    expected.sort((x, y) -> Long.compare(x.time(), y.time()));
                    check(EventMerge.merge(parts).equals(expected), Arrays.deepToString(parts));
                    cases++;
                }
            }
        }
        System.out.println(cases + " partition combinations OK");
    }

    public static void main(String[] args) {
        rejects(IllegalArgumentException.class, () -> new BusyTimes.Span(2, 2));
        rejects(IllegalArgumentException.class, () -> new BusyTimes.Span(3, 2));
        rejects(IllegalArgumentException.class, () -> TopK.select(List.of(), -1));
        rejects(IllegalArgumentException.class, () -> EventMerge.merge(new long[][]{{2, 1}}));
        rejects(NullPointerException.class, () -> Bounds.equalRange(null, 0));
        rejects(NullPointerException.class, () -> BusyTimes.merge(List.of(), null));
        rejects(NullPointerException.class, () -> Rooms.required(null));
        rejects(NullPointerException.class, () -> TopK.select(null, 0));
        rejects(NullPointerException.class, () -> EventMerge.merge(new long[][]{null}));
        arrays();
        intervals();
        partitions();
    }
}
```

Compile all seven listings in one directory. Rooms uses BusyTimes.Span and its sorted-copy helper. The harness invokes the public algorithms directly.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror TicketOrder.java EventMerge.java Bounds.java BusyTimes.java Rooms.java TopK.java OrderCheck.java
java TicketOrder
java EventMerge
java Bounds
java BusyTimes
java Rooms
java TopK
java OrderCheck
```

Expected output

```text
[4, 2, 5, 9]
[1, 2, 5, 5, 5]
Bounds OK
BusyTimes OK
Rooms OK
[Row[id=2, score=90], Row[id=5, score=90]]
16400 searches, 27884 selections OK
11111 booking lists OK
125 partition combinations OK
```

The unit-segment reference relies on integer endpoints within its deliberately tiny domain. The production-style solutions compare long endpoints directly and make no assumption that the timestamp range fits into an array.

## 11. Quick revision

| Prompt | State the invariant | Test first |
|---|---|---|
| Lower bound | Everything before lo is smaller, everything at or after hi is at least the target | Empty array, all equal, target larger than every element |
| Upper bound | Everything before lo is at most the target | Integer.MAX_VALUE |
| Comparator | Primary key direction and every tie rule are explicit | Extreme values, equal scores and different IDs |
| Merge intervals | Current end is the maximum end in the active group | Nested spans followed by a partial overlap |
| Count workers | One heap entry per active booking | Duplicate jobs and a start exactly at release |
| Best k | Heap head is the weakest retained row | k = 0, k > n and a tie at the cutoff |
| Merge sorted partitions | One next unread event per nonempty remaining partition | Equal timestamps and an empty partition |

**Opening question.** “Do you need the full order, just a boundary, the best k records or a count? What should happen on ties?”

**Correctness argument.** “Before discarding an item I can identify the fact that makes it irrelevant. In binary search the predicate excludes a region. In top-K there are already k records ranked at least as high.”

**Cost argument.** “I account for building the index, processing each query and ordering the returned records separately. A heap bounds the retained candidates. Delivering them in report order still costs work.”

## 12. References

- [Java 25 Arrays](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Arrays.html) documents sorting, binary-search preconditions, duplicate matches and insertion-point encoding. [Collections](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Collections.html) describes binary search on random-access and sequential lists.
- [Java 25 Comparator](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Comparator.html) specifies ordering laws, reversed and thenComparing. [List.sort](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/List.html#sort(java.util.Comparator)) specifies stability and mutation.
- [Java 25 PriorityQueue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/PriorityQueue.html) covers head selection, tie behavior, iteration, operation costs and synchronization.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C03 — Linked lists, stacks and queues](C03-linked-lists-stacks-and-queues.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C04 generated.** Next is **C05 — Trees, graphs and backtracking** (P1). Use `NEXT` to generate C05 or `READ AND NEXT` to confirm C04 as read and generate C05.

**Verification.** The seven listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All seven ran successfully, including the bounded reference checks. The complexity estimates are analytical. No production workload or concurrent mutation was tested.
