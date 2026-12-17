# C03 — Linked lists, stacks and queues

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · C01 introduces complexity and C02 explains moving windows. This chapter develops the linked structures and traversal rules from first principles.
- **Environment** · JDK 25, standard library, no preview features. Six standalone programs and one cross-check harness.
- **Goals** · Reverse a chain without losing nodes, choose the correct middle, locate a cycle entry, match nested delimiters, resolve pending comparisons and compute minimum hop counts.

[Fundamentals](#3-fundamentals) · [Pointer traces](#4-internal-mechanics) · [Rolling maximum](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Four solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A monitoring service records latencies of `[40, 90, 70, 80, 100]` milliseconds. Two teams ask about the same data.

- “After each request, how many requests pass before we see a strictly higher latency?” The answers are `[1, 3, 1, 1, 0]`, with zero meaning no later increase.
- “What was the maximum in each group of three consecutive requests?” The answers are `[90, 90, 100]`.

When 80 arrives, it resolves the question for 70. It also replaces 70 as a candidate for any future rolling maximum because it is larger and expires later. Yet 90 must stay available in both problems. The difference appears when 90 ages out of the rolling window. A stack has no convenient way to evict its oldest pending item. A deque does.

The useful interview question is **which item must I access next, and what proves I can forget it?** For linked nodes, ask a second question before overwriting a link. Which reference will still lead to the rest of the data?

| Task | State to keep | Reason for the next operation |
|---|---|---|
| Reverse a chain | Reversed prefix and untouched suffix | Save the successor before redirecting the link |
| Detect a cycle | Two positions with different speeds | Repeated visits to the same node reveal a loop |
| Match delimiters | Expected closers | The most recent unfinished opening must close first |
| Next greater value | Unresolved indices | A greater arrival settles smaller pending values |
| Rolling maximum | Unexpired candidate indices | Expire from the front and discard dominated values at the back |
| Minimum hops | Discovered vertices awaiting expansion | Process vertices in order of distance |

## 3. Fundamentals

### 3.1 Nodes, references and ownership

A singly linked node holds a payload and a reference to its successor. The head is a reference to the first node. Null denotes an empty chain or the end of a finite chain. A doubly linked node also points backward. Updating a doubly linked structure requires keeping both directions consistent.

```text
head ──► A(7) ──► B(7) ──► C(2) ──► null
                    ▲
other ──────────────┘
```

A and B contain equal values and occupy distinct nodes. Compare references with `==` when identity matters. A value-based equality method could merge the two sevens. The reference called other shares the suffix starting at B. Reversing from head also changes what a reader starting at other can reach.

Java passes a copy of the reference into a method. Assigning a new value to a local head parameter leaves the caller's variable unchanged. Mutating the referenced node is visible through every alias. An in-place reversal therefore returns the new head, and the caller must retain it.

| Operation | Singly linked chain | Array-backed list |
|---|---|---|
| Read by arbitrary index | O(n) worst case | O(1) |
| Insert at front | O(1) with head access | O(n) shifts in a dense list |
| Append | O(1) with a maintained tail, otherwise O(n) | Amortized O(1) for ArrayList |
| Remove a known successor | O(1) with its predecessor | Usually O(n) shifts |
| Find a value without an index | O(n) | O(n) |

The search for the predecessor can dominate the splice. Given only a singly linked tail node, there is no general constant-time way to unlink it without its predecessor or extra metadata. Copying the successor's payload changes node identity semantics and fails at the tail.

Java's LinkedList is doubly linked and exposes a collection API. It does not expose its internal nodes for interview-style rewiring. Indexed access traverses from the nearer end. A loop over `list.get(i)` for every index can therefore cost Θ(n²). Use an iterator for sequential traversal.

### 3.2 Stack, queue and deque contracts

A stack processes the latest pending item first (LIFO). A FIFO queue processes the earliest enqueued item first. A deque supports both ends. A Java Queue implementation can impose another ordering, as PriorityQueue does. The BFS proof below depends specifically on FIFO.

| Intent | Throws on failure | Returns a special value |
|---|---|---|
| Insert at front | `addFirst(x)` or `push(x)` | `offerFirst(x)` returns false on capacity refusal |
| Insert at back | `addLast(x)` | `offerLast(x)` |
| Remove front | `removeFirst()` or `pop()` | `pollFirst()` returns null when empty |
| Read front | `getFirst()` | `peekFirst()` returns null when empty |
| Remove back | `removeLast()` | `pollLast()` returns null when empty |
| Read back | `getLast()` | `peekLast()` returns null when empty |

Use `Deque<Integer> pending = new ArrayDeque<>();` for local work. ArrayDeque prohibits null, grows as needed and is unsynchronized. Ordinary end operations take amortized constant time. Searching for a value, including `remove(Object)`, can scan the deque. Supplying an initial capacity does not impose a maximum size.

**A Java trap.** If a deque holds indices, `remove(3)` selects removal by object value through boxing. It searches for the Integer 3. To evict the oldest index in the rolling maximum, call `removeFirst()`.

### 3.3 State invariants and progress

An invariant describes what is true before the next iteration. A termination argument explains why the loop eventually ends. A cost argument counts the total work. These are separate claims.

For example, pending indices may stay in decreasing order of value while an incorrect loop repeatedly peeks at the same entry. The order invariant holds, but the loop makes no progress. In the monotonic algorithms below, each successful inner iteration removes one entry permanently. Each index can pay for at most one removal.

## 4. Internal mechanics

### 4.1 Reverse without losing the suffix

At each loop boundary, previous heads a reversed prefix and current heads the untouched suffix. For a finite chain with exclusive ownership, those groups are disjoint and together contain all original nodes.

```text
Before                 previous → A → null       current → B → C → null
Save current.next      next → C
Redirect current.next  current → B → A → null    next → C → null
Advance                previous → B → A → null   current → C → null
```

If you redirect B.next before saving C, following B.next leads back to A. This is the first line to inspect when a reversal loses nodes. On completion, current is null and previous reaches the whole chain in reverse order. The original head is now the tail.

### 4.2 Middle selection is a contract

Start slow and fast at head. Advance slow once and fast twice while fast and its next node exist. After t iterations they have advanced t and 2t links respectively. For length n, the loop completes floor(n/2) iterations. With zero-based indices that picks the second middle of an even-length list.

| Length | Second-middle position | First-middle position |
|---:|---|---|
| 0 | null | null |
| 1 | 0 | 0 |
| 2 | 1 | 0 |
| 4 | 2 | 1 |
| 5 | 2 | 2 |

For the first middle, start fast one node ahead when head exists. This matters when splitting a list for merge sort. Splitting **after** the second middle of a two-node list leaves the first part unchanged, so the recursion fails to shrink.

### 4.3 Floyd's cycle detection and entry proof

Suppose a reachable chain has μ links before the cycle entry and a cycle length λ. Advance slow by one and fast by two, comparing references **after** moving. Comparing the initial positions would report every nonempty input as cyclic.

```text
A → B → C → D → E
        ▲       │
        └───────┘

moves       0  1  2  3
slow        A  B  C  D
fast        A  C  E  D
```

Once both are inside the cycle, fast gains one position per iteration modulo λ. They meet within at most λ more iterations. An acyclic chain instead makes fast reach the end or a node without a successor.

At a meeting after t slow steps, fast has traveled 2t steps. Their distance difference t is a multiple of λ. The meeting point is (t − μ) steps past the entry modulo λ. Moving μ more steps takes that pointer to offset t modulo λ, which is zero. A second pointer starting at head also reaches the entry after μ steps. Move both one step at a time until they meet.

In the example μ = 2 and λ = 3. The first meeting is D. The reset walk visits (A,D), (B,E), then (C,C). Returning the first meeting would have returned the wrong node. A self-loop and a cycle starting at head both satisfy the same argument.

### 4.4 Monotonic stack versus monotonic deque

For a next **strictly greater** query, keep unresolved indices in non-increasing order of value from bottom to top. Pop an index only when the incoming value is greater. Equal values are still waiting for a greater one.

For a rolling maximum where only the value matters, a newer equal value can replace an older one. The newer value survives at least as long. If the contract requires the earliest maximum index on a tie, keep equal candidates until they expire.

| Input | Strictly greater wait | Greater-or-equal wait |
|---|---|---|
| [5, 5, 6] | [2, 1, 0] | [1, 1, 0] |
| [5, 5] | [0, 0] | [1, 0] |

Storing indices lets us measure distance, expire old observations and distinguish equal values. Storing the values alone loses those distinctions.

### 4.5 FIFO and breadth-first search

Consider directed service dependencies. An edge from A to B means A calls B. A hop is one edge.

```text
A → B → D → E
│       ▲
└──► C ─┘
```

| Vertex removed | Queue after expansion | Newly assigned distance |
|---|---|---|
| Initial | A | A = 0 |
| A | B, C | B = 1, C = 1 |
| B | C, D | D = 2 |
| C | D | None. D was already discovered |
| D | E | E = 3 |
| E | Empty | None |

Mark a vertex discovered when enqueuing it. Two parents may otherwise enqueue the same child before either copy is processed. FIFO ensures that the queue contains the rest of the current layer followed by the next layer. The first discovery therefore supplies a minimum hop count. If edges carry different costs, the fewest hops can be more expensive than a longer path.

## 5. Implementation

Save each complete listing in a file named after its public class in one empty directory. Run these commands with JDK 25.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Ends.java RollingPeak.java
java Ends
java RollingPeak
```

### 5.1 Ends.java — one implementation, two processing orders

```java
import java.util.ArrayDeque;
import java.util.Deque;

public class Ends {
    public static void main(String[] args) {
        Deque<String> stack = new ArrayDeque<>();
        Deque<String> queue = new ArrayDeque<>();
        for (String item : new String[]{"A", "B", "C"}) {
            stack.push(item);
            queue.addLast(item);
        }
        String lifo = stack.pop() + stack.pop() + stack.pop();
        String fifo = queue.removeFirst() + queue.removeFirst() + queue.removeFirst();
        if (!lifo.equals("CBA") || !fifo.equals("ABC")
                || stack.peekFirst() != null || queue.pollFirst() != null) {
            throw new AssertionError();
        }
        System.out.println(lifo + " " + fifo);
    }
}
```

Expected output is `CBA ABC`. Both remove from the front. Insertion at the front reverses arrival order. Insertion at the back preserves it.

### 5.2 RollingPeak.java — maximum latency over the last k requests

A monitoring job receives nonnegative integer latencies in completion order. Emit one peak per complete k-request window. Reject an invalid width or negative sample. A request-count window has no fixed duration.

```java
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;

public class RollingPeak {
    public static int[] maxima(int[] ms, int k) {
        Objects.requireNonNull(ms);
        if (k < 1 || k > ms.length) throw new IllegalArgumentException("width");
        int[] result = new int[ms.length - k + 1];
        Deque<Integer> candidates = new ArrayDeque<>();
        for (int i = 0; i < ms.length; i++) {
            if (ms[i] < 0) throw new IllegalArgumentException("negative sample");
            while (!candidates.isEmpty() && candidates.getFirst() <= i - k) {
                candidates.removeFirst();
            }
            while (!candidates.isEmpty() && ms[candidates.getLast()] <= ms[i]) {
                candidates.removeLast();
            }
            candidates.addLast(i);
            if (i >= k - 1) result[i - k + 1] = ms[candidates.getFirst()];
        }
        return result;
    }

    public static void main(String[] args) {
        int[] peaks = maxima(new int[]{40, 90, 70, 80, 100}, 3);
        if (!Arrays.equals(peaks, new int[]{90, 90, 100})
                || !Arrays.equals(maxima(new int[]{8, 4, 3}, 2), new int[]{8, 4})
                || !Arrays.equals(maxima(new int[]{7, 7}, 1), new int[]{7, 7})) {
            throw new AssertionError();
        }
        System.out.println(Arrays.toString(peaks));
    }
}
```

Expected output is `[90, 90, 100]`. The entries below show index/value pairs from front to back.

| Arrival | Candidates after insertion | Output |
|---|---|---|
| 40 | 0/40 | Warming up |
| 90 | 1/90 | Warming up |
| 70 | 1/90, 2/70 | 90 |
| 80 | 1/90, 3/80 | 90 |
| 100 | 4/100 | 100 |

At the last arrival, index 1 expires and 100 displaces 80. Each discarded candidate either expired or has a newer replacement at least as large. The remaining values decrease toward the back, making the front maximal. Each index enters and leaves at most once. Total time is Θ(n), auxiliary space O(k) and output space Θ(n − k + 1). Rescanning each window would cost Θ((n − k + 1)k).

## 6. Alternatives and trade-offs

| Choice | Useful when | Cost or caveat |
|---|---|---|
| Iterative reversal | Caller owns a finite mutable chain | O(1) extra space, mutates shared nodes if ownership is wrong |
| Recursive reversal | Depth is bounded and recursion clarifies the proof | O(n) call stack, possible StackOverflowError |
| Identity-based visited set | Need a simple cycle witness or a traversal history | Expected O(n) time, O(n) storage |
| Floyd's algorithm | Each node has at most one successor | O(n) time, O(1) storage, needs stable links |
| ArrayDeque | Local stack, FIFO or double-ended candidates | Amortized O(1) ends, no built-in capacity limit |
| LinkedList | Already positioned at an interior edit via a ListIterator | Node overhead and traversal to locate the position |
| Primitive int array with a top index | Known upper bound and measured boxing pressure | Predictable storage, explicit bounds and index management |
| ArrayBlockingQueue | Multiple workers need a fixed-capacity FIFO | Choose a full-queue policy and account for contention |

An identity-based set can be created with `Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>())`. Add each node encountered. The first failed insertion identifies the entry of a reachable cycle in a singly linked chain. In a general directed graph, reaching an already discovered vertex can simply mean two paths converge.

**Java 8 and 21.** The core Deque operations and algorithms here also work on Java 8. For a Java 8 port, replace the arrow switch in Brackets with traditional case labels and use explicit bounds checks in Hops in place of Objects.checkIndex. Java 21 and 25 support the same end-operation idioms used here. Choose Deque for stack behavior as recommended by its API. No preview features or framework dependencies are needed.

## 7. Production considerations

1. **Establish ownership before mutation.** Run reversal under exclusive ownership or copy a stable snapshot. A preflight cycle check cannot protect against concurrent changes after the check. Making a single next field volatile cannot make a multi-link reversal atomic.
2. **Bound input and working state.** Limit allowed nesting depth, vertices, edges, batch sizes and per-tenant work. A wide BFS frontier can exhaust memory even on a shallow graph. Return a clearly marked incomplete result or reject the job if a limit is reached.
3. **Plan for overload.** ArrayDeque grows with available memory. For a shared bounded queue, decide whether a full queue should reject, wait within a deadline or route work elsewhere. Check the result of offer. Indefinite blocking can deadlock if all consumers are waiting to submit to the same full queue.
4. **Measure waiting as well as depth.** Track accepted, completed, rejected and retried work, oldest queued age and enqueue-to-start latency. A small queue with one stuck request can still violate a deadline. Avoid payloads or unbounded identifiers in logs and metric labels.
5. **Separate order from completion.** FIFO governs which task is removed first. Parallel workers can finish out of order. If business operations require per-key sequencing, partition by key and coordinate retries and acknowledgment within each partition.
6. **Diagnose retention.** Inspect which references keep an obsolete chain or queue reachable. An abandoned cycle can be collected when unreachable. A live head pointing into a large chain keeps the reachable suffix alive. Measure retained size and allocation rate separately.

## 8. Interview questions and answers

### 1. Why can a constant-time insertion still lead to quadratic code?

The splice is cheap once I know the predecessor. If every insertion starts by walking from head to the end, the total traversal grows as 0 + 1 + … + (n − 1). Maintaining a tail avoids repeated searches, provided every mutation keeps it correct.

### 2. Why return the new head after reversal?

Java copies the reference into the parameter. Changing that local reference cannot update the caller's variable. The original head becomes the tail, so continuing from it would expose only one node.

### 3. What changes if two lists share a suffix?

Rewiring the shared nodes affects both views. I would clarify whether mutation is allowed, identify the ownership boundary and copy if either view must be preserved. For a copy, I would also clarify whether payload objects may remain shared.

### 4. How do you choose the middle for an even-length list?

I ask which of the two is required. Starting both at head gives the second middle. Starting fast one node ahead gives the first. For a recursive split after the middle, I test length two to prove that both subproblems shrink.

### 5. Why compare references in cycle detection?

Equal payloads can occur at different positions. A cycle means reaching the same node object again. Identity comparison captures that property even if a domain class later overrides equals.

### 6. How do you determine the cycle length after a meeting?

Leave one pointer at the meeting node. Move another pointer once and count one step, then continue until it returns to that node. The positive step count is λ. A self-loop therefore has length one.

### 7. Is checking the number of open and close brackets enough?

For one bracket type, a running balance with no negative prefix and a final zero works. For multiple types, `([)]` has matching counts but violates nesting. The most recent unclosed type determines which closer is legal.

### 8. Can a monotonic stack take quadratic time on descending input?

The next-greater algorithm pushes all descending values without popping. A final large value can trigger a linear burst of pops, but each index is popped once at most. The full run is linear while one arrival can take linear time. This distinction matters for per-event latency targets.

### 9. Why mark BFS vertices at enqueue time?

It reserves each vertex's queue position on first discovery. With FIFO and equal edge costs, that discovery is already shortest. Marking later can let several parents enqueue the same child, increasing queue occupancy and complicating predecessor selection.

### 10. Can I swap a stack into BFS and still find the shortest path?

A stack explores the latest discovered branch first. A deep branch can claim a vertex before a shorter branch is expanded. First discovery then loses the minimum-distance guarantee. For unweighted minimum hops I keep FIFO. For nonnegative unequal costs I would consider Dijkstra's algorithm.

## 9. Production scenarios

### 1. A migration hangs while enumerating imported records. How would you investigate?

Confirm whether the records form a single-successor chain or a branching graph. For a stable chain, use Floyd's detector and record the entry and cycle length with safe identifiers. Quarantine the malformed import. A repeated business value alone is insufficient evidence. Repair only after establishing which link the source intended.

### 2. A downstream slowdown causes worker memory to climb. What should change?

Compare arrival and completion rates, queue age, retained payload size and retry volume. When producers outrun consumers persistently, a larger queue delays saturation. Bound admission, set a deadline, surface rejections and restrict retries. If accepted jobs must survive restarts, use durable storage with explicit acknowledgment and idempotent processing.

### 3. Rolling peaks are wrong after moving from batch files to live events. Why?

Check the ordering contract first. The deque assumes increasing arrival positions. For event-time windows, late observations can belong inside an already emitted window. Define a lateness allowance and choose buffering, corrections or documented rejection. Compare a replay with a sorted reference scan and include equal timestamps and peaks at the expiry boundary.

### 4. A dependency report says a database is two hops away but the route is slow. Is BFS wrong?

Verify edge direction, graph revision and whether the objective is hop count or latency. A two-hop path can have higher combined latency than three fast edges. Retain BFS for reachability and minimum hops. If additive nonnegative edge costs are meaningful, use a weighted shortest-path algorithm. For parallel calls, first model how the service actually waits for results.

## 10. Solved problems

Each listing includes a main method with checks that run without assertion flags. The final harness compares the algorithms with independent references. Array and string inputs must be non-null. For a linked chain, a null head represents an empty chain.

### 10.1 Chains.java — inspect and reverse a singly linked chain

**Problem.** Find the cycle entry if present. For finite chains, return the second middle and reverse the original nodes in place. Reject cyclic input to middle and reversal before changing any link. The caller owns the chain exclusively and the topology stays stable during inspection.

For `A → B → C → D`, return C as the middle and `D → C → B → A` after reversal. If D points to B, return B as the cycle entry. The payloads may all be identical.

**Approach.** A direct solution saves node references in encounter order with an identity set to detect repetition. It can then index the middle and reconnect nodes in reverse order with O(n) storage. Use the two-speed proof in §4.3 and a saved successor to reduce auxiliary storage to O(1).

```java
public class Chains {
    public static final class Node {
        final int value;
        Node next;

        public Node(int value) {
            this.value = value;
        }
    }

    public static Node cycleEntry(Node head) {
        Node slow = head, fast = head;
        while (fast != null && fast.next != null) {
            slow = slow.next;
            fast = fast.next.next;
            if (slow == fast) {
                Node fromHead = head;
                while (fromHead != slow) {
                    fromHead = fromHead.next;
                    slow = slow.next;
                }
                return slow;
            }
        }
        return null;
    }

    private static void requireFinite(Node head) {
        if (cycleEntry(head) != null) throw new IllegalArgumentException("cycle");
    }

    public static Node middle(Node head) {
        requireFinite(head);
        Node slow = head, fast = head;
        while (fast != null && fast.next != null) {
            slow = slow.next;
            fast = fast.next.next;
        }
        return slow;
    }

    public static Node reverse(Node head) {
        requireFinite(head);
        Node previous = null, current = head;
        while (current != null) {
            Node next = current.next;
            current.next = previous;
            previous = current;
            current = next;
        }
        return previous;
    }

    public static void main(String[] args) {
        Node a = new Node(7), b = new Node(7), c = new Node(7), d = new Node(7);
        a.next = b;
        b.next = c;
        c.next = d;
        if (middle(a) != c || reverse(a) != d || d.next != c || c.next != b
                || b.next != a || a.next != null) throw new AssertionError();
        a.next = c;
        if (cycleEntry(d) != c) throw new AssertionError();
        System.out.println("Chains OK");
    }
}
```

**Walkthrough.** After reversal, the test links A back to C. From D the loop is C → B → A → C. All payloads are seven, so checking the returned object catches a value-based implementation. The finite-input guard adds a pass to middle and reverse. When a trusted caller guarantees a finite chain, their inner loops alone suffice.

Each operation costs O(n) time for n distinct reachable nodes and O(1) auxiliary space. The returned reference is constant size. Reversal allocates no replacement nodes.

### 10.2 Brackets.java — validate nested delimiters

**Problem.** Accept only `()`, `[]` and `{}` arranged in correctly nested order. Empty text is valid. Reject every other character. Thus `{[()]}` passes, `([)]` fails and `(a)` fails.

Repeatedly deleting adjacent matching pairs is easy to explain but can rebuild a length-n string Θ(n) times on deep nesting. Instead, push the exact closer required by each opener.

```java
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

public class Brackets {
    public static boolean valid(String text) {
        Objects.requireNonNull(text);
        Deque<Character> expected = new ArrayDeque<>();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '(' -> expected.push(')');
                case '[' -> expected.push(']');
                case '{' -> expected.push('}');
                case ')', ']', '}' -> {
                    if (expected.isEmpty() || expected.pop() != c) return false;
                }
                default -> { return false; }
            }
        }
        return expected.isEmpty();
    }

    public static void main(String[] args) {
        if (!valid("") || !valid("{[()]}") || !valid("()[]{}")
                || valid("([)]") || valid("]") || valid("(a)") || valid("(()")) {
            throw new AssertionError();
        }
        System.out.println("Brackets OK");
    }
}
```

For `([)]`, the expected closer after the first two characters is `]`. Seeing `)` ends the scan immediately. At every successful step the stack holds the unmatched obligations in reverse opening order. An empty stack at the end proves that none remain. The alphabet is ASCII, so char comparisons suffice.

Worst-case Θ(n) time, O(h) auxiliary space for peak nesting depth h and O(1) output. A source-code validator would need a tokenizer to handle quoted strings and comments before applying a nesting rule.

### 10.3 NextRise.java — distance to the next strictly greater reading

**Problem.** For each reading, return the distance to the first later reading strictly greater than it. Return zero when no such reading exists. For `[5, 5, 6, 4]`, return `[2, 1, 0, 0]`.

A direct scan checks later values from every position until a larger one appears. Descending input forces Θ(n²) comparisons. Keep unresolved indices in a stack so each new reading resolves all eligible pending positions at once.

```java
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;

public class NextRise {
    public static int[] distances(int[] readings) {
        Objects.requireNonNull(readings);
        int[] answer = new int[readings.length];
        Deque<Integer> pending = new ArrayDeque<>();
        for (int i = 0; i < readings.length; i++) {
            while (!pending.isEmpty() && readings[pending.peek()] < readings[i]) {
                int earlier = pending.pop();
                answer[earlier] = i - earlier;
            }
            pending.push(i);
        }
        return answer;
    }

    public static void main(String[] args) {
        if (!Arrays.equals(distances(new int[]{5, 5, 6, 4}), new int[]{2, 1, 0, 0})
                || !Arrays.equals(distances(new int[]{40, 90, 70, 80, 100}),
                                  new int[]{1, 3, 1, 1, 0})
                || !Arrays.equals(distances(new int[]{Integer.MIN_VALUE, Integer.MAX_VALUE}),
                                  new int[]{1, 0})
                || distances(new int[0]).length != 0) throw new AssertionError();
        System.out.println("NextRise OK");
    }
}
```

At index 1 the equal five leaves both positions pending. At index 2 the six pops index 1 and then index 0. The distances are one and two respectively. The six and four never receive a higher reading, so their answers stay zero.

**Why the first greater reading wins.** Any pending value smaller than the arrival has only values at most as large above it. The loop reaches and resolves it on that very arrival. If an earlier greater reading existed, the index would already have been popped. Comparing values directly avoids overflow from subtracting extreme int readings.

Total Θ(n) time, O(n) auxiliary space in the worst case and Θ(n) output. The maximum stack depth occurs on non-increasing input.

### 10.4 Hops.java — minimum dependency hops with BFS

**Problem.** Given a directed adjacency list with vertices 0 through V − 1 and a valid source, return each vertex's minimum number of edges from the source. Use −1 for unreachable vertices. Accept self-loops and duplicate edges. Reject invalid endpoints and null rows even in disconnected components. An empty graph has no valid source.

For `[[1,2],[3],[3],[1],[]]` starting at 0, return `[0,1,1,2,-1]`. There are two ways to reach 3, a cycle back to 1 and an isolated vertex 4.

A straightforward method repeatedly relaxes every edge, propagating improvements for up to V − 1 rounds. A shortest unweighted path never needs a repeated vertex. BFS exploits equal edge costs to finalize each distance at discovery.

```java
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;

public class Hops {
    public static int[] distances(int[][] graph, int source) {
        Objects.requireNonNull(graph);
        int n = graph.length;
        Objects.checkIndex(source, n);
        for (int[] row : graph) {
            Objects.requireNonNull(row);
            for (int v : row) Objects.checkIndex(v, n);
        }
        int[] distance = new int[n];
        Arrays.fill(distance, -1);
        Deque<Integer> queue = new ArrayDeque<>();
        distance[source] = 0;
        queue.addLast(source);
        while (!queue.isEmpty()) {
            int u = queue.removeFirst();
            for (int v : graph[u]) {
                if (distance[v] != -1) continue;
                distance[v] = distance[u] + 1;
                queue.addLast(v);
            }
        }
        return distance;
    }

    public static void main(String[] args) {
        int[][] graph = {{1, 2}, {3}, {3}, {1}, {}};
        int[] result = distances(graph, 0);
        if (!Arrays.equals(result, new int[]{0, 1, 1, 2, -1})
                || !Arrays.equals(distances(new int[][]{{0, 1, 1}, {}}, 0),
                                  new int[]{0, 1})) throw new AssertionError();
        System.out.println(Arrays.toString(result));
    }
}
```

**Walkthrough.** Expanding 0 assigns distance one to 1 and 2. Expanding 1 claims 3 at distance two. The edge from 2 to 3 finds an assigned distance. The back edge from 3 to 1 also finds an assigned distance. Nothing discovers 4.

**Proof.** The source starts at distance zero. Removing a vertex at distance d appends only undiscovered neighbors at d + 1 behind every remaining distance-d vertex. If a shorter path to a newly discovered neighbor existed, its predecessor would already have been expanded. This contradicts the neighbor's undiscovered state.

The validation pass visits all V rows and E edge entries. The search enqueues each reachable vertex once and scans each reachable row once. Total Θ(V + E) time, O(V) auxiliary queue space and Θ(V) output. To recover a path, record the parent on first discovery and walk back from the destination. Neighbor order can select among equally short paths.

### StructureCheck.java — cross-check topology, order and boundaries

This harness tests four independent properties.

- Build chains of lengths 0 through 32 with equal payloads. Check reversals by reference and try every possible cycle entry. Rejected operations must preserve every link.
- Enumerate strings of length 0 through 7 over two bracket pairs. Repeatedly erase matching neighbors as a reference. The standalone tests add braces and non-bracket input.
- Enumerate arrays of length 0 through 7 over 0, 1 and 2. Scan directly for the next increase and rescan every legal window for its maximum.
- Enumerate all directed graphs on four labeled vertices without self-loops. Each of 12 possible directed edges is present or absent. Compare every source against all-pairs distances computed by allowing one additional intermediate vertex at a time.

```java
import java.util.Arrays;

public class StructureCheck {
    static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    static int chains() {
        int cases = 0;
        for (int n = 0; n <= 32; n++) {
            Chains.Node[] nodes = new Chains.Node[n];
            for (int i = 0; i < n; i++) {
                nodes[i] = new Chains.Node(7);
                if (i > 0) nodes[i - 1].next = nodes[i];
            }
            Chains.Node head = n == 0 ? null : nodes[0];
            check(Chains.cycleEntry(head) == null, "finite " + n);
            check(Chains.middle(head) == (n == 0 ? null : nodes[n / 2]), "middle " + n);
            Chains.Node reversed = Chains.reverse(head);
            Chains.Node cursor = reversed;
            for (int i = n - 1; i >= 0; i--) {
                check(cursor == nodes[i], "reverse " + n);
                cursor = cursor.next;
            }
            check(cursor == null && Chains.reverse(reversed) == head, "restore " + n);
            cases++;
            for (int entry = 0; entry < n; entry++) {
                nodes[n - 1].next = nodes[entry];
                check(Chains.cycleEntry(head) == nodes[entry], "entry " + n + "/" + entry);
                rejects(IllegalArgumentException.class, () -> Chains.reverse(head));
                rejects(IllegalArgumentException.class, () -> Chains.middle(head));
                for (int i = 0; i < n; i++) {
                    Chains.Node next = i + 1 < n ? nodes[i + 1] : nodes[entry];
                    check(nodes[i].next == next, "changed link " + i);
                }
                cases++;
            }
        }
        return cases;
    }

    static int brackets() {
        int cases = 0;
        for (int n = 0, limit = 1; n <= 7; n++, limit *= 4) {
            for (int code = 0; code < limit; code++) {
                StringBuilder input = new StringBuilder();
                int digits = code;
                for (int i = 0; i < n; i++) {
                    input.append("()[]".charAt(digits % 4));
                    digits /= 4;
                }
                String s = input.toString();
                String rest = s;
                while (rest.contains("()") || rest.contains("[]")) {
                    rest = rest.replace("()", "").replace("[]", "");
                }
                check(Brackets.valid(s) == rest.isEmpty(), "brackets " + s);
                cases++;
            }
        }
        return cases;
    }

    static int arrays() {
        int cases = 0;
        for (int n = 0, limit = 1; n <= 7; n++, limit *= 3) {
            for (int code = 0; code < limit; code++) {
                int[] a = new int[n];
                int digits = code;
                for (int i = 0; i < n; i++) {
                    a[i] = digits % 3;
                    digits /= 3;
                }
                int[] waits = new int[n];
                for (int i = 0; i < n; i++) {
                    for (int j = i + 1; j < n; j++) {
                        if (a[j] > a[i]) {
                            waits[i] = j - i;
                            break;
                        }
                    }
                }
                check(Arrays.equals(waits, NextRise.distances(a)), "rise " + Arrays.toString(a));
                for (int k = 1; k <= n; k++) {
                    int[] peaks = new int[n - k + 1];
                    for (int i = 0; i < peaks.length; i++) {
                        peaks[i] = a[i];
                        for (int j = i + 1; j < i + k; j++) {
                            peaks[i] = Math.max(peaks[i], a[j]);
                        }
                    }
                    check(Arrays.equals(peaks, RollingPeak.maxima(a, k)),
                            "peak " + Arrays.toString(a) + " width " + k);
                }
                cases++;
            }
        }
        return cases;
    }

    static int graphs() {
        int cases = 0;
        for (int mask = 0; mask < (1 << 12); mask++) {
            int[][] graph = new int[4][];
            int[][] distance = new int[4][4];
            int bit = 0;
            for (int i = 0; i < 4; i++) {
                int[] row = new int[3];
                int size = 0;
                Arrays.fill(distance[i], 99);
                distance[i][i] = 0;
                for (int j = 0; j < 4; j++) {
                    if (i == j) continue;
                    if ((mask & (1 << bit)) != 0) {
                        row[size++] = j;
                        distance[i][j] = 1;
                    }
                    bit++;
                }
                graph[i] = Arrays.copyOf(row, size);
            }
            for (int via = 0; via < 4; via++) {
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        distance[i][j] = Math.min(distance[i][j],
                                distance[i][via] + distance[via][j]);
                    }
                }
            }
            for (int source = 0; source < 4; source++) {
                int[] result = Hops.distances(graph, source);
                for (int v = 0; v < 4; v++) {
                    int expected = distance[source][v];
                    check(result[v] == (expected == 99 ? -1 : expected),
                            "mask " + mask + " source " + source + " vertex " + v);
                }
                cases++;
            }
        }
        return cases;
    }

    public static void main(String[] args) {
        rejects(IllegalArgumentException.class, () -> RollingPeak.maxima(new int[]{1}, 0));
        rejects(IllegalArgumentException.class, () -> RollingPeak.maxima(new int[]{1}, 2));
        rejects(IllegalArgumentException.class, () -> RollingPeak.maxima(new int[]{-1}, 1));
        rejects(NullPointerException.class, () -> RollingPeak.maxima(null, 1));
        rejects(NullPointerException.class, () -> NextRise.distances(null));
        rejects(NullPointerException.class, () -> Brackets.valid(null));
        rejects(NullPointerException.class, () -> Hops.distances(null, 0));
        rejects(NullPointerException.class, () -> Hops.distances(new int[][]{{}, null}, 0));
        rejects(IndexOutOfBoundsException.class, () -> Hops.distances(new int[0][], 0));
        rejects(IndexOutOfBoundsException.class, () -> Hops.distances(new int[][]{{}, {2}}, 0));
        System.out.println(chains() + " chains, " + brackets() + " strings, "
                + arrays() + " arrays, " + graphs() + " graph/source cases OK");
    }
}
```

Compile all seven files from this chapter in the same directory. The harness uses the five algorithm classes and does not require an external test library.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Ends.java RollingPeak.java Chains.java Brackets.java NextRise.java Hops.java StructureCheck.java
java Ends
java RollingPeak
java Chains
java Brackets
java NextRise
java Hops
java StructureCheck
```

Expected output

```text
CBA ABC
[90, 90, 100]
Chains OK
Brackets OK
NextRise OK
[0, 1, 1, 2, -1]
561 chains, 21845 strings, 3280 arrays, 16384 graph/source cases OK
```

The graph reference uses 99 as an unreachable sentinel because every finite shortest path in these graphs has at most three edges. The artificial bound belongs only to this small test. Production code must derive its limits from its actual contract.

## 11. Quick revision

| Prompt | Key move | Counterexample to test |
|---|---|---|
| Reverse | Save next, redirect current, advance both references | Two nodes, then verify the old head ends at null |
| Middle | Choose fast's initial position | Two nodes with distinct identities |
| Cycle entry | Meet, reset one pointer, walk together | A self-loop and a nonempty prefix before a cycle |
| Valid brackets | Push expected closers | `([)]` and one leftover opener |
| Next strictly greater | Pop strictly smaller pending values | [5, 5, 6] |
| Rolling maximum | Expire at front, remove dominated values at back | [8, 4, 3] at width two |
| Minimum hops | FIFO, mark on enqueue | A diamond, a back edge and an isolated vertex |

**Pointer argument.** “I can still reach the original suffix after every write. I compare node identities and state whether mutation is permitted.”

**Cost argument.** “Each index is inserted once and permanently removed at most once. A single arrival can cause many removals, but the whole scan is linear.”

**Graph argument.** “FIFO processes layers in distance order. The first discovery is shortest when every edge has equal positive cost.”

## 12. References

- [Java 25 Deque](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Deque.html) specifies stack and queue method equivalents and empty-state behavior. [ArrayDeque](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/ArrayDeque.html) covers null handling, growth, concurrency and operation costs.
- [Java 25 LinkedList](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/LinkedList.html) documents indexed traversal. [IdentityHashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/IdentityHashMap.html) explains reference-based key comparison.
- [Java 25 ArrayBlockingQueue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html) covers fixed capacity, FIFO order and insertion choices under load.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C02 — Strings, pointers and windows](C02-strings-pointers-and-windows.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C03 generated.** Next is **C04 — Sorting, search, heaps and intervals** (P0). Use `NEXT` to generate C04 or `READ AND NEXT` to confirm C03 as read and generate C04.

**Verification.** All seven listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All seven ran successfully, including the bounded cross-checks. The examples assume stable input and single-threaded traversal. No concurrency or production load tests were performed.
