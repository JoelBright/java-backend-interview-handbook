# A05 — Collections and internals

> **[Java 25 LTS addendum](#java-25-lts-addendum)** · Collection memory layout and HashMap thresholds. The original examples retain their stated release targets.

## 1. Metadata and learning objectives

**Volume A · Core Java and language foundations · P0 (essential)**

- Background knowledge from A02 on equality and ordering, A03 on exceptions and A04 on generics is helpful. The key contracts are restated below.
- Baseline is Java 21 with Java 8 comparisons. The standalone files use only the standard library. No preview features or build tool are required.
- Intended for senior backend, technical lead and architecture interviews.

After reading, you should be able to choose a collection from its access pattern, trace a hash collision through a resize, diagnose a missing mapping, distinguish a view from a snapshot, and defend a complexity estimate under production load.

[Fundamentals](#3-fundamentals) · [Internals](#4-internal-mechanics) · [Examples](#5-implementation) · [Cost table](#6-alternatives-and-trade-offs) · [Interview answers](#8-interview-questions-and-answers) · [Solutions](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A booking service receives requests in arrival order. It must reject duplicate request IDs within a batch, find the price effective at a given instant, and process the earliest outstanding expiry. Which collection should it use?

| Question the service must answer | Required operation | Starting point |
|---|---|---|
| What arrived, including repeats? | Append and traverse in order | ArrayList |
| Have we seen this ID? | Insert only if absent | HashSet |
| Which request arrived first for each ID? | Key lookup with encounter order | LinkedHashMap |
| Which price applied at noon? | Find the greatest start time at or before noon | TreeMap |
| Which reservation expires next? | Inspect or remove the minimum | PriorityQueue |

A collection defines which observations and changes are possible. Its implementation determines what those operations cost. A senior answer starts with the query and specifies **identity, order, ownership and scale**. An expected constant-time key lookup tells you little about the cost of finding the nearest earlier key, copying a million records, or sharing a mutable object between requests.

## 3. Fundamentals

### 3.1 The interfaces

Conceptual map of the main roles. Some inheritance edges are omitted.

```text
Iterable
  Collection
    List       positional, permits duplicates
    Set        unique members
    Queue      head chosen by a policy
      Deque    operations at both ends

Map            unique keys, potentially repeated values
  SortedMap
    NavigableMap    floor, ceiling, lower, higher and range queries
```

A Map is separate from Collection. Its `keySet()`, `values()` and `entrySet()` expose backed collection views. Iterate entries when you need keys and values together. Removing a key from a mutable map's key set also removes the mapping. Adding a key through that view is unsupported because no value was supplied.

**Order has several meanings.** A list preserves positions. A default LinkedHashMap preserves insertion order. A TreeMap orders keys by comparison. A PriorityQueue promises which element is at its head, while its iterator can visit the rest in heap order. HashMap promises no iteration order, even when a particular test prints sorted integers every time.

**Identity is a business decision.** For a payment retry, the identity might be the pair of tenant and request ID. Deduplicating by request ID alone could suppress another tenant's payment. A list can preserve both attempts. A set stores one representative per equality class. A map can retain a selected payload or aggregate all attempts under a key.

### 3.2 Queue and deque choices

| Intent | Exceptional form | Special-result form |
|---|---|---|
| Insert into a queue | `add(e)` | `offer(e)` returns false on capacity refusal |
| Remove head | `remove()` | `poll()` returns null if empty |
| Inspect head | `element()` | `peek()` returns null if empty |

The special-result forms can still throw for invalid elements. ArrayDeque and PriorityQueue reject null. LinkedList permits null, which makes an empty result ambiguous. Prefer non-null queue elements. For FIFO with ArrayDeque use `addLast` and `pollFirst`. For a stack use `push` and `pop`. An ArrayDeque grows as needed, so `offer` alone provides no backpressure.

### 3.3 Views, copies and optional operations

| Expression | Structural changes through result | Effect of later source changes |
|---|---|---|
| `new ArrayList<>(source)` | Allowed | Independent list structure |
| `Arrays.asList(array)` | Fixed size, supports set | Array slot replacements are visible both ways |
| `Collections.unmodifiableList(source)` | Rejected, including set | Backing changes remain visible |
| `List.copyOf(source)` | Rejected, including set | Snapshot of element references, rejects null elements |
| `list.subList(from, to)` | Delegates supported operations | Backed range, end exclusive |
| `list.reversed()` in Java 21 | Depends on backing list | Reverse encounter-order view |

All these forms can share mutable element objects. A copy of a list of mutable orders does not freeze the orders. A sublist can also retain a large backing array. Copy a small range if it must outlive the original batch. Structural changes to the backing list outside the sublist can leave the sublist's semantics undefined.

Java 21 introduced SequencedCollection, SequencedSet and SequencedMap. For a List, `getFirst()` and `getLast()` throw NoSuchElementException on empty input. A sorted set cannot honor arbitrary insertion positions. The presence of `addFirst` in an interface does not require every implementation to support it. On Java 8 use explicit indices with empty checks or deque operations. Java 8 has no List.of or List.copyOf. A defensive copy wrapped in Collections.unmodifiableList works when an unmodifiable snapshot is needed.

### 3.4 Iteration and mutation

An enhanced for loop over a collection uses an iterator. Structural changes through another path can invalidate it even in a single thread. A fail-fast iterator may throw ConcurrentModificationException as a diagnostic. It provides no correctness guarantee, and an invalid loop can sometimes finish silently.

For a mutable list, use `removeIf` for a predicate or `Iterator.remove()` immediately after a successful `next()` when removal depends on traversal state. Only one removal is permitted per next call on an ordinary Iterator. ListIterator also supports replacement and insertion where implemented. Repeated iterator removal from an ArrayList can shift the tail many times. OpenJDK's ArrayList.removeIf can instead compact survivors in bulk.

A separate trap involves overloads. For `List<Integer> ids`, `ids.remove(1)` removes the second slot. `ids.remove(Integer.valueOf(1))` removes the first matching value. Check the declared receiver type and argument type before diagnosing a wrong deletion.

## 4. Internal mechanics

### 4.1 ArrayList and LinkedList

```text
Conceptual layout after appending A, B and C

ArrayList     [ref A][ref B][ref C][spare][spare]    size 3, capacity 5
LinkedList    first → [A] ⇄ [B] ⇄ [C] ← last
```

ArrayList keeps references in a resizable array. Capacity counts available slots. Size counts actual elements. `new ArrayList<>(100)` still has size zero, so `set(0, x)` fails until an element exists. A full array requires a larger allocation and reference copying. Geometric growth spreads that cost over many appends, giving amortized O(1) per append even though one append may take O(n). The growth factor is an implementation choice.

Inserting at index i shifts n − i references. Removing at index i shifts n − i − 1 and releases the obsolete last reference. Removing from the end avoids that shift. Repeatedly removing index zero performs roughly n(n − 1)/2 moves to drain n items. An ArrayDeque advances a head position instead.

LinkedList has a node per element with previous and next links. Finding an index starts from the closer end. Relinking is constant time **after locating the position**. A ListIterator already at the edit point can exploit this. A loop calling `get(i)` for every index repeatedly pays for traversal, making a full scan quadratic. Iteration follows each link once.

The array stores adjacent references, while the referenced domain objects can be scattered. Linked nodes add allocations and pointer traversal. Measure the actual workload before assuming cheap relinking offsets these costs.

### 4.2 HashMap from put to get

The following details describe OpenJDK 21's implementation. The Map contract allows other representations.

1. Compute the key hash. For a non-null key with hash code h, OpenJDK spreads high bits into low bits using `h ^ (h >>> 16)`. The null key uses zero.
2. Allocate the table lazily on the first ordinary insertion into a fresh default map. With a power-of-two table length n, the bucket index is `(n - 1) & hash`.
3. If the bucket is empty, install a node. Otherwise compare stored hashes, then check key identity or equality for candidates. An equal key replaces the value. Unequal keys may share the bucket.
4. A new mapping increases size. In the ordinary put path, exceeding the size threshold triggers growth. A crowded bucket may also trigger growth independently.
5. A later get computes the bucket again and searches the relevant chain or tree. A missing mapping and a mapping to null both give null from get. Use containsKey if you must distinguish them.

**A collision does not imply equality.** Two distinct hashes can map to the same bucket. Two different keys can even have the same full hash. Equal keys must have equal hash codes. Violating that rule can place logically equal keys into different buckets.

### 4.3 Work through a resize by hand

The usual default capacity after first insertion is 16 and the default load factor is 0.75. The size threshold is then 12. With well-distributed keys and no earlier resize, the thirteenth distinct insertion causes growth to 32. Replacing an existing value does not increase size.

Use a smaller example with **already spread** hashes of 3, 11 and 19.

```text
capacity 8        mask  7       all three hashes land in bucket 3
                                  [3] → [11] → [19]

capacity 16       mask 15       bucket  3    [3] → [19]
                                 bucket 11    [11]
```

Doubling exposes one new bit. If `hash & oldCapacity` is zero, the entry stays at its old index. Otherwise it moves to old index plus old capacity. For 11, the 8 bit is set. For 3 and 19 it is clear. OpenJDK can split the chain using stored hashes without invoking every key's hashCode again.

Resizing scans the old table and redistributes entries. With a normal load factor and well-distributed hashes, this is linear work in table capacity plus entries. An individual request can pay for the resize. In Java 21, `HashMap.newHashMap(1000)` expresses an expected **mapping count**. In contrast, `new HashMap<>(1000)` requests an initial capacity, typically rounded to 1024 with a default threshold of 768. For Java 8, a common estimate is the ceiling of expected entries divided by the load factor, allowing for integer limits. Oversizing also costs memory and iteration time.

### 4.4 When does a chain become a tree?

OpenJDK 21 uses red-black tree bins to mitigate heavy collisions. The familiar constants 8, 64 and 6 describe different decisions.

| Constant | Meaning in this implementation |
|---|---|
| TREEIFY_THRESHOLD = 8 | In the ordinary put path, appending a ninth distinct entry to a chain of eight requests treeification. |
| MIN_TREEIFY_CAPACITY = 64 | Below this table capacity, the request favors resizing so another hash bit can separate entries. |
| UNTREEIFY_THRESHOLD = 6 | During a resize split, a tree partition with at most six entries can return to a list. Ordinary removal also uses structural tests. |

Avoid promising a conversion at exactly eight entries for every API path. A balanced tree bounds its height, but a lookup for equal-hash keys lacking a useful comparable order may need to explore both branches. There is no universal O(log n) guarantee for HashMap lookup. Fix poor hashing even when a modern JDK has collision mitigation. Java 8 already included tree bins.

HashSet builds on a HashMap. Each element is a key associated with a shared placeholder value. Consequently a mutable hash key can break set membership just as it breaks map lookup.

### 4.5 TreeMap and comparison identity

TreeMap keeps the entire key space ordered in a red-black tree. Insertions and removals restore balancing invariants through recoloring and rotations. Paths have logarithmic height. Unlike isolated HashMap tree bins, this global ordering supports nearest-key and range queries.

For starts at 09:00, 12:00 and 17:00, a query at 12:00 gives the following results.

| Operation | Result | Meaning |
|---|---|---|
| lowerKey | 09:00 | Strict predecessor |
| floorKey | 12:00 | At or before |
| ceilingKey | 12:00 | At or after |
| higherKey | 17:00 | Strict successor |

A comparison of zero identifies the same key to TreeMap. A comparator using only a task's deadline can overwrite another task with the same deadline. Include a stable ID as a tie-breaker or store a list per deadline. A comparator inconsistent with equals can make a sorted map violate the general Map contract. For example, BigDecimal values 2.0 and 2.00 compare as zero but differ under equals. Choose a domain rule for scale before using either representation as a key.

### 4.6 PriorityQueue and heap order

A binary min-heap only requires each parent to compare no greater than its children. In its zero-based array, children of i are at 2i + 1 and 2i + 2. The parent of a non-root node is at floor((i − 1)/2).

```text
Offer 4, 9, 6, 2 in sequence

[4] → [4, 9] → [4, 9, 6] → [2, 4, 6, 9]
                              2
                            /   \
                           4     6
                          /
                         9

Poll 2, move 9 to root, sift down → [4, 9, 6]
```

An offer appends and sifts up. A poll replaces the head with the last element and sifts down. Each repair follows at most a root-to-leaf path. The final array is a valid heap even though 9 precedes 6. To obtain sorted output without draining the live queue, copy it and poll the copy. Equal priorities have no FIFO guarantee. Use a sequence number if arrival order matters.

## 5. Implementation

Save each named program as a separate file in the same empty directory. The examples are fictional, with embedded checks that run without enabling assertions. The commands at the end of section 10 compile and execute all five.

### 5.1 Minimal program — ListViews.java

Predict which result changes when a payment ID is replaced. The example also demonstrates supported iterator removal and the difference between capacity and size.

```java
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class ListViews {
    public static void main(String[] args) {
        List<Integer> ids = new ArrayList<>(100);
        if (!ids.isEmpty()) throw new AssertionError();
        ids.addAll(List.of(1, 2, 3, 2));
        List<Integer> reverse = ids.reversed();
        List<Integer> snapshot = List.copyOf(ids);
        ids.set(0, 7);
        for (Iterator<Integer> it = ids.iterator(); it.hasNext();) {
            if (it.next() == 2) it.remove();
        }
        if (!reverse.equals(List.of(3, 7))) throw new AssertionError(reverse);
        if (!snapshot.equals(List.of(1, 2, 3, 2))) throw new AssertionError();
        System.out.println(reverse + " / " + snapshot);
    }
}
```

Expected output is `[3, 7] / [1, 2, 3, 2]`. The reverse view observes the current list after both removals. The snapshot keeps the original sequence. The comparison to the literal 2 unboxes Integer. For nullable input use a null-safe comparison such as `Integer.valueOf(2).equals(it.next())`.

### 5.2 Enterprise example — PaymentImport.java

A partner retries records inside a payment file. Preserve first-seen order, ignore exact repeats, and reject conflicting amounts for the same tenant and request ID. Assume a single currency expressed in minor units. No downstream writes may happen until the full batch has passed validation.

```java
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class PaymentImport {
    record Key(String tenant, String requestId) {
        Key {
            if (tenant == null || tenant.isBlank() ||
                requestId == null || requestId.isBlank())
                throw new IllegalArgumentException("missing identity");
        }
    }
    record Row(Key key, long cents) {
        Row {
            Objects.requireNonNull(key);
            if (cents <= 0) throw new IllegalArgumentException("amount");
        }
    }

    static List<Row> prepare(Iterable<Row> rows) {
        Map<Key, Row> accepted = new LinkedHashMap<>();
        for (Row row : rows) {
            Row prior = accepted.putIfAbsent(row.key(), row);
            if (prior != null && !prior.equals(row))
                throw new IllegalArgumentException("conflicting retry");
        }
        return List.copyOf(accepted.values());
    }

    public static void main(String[] args) {
        Row a = new Row(new Key("T1", "R7"), 500);
        Row b = new Row(new Key("T2", "R7"), 900);
        List<Row> result = prepare(List.of(a, b, a));
        if (!result.equals(List.of(a, b))) throw new AssertionError();
        if (!prepare(List.of()).isEmpty()) throw new AssertionError();
        try {
            prepare(List.of(a, new Row(a.key(), 501)));
            throw new AssertionError("conflict accepted");
        } catch (IllegalArgumentException ex) {
            if (!"conflicting retry".equals(ex.getMessage())) throw ex;
        }
        System.out.println(result.size() + " payments, first=" +
                           result.getFirst().key().tenant());
    }
}
```

Expected output is `2 payments, first=T1`. The third row matches the first in both identity and content. The second row belongs to another tenant. Storing only request IDs would drop that row. Blindly calling put would silently replace a conflicting amount. A HashSet of complete rows would allow both conflicting versions.

For n rows and u unique keys, expected time is O(n) with bounded key sizes and good hash distribution. The map and output use O(u) references each. The records contain immutable components, so a shallow snapshot is sufficient here.

**Production boundary.** Keep this map local to one invocation. To handle retries across files, workers and restarts, enforce a durable unique key on tenant and request ID, retain the accepted payload or a suitable fingerprint, and resolve conflicts transactionally. If an external payment call times out, reconcile its outcome using the provider's idempotency mechanism before issuing another charge. This local example performs no I/O.

## 6. Alternatives and trade-offs

Assume constant-cost comparisons, hashes and equality, n live elements and capacity c. Expected costs assume good hash distribution. Amortized costs spread occasional growth over a sequence of operations.

| Implementation | Common operations | Hidden cost or limitation |
|---|---|---|
| ArrayList | get/set O(1), append amortized O(1) | Search and front insertion O(n) |
| LinkedList | Ends O(1), indexed access O(n) worst case | Node per item, indexed scan O(n²) |
| ArrayDeque | End operations amortized O(1) | Search or removal by value O(n), no nulls |
| HashMap / HashSet | Lookup and removal expected O(1), insertion expected amortized O(1) | Full traversal O(c + n), collisions can degrade lookup to O(n) |
| LinkedHashMap / LinkedHashSet | Similar expected lookup, traversal O(n) | Extra links, access-order reads can change order |
| TreeMap / TreeSet | Search, insert and delete O(log n) | Comparator defines uniqueness, ordered traversal O(n) |
| PriorityQueue | peek O(1), poll O(log n), offer amortized O(log n) | Growth can copy the array, contains and remove by value O(n) |

**Choose based on the complete workload.** If a report needs every item in sorted order once, collecting in an ArrayList and sorting at the end may be simpler than maintaining a tree for every insertion. If each request needs the predecessor of a timestamp, a NavigableMap pays for its order on each update and makes the query cheap. For a static sorted table, binary search in an array-backed list is another option.

## 7. Production considerations

- **Mutable keys.** Changing an equality or hash field while a key is stored invalidates assumptions used by lookup. A record with a mutable List component can suffer the same problem. Use stable identifiers, defensively copy mutable components, and rebuild damaged indexes from authoritative data. A similar risk applies to fields used by a tree comparator or heap priority.
- **Memory limits.** Bound request sizes, batch sizes and distinct-key counts before allocating from external counts. Distinguish retained entries from spare table capacity. Clearing an OpenJDK HashMap removes mappings but generally retains its bucket array. Replacing a privately owned oversized map may let that array be collected.
- **Thread ownership.** A final reference to a mutable map is still shared mutable state. Prefer method-local collections for request data. For concurrent per-key updates consider ConcurrentHashMap.merge. A sequence spanning several keys still needs a consistency design. Synchronize iteration over a synchronized wrapper on the wrapper itself. CopyOnWriteArrayList suits rare updates and frequent snapshot traversals because each ordinary successful mutation can copy the backing array.
- **Observability.** Record batch sizes, unique counts, duplicate and conflict counts, queue depth and age of the oldest pending job. Correlate tail latency with allocation and garbage collection. Inspect retained objects if heap usage grows after traffic subsides. Avoid logging payment payloads or using request IDs as metric labels.
- **Correctness under load.** PriorityQueue has no blocking or durability policy. A growing backlog requires an admission limit and a defined refusal or deferral path. A priority policy can starve older low-priority work. Decide whether aging or per-tenant quotas are required.

## 8. Interview questions and answers

### 1. Why is Map separate from Collection?

A collection represents elements. A map represents associations and enforces uniqueness on keys. A hypothetical add operation would need to specify whether to add a key, a value or a pair and what to do with an existing key. The three map views expose those different perspectives explicitly.

### 2. When would you choose LinkedList over ArrayList?

I would consider it for frequent local edits through an already positioned iterator. For indexed access and scanning, ArrayList is my usual starting point. When the requirement is a queue, ArrayDeque usually provides cheap end operations without a node per entry. I would measure allocation and traversal alongside insertion.

### 3. What happens if every key returns the same hash code?

Correct equality can still distinguish entries, but every key competes in one bucket. Resizing cannot split identical hashes. A tree bin may help when keys have a useful ordering. With equal hashes and no useful ordering, lookup can still examine many nodes. A constant hash preserves one contract while undermining performance.

### 4. Does HashMap call equals for every key in a bucket?

No. OpenJDK first checks the stored spread hash. Even when a hash matches, identical references can match without an equals call. Keys with different full hashes can share a bucket because the index uses only some bits. This explains why counting equals calls does not directly measure bucket length.

### 5. Why can a map have size one while get returns null?

The queried key may be absent, its value may be null, or a stored key may have changed after insertion. First check containsKey and the null policy. Inspect whether equality depends on mutable state. A concurrent modification can also invalidate reasoning based on two separate observations.

### 6. Why is iterating a mostly empty HashMap expensive?

The traversal scans bucket positions as well as entries. A map retained after an unusual spike can be large even when it now holds few entries. A right-sized replacement can reduce scanning and memory. LinkedHashMap traverses its linked entries in time proportional to size at the cost of additional links.

### 7. How would you preserve insertion order while removing duplicates?

For a simple list of values, construct a LinkedHashSet and then copy it to a list. For a separate identity and payload, use LinkedHashMap with an explicit duplicate policy. Set.copyOf does not promise to preserve the original encounter order. If nulls are valid, check the snapshot factory's null policy.

### 8. Why is removing an arbitrary item from a heap linear?

The heap orders parents relative to children. It has no general index from an arbitrary object to its slot. Finding a matching object may scan the entire array before repairing the heap. If cancellation dominates, consider an indexed heap or an ordered map with a second index by ID.

### 9. Can a get operation invalidate an iterator?

Yes, in an access-ordered LinkedHashMap an access can move a mapping to the end. Even apparently read-only logic that loops over keys and calls get can disturb iteration. Traverse entries directly when you only need the stored values. Treat access-order reads as potential writes when coordinating threads.

### 10. What is the difference between an unmodifiable collection and an immutable domain snapshot?

An unmodifiable wrapper blocks writes through one reference. The backing collection may still change. A snapshot such as List.copyOf isolates the structure from later source edits, but mutable elements remain shared. To freeze a business decision for audit, copy the relevant values into immutable components as well.

## 9. Production scenarios

### 1. A nightly export slows down after a large tenant runs

**Assumption.** A reusable HashMap is cleared between tenants and each export scans the whole map. Compare live counts, retained bucket arrays and traversal profiles before and after the spike. Try a fresh right-sized map per batch. If ordered iteration dominates, compare a LinkedHashMap under the same workload. Confirm that lower scan time justifies extra allocation.

### 2. Two bookings share a start time and only one appears

**Assumption.** The schedule uses a TreeMap keyed by start time. A second put at the same instant replaces the first value. If overlap is allowed, group by start time or use a compound key of time and booking ID. If overlap is forbidden, reject conflicts explicitly and enforce the rule in durable storage. Reconcile missing rows against the source of truth.

### 3. A cancellation changes a queued job's deadline but it still runs late

**Assumption.** A worker mutates the field used by the heap comparator. The queue receives no signal to repair its order. Remove the old item and offer an immutable replacement under the same synchronization policy. For frequent updates, enqueue versioned replacements and discard stale versions on poll. Limit stale buildup and periodically rebuild if necessary.

### 4. A singleton service intermittently loses counts

**Assumption.** Multiple request threads read, increment and write a shared HashMap. Reproduce simultaneous updates to one key. Use a ConcurrentHashMap with an atomic merge for an in-process counter. A durable billing total needs a transactional update and duplicate-event handling. A concurrent collection alone cannot recover increments lost on restart.

## 10. Solved problems

### Problem 1 — Diagnose a missing key

**Problem.** A cache stores an order under a key containing a mutable revision. After a revision change, lookup using the original object fails even though iteration still shows an entry. Reproduce this on OpenJDK 21 and redesign the cache for a single latest revision per order.

**Approach.** Make the failure deterministic for this implementation by changing the hash from 1 to 2. Keep order identity stable and move revision into the value. The first half intentionally violates the map's key requirements. Its behavior is implementation-specific.

**Complete program — KeyRepair.java**

```java
import java.util.HashMap;
import java.util.Map;

public class KeyRepair {
    static final class BadKey {
        final String id;
        int revision;
        BadKey(String id, int revision) {
            this.id = id;
            this.revision = revision;
        }
        public int hashCode() { return revision; }
        public boolean equals(Object other) {
            return other instanceof BadKey k &&
                   revision == k.revision && id.equals(k.id);
        }
    }

    record OrderId(String tenant, String id) {}
    record State(int revision, String status) {}

    public static void main(String[] args) {
        Map<BadKey, String> broken = new HashMap<>();
        BadKey key = new BadKey("A", 1);
        broken.put(key, "pending");
        key.revision = 2;
        System.out.println("size=" + broken.size() + ", get=" + broken.get(key));

        Map<OrderId, State> fixed = new HashMap<>();
        OrderId id = new OrderId("T1", "A");
        fixed.put(id, new State(1, "pending"));
        fixed.put(id, new State(2, "paid"));
        State current = fixed.get(new OrderId("T1", "A"));
        if (fixed.size() != 1 || !new State(2, "paid").equals(current))
            throw new AssertionError();
        if (fixed.containsKey(new OrderId("T2", "A"))) throw new AssertionError();
        System.out.println(current.status());
    }
}
```

**Walkthrough.** The original node retains hash 1. The next get searches with hash 2. Reference identity cannot rescue a lookup in the wrong bucket. The corrected map replaces the value for the same logical order and a freshly constructed equal key retrieves it. The observed output is `size=1, get=null` followed by `paid`.

**Edge cases and cost.** A revision history requires a different contract, such as immutable order-and-revision keys. For out-of-order updates, reject stale revisions explicitly. The fixed version takes expected O(1) per lookup or update with well-distributed bounded keys and O(u) storage for u orders. Rebuild a damaged cache from trusted records because entries may already conflict.

### Problem 2 — Resolve an effective price

**Problem.** A product costs 500 cents from minute 60 and 650 cents from minute 120. Each price remains active until the next change. Return no price before the first change, reject duplicate starts, and list changes in a half-open interval. Assume a single day with start minutes 0 through 1439.

**Approach.** A linear scan works for a few rules. A TreeMap supports frequent insertions and predecessor lookups. Use floorEntry for an inclusive start and a backed subMap for the range, then copy the keys before returning.

**Complete program — PriceBook.java**

```java
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.OptionalInt;
import java.util.TreeMap;

public class PriceBook {
    private final NavigableMap<Integer, Integer> starts = new TreeMap<>();

    private static void checkMinute(int minute) {
        if (minute < 0 || minute >= 1440)
            throw new IllegalArgumentException("minute");
    }

    void add(int minute, int cents) {
        checkMinute(minute);
        if (cents < 0) throw new IllegalArgumentException("price");
        if (starts.putIfAbsent(minute, cents) != null)
            throw new IllegalArgumentException("duplicate");
    }

    OptionalInt priceAt(int minute) {
        checkMinute(minute);
        Map.Entry<Integer, Integer> e = starts.floorEntry(minute);
        return e == null ? OptionalInt.empty() : OptionalInt.of(e.getValue());
    }

    List<Integer> changes(int from, int until) {
        if (from < 0 || from > until || until > 1440)
            throw new IllegalArgumentException("range");
        return new ArrayList<>(starts.subMap(from, true, until, false).keySet());
    }

    public static void main(String[] args) {
        PriceBook p = new PriceBook();
        if (p.priceAt(0).isPresent()) throw new AssertionError();
        p.add(120, 650);
        p.add(60, 500);
        if (p.priceAt(59).isPresent() || p.priceAt(60).getAsInt() != 500 ||
            p.priceAt(119).getAsInt() != 500 || p.priceAt(120).getAsInt() != 650 ||
            p.priceAt(1439).getAsInt() != 650) throw new AssertionError();
        if (!p.changes(60, 120).equals(Arrays.asList(60)) ||
            !p.changes(60, 60).isEmpty()) throw new AssertionError();
        try {
            p.add(60, 999);
            throw new AssertionError("duplicate accepted");
        } catch (IllegalArgumentException ex) {
            if (!"duplicate".equals(ex.getMessage())) throw ex;
        }
        System.out.println(p.priceAt(119).getAsInt() + " -> " +
                           p.priceAt(120).getAsInt());
    }
}
```

**Walkthrough.** At 119 the greatest start at or below the query is 60. At 120 the new rule applies immediately. Output is `500 -> 650`. Using lowerEntry would return the old price at the boundary. The interval [60, 120) includes only 60.

**Edge cases and cost.** Zero is a valid price, so absence uses OptionalInt. For rules with expiry gaps, verify the selected rule's end before accepting it. Use actual instants for schedules spanning dates and time-zone changes. With n rules, add and predecessor lookup cost O(log n). Reporting r changes costs O(log n + r) with O(r) result space. The index retains O(n) entries.

### Problem 3 — Keep the K slowest requests

**Problem.** Given a stream of unique request IDs with nonnegative latencies, return at most k entries in descending latency order. Break ties by ascending ID. Input `b:90, a:90, c:120, d:10` with k = 2 should return `c:120, a:90`.

**Approach.** Sorting all n observations takes O(n log n) time in the general case and retains all observations. Instead keep a heap of at most k winners. The crucial design choice is that the **worst retained candidate** must sit at the head. Reverse the entire output comparator, including its tie-breaker.

**Complete program — Slowest.java**

```java
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

public class Slowest {
    record Sample(String id, long millis) {
        Sample {
            if (id == null || id.isBlank() || millis < 0)
                throw new IllegalArgumentException("sample");
        }
    }

    static final Comparator<Sample> BEST =
        Comparator.comparingLong(Sample::millis).reversed()
                  .thenComparing(Sample::id);

    static List<Sample> top(Iterable<Sample> input, int k) {
        if (k < 0) throw new IllegalArgumentException("k");
        if (k == 0) return List.of();
        PriorityQueue<Sample> keep = new PriorityQueue<>(BEST.reversed());
        for (Sample item : input) {
            if (keep.size() < k) {
                keep.offer(item);
            } else if (BEST.compare(item, keep.element()) < 0) {
                keep.poll();
                keep.offer(item);
            }
        }
        List<Sample> result = new ArrayList<>(keep);
        result.sort(BEST);
        return List.copyOf(result);
    }

    public static void main(String[] args) {
        Sample a = new Sample("a", 90);
        Sample b = new Sample("b", 90);
        Sample c = new Sample("c", 120);
        Sample d = new Sample("d", 10);
        List<Sample> input = List.of(b, a, c, d);
        List<Sample> result = top(input, 2);
        if (!result.equals(List.of(c, a))) throw new AssertionError(result);
        if (!top(List.of(b, a), 1).equals(List.of(a))) throw new AssertionError();
        if (!top(input, 9).equals(List.of(c, a, b, d))) throw new AssertionError();
        if (!top(input, 0).isEmpty() || !top(List.of(), 2).isEmpty())
            throw new AssertionError();
        try {
            top(input, -1);
            throw new AssertionError("negative k accepted");
        } catch (IllegalArgumentException ex) {
            if (!"k".equals(ex.getMessage())) throw ex;
        }
        for (Sample s : result) System.out.println(s.id() + ":" + s.millis());
    }
}
```

**Walkthrough.** After b and a arrive, b is the worse tie and sits at the head. Candidate c has higher latency and replaces b. Candidate d cannot beat a. Sorting the retained entries produces the required order. Heap iteration alone would not guarantee this.

**Why it works.** After each insertion, the heap holds the best min(k, items seen) observations. Once full, any candidate that cannot beat its worst member cannot displace any other member either. A better candidate displaces exactly that worst member, preserving the invariant.

**Edge cases and cost.** For m = min(n, k) and positive k, worst-case processing takes O(n log(m + 1)) plus O(m log(m + 1)) for final ordering, assuming bounded ID comparison cost. The heap and result each require O(m) space. Zero k short-circuits before traversal. Repeated IDs would be separate observations. Ranking unique IDs by their maximum latency requires aggregation or another update strategy. If k approaches n, sorting the whole batch may be simpler.

### Run all five files

```powershell
javac --release 21 -Xlint:all -Werror ListViews.java PaymentImport.java KeyRepair.java PriceBook.java Slowest.java
java ListViews
java PaymentImport
java KeyRepair
java PriceBook
java Slowest
```

Expected console output on the tested JDK

```text
[3, 7] / [1, 2, 3, 2]
2 payments, first=T1
size=1, get=null
paid
500 -> 650
c:120
a:90
```

## 11. Quick revision

| Interview cue | First point to make |
|---|---|
| Fast list insertion | Include the cost of locating the position. |
| Hash collision | Compare stored hash, then identity or equality. |
| Resize from 16 to 32 | The 16 bit selects old index or old index + 16. |
| Treeification | Explain the ordinary ninth insertion and minimum capacity 64 as OpenJDK details. |
| Missing map key | Check null values, equality, mutations and concurrent access. |
| TreeMap lost a row | Check whether distinct business keys compare as zero. |
| Priority queue looks unsorted | Only the head is guaranteed. Poll a copy or sort a snapshot. |
| ConcurrentModificationException | Look for invalid iteration even with one thread. |
| Stable audit report | Copy the structure and freeze relevant element values. |

**Interview-ready summary.** “For the payment batch I need first-seen order and lookup by a stable tenant-scoped key, so I use LinkedHashMap. I compare duplicate payloads before accepting a retry. Expected processing time is linear in the batch size, and storage grows with the number of unique requests. The map belongs to one invocation. Durable deduplication belongs at the persistence boundary.”

## 12. References

- The Java 21 [HashMap API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html) and [HashSet API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashSet.html) document performance assumptions, iteration and synchronization. The [OpenJDK 21u HashMap implementation](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/classes/java/util/HashMap.java) shows the hash spread, putVal, resize, treeifyBin and TreeNode.split paths.
- The Java 21 [ArrayList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html) and [LinkedList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedList.html) specifications describe their storage and access patterns. [SequencedCollection](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SequencedCollection.html) explains encounter order and reversed views.
- [TreeMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeMap.html) documents ordering and comparator consistency. [PriorityQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/PriorityQueue.html) describes head selection, traversal and operation costs.
- Further reading includes [Map and mutable keys](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html), [LinkedHashMap and access order](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html), [JEP 180 on collision handling](https://openjdk.org/jeps/180) and [JEP 431 on sequenced collections](https://openjdk.org/jeps/431).

## Java 25 LTS addendum

### What changed for a large in-memory index?

Java 21 already supplied SequencedMap and reversed views. Java 25 retains those contracts. A relevant change for collection-heavy services is **compact object headers** in HotSpot. Introduced experimentally in JDK 24, they became a product option in JDK 25. On supported builds the opt-in flag is `-XX:+UseCompactObjectHeaders`. This is a VM layout choice. It does not change hash equality, iteration guarantees or asymptotic complexity.

Consider a million-element ArrayList and LinkedList containing references to the same domain objects. The linked list adds a node per element. The array-backed list stores references together. Smaller headers can benefit allocations with many small objects, but alignment can absorb part or all of the saving. A smaller header does not shorten each reference in an array. Measure retained memory and GC behavior with the same heap settings and workload before choosing a representation.

**Inspect your JDK 25 build** · Run in PowerShell with the JDK 25 bin directory on PATH.

```powershell
java -XX:+PrintFlagsFinal -version 2>&1 | Select-String 'UseCompactObjectHeaders'
javap -private -constants java.util.HashMap | Select-String 'TREEIFY_THRESHOLD|MIN_TREEIFY_CAPACITY'
```

The first command reports the flag for that process. The second shows the constants behind §4.4. The tested JDK 25 build still reports treeification threshold 8, untreeification threshold 6 and minimum treeification capacity 64. These are implementation details. A constant alone cannot tell you which insertion triggers conversion or how a removal is handled.

**Interview check.** Would smaller headers make LinkedList the default queue? No. Node allocation, pointer traversal and locality still matter. Compare ArrayDeque first for end operations. For bounded batches over a list, [A06's gatherer example](A06-functional-java-and-streams.md#java-25-lts-addendum) shows an alternative to retaining backed subList views.

See [JDK 24 changes](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-24.html), [JDK 25 changes including JEP 519](https://docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-25.html) and [the Java 25 HashMap contract](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/HashMap.html).

[All Java 25 updates](../../PROGRESS.md#java-25-lts-updates) · [Update guide](../../LTS_UPDATES.md)

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Next · A06](A06-functional-java-and-streams.md)

[Previous · A04 — Generics and type system](A04-generics-and-type-system.md) · [Volume A progress](../../PROGRESS.md)

**A05 generated.** Reading is tracked independently. The next chapter is **A06 — Functional Java and Streams** (P0). Use `NEXT` to generate it or `READ AND NEXT` to confirm A05 as read and generate A06.

**Verification.** All five programs extracted from this chapter compiled with javac 21.0.5 using `--release 21 -Xlint:all -Werror`. Each ran successfully and produced the output shown. PriceBook also compiled with `--release 8`. Java 8 execution, concurrency testing and performance benchmarks were outside these checks.
