# C05 — Trees, graphs and backtracking

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P1 · Java 25 LTS**

- **Background** · C03 explains stacks, queues and breadth-first distances. C04 introduces ordering and heaps. This chapter restates the traversal rules needed for each solution.
- **Environment** · JDK 25, UTF-8 source, standard library only, no preview features. Six examples and one verification harness share a directory. Two examples reuse types from earlier listings.
- **Goals** · Trace tree traversals, validate a binary search tree, distinguish a shared dependency from a directed cycle, order a deployment, count connected regions and generate combinations without duplicates.

[Fundamentals](#3-fundamentals) · [Traces and proofs](#4-internal-mechanics) · [Java examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A release has four tasks. The schema must be ready before either service starts. Both services must be ready before the gateway starts. Draw every arrow **from a prerequisite to a dependent**.

```text
                 Orders (1)
                ↗          ↘
Schema (0)                   Gateway (3)
                ↘          ↗
                 Billing (2)
```

A depth-first walk goes from Schema through Orders to Gateway. It returns to Schema and visits Billing. Billing also leads to Gateway. What should happen on the second encounter?

| Question | Correct treatment of Gateway |
|---|---|
| Which tasks are reachable from Schema? | Count Gateway once |
| Does the graph contain a cycle? | A previously completed Gateway is harmless |
| Can Gateway start as soon as Orders succeeds? | Wait for Billing too |
| Which distinct paths lead from Schema to Gateway? | Include Gateway in both paths |

A single boolean called visited cannot express all four meanings. The important design choice is **what the recorded state certifies and how long that fact remains true**. Reachability lasts for a traversal. Membership in the current path ends when that path returns. A scheduler tracks unsatisfied prerequisites. A backtracking search restores its choices before exploring siblings.

## 3. Fundamentals

### 3.1 Trees, graphs and implicit search spaces

A rooted tree has one root and a unique path from it to each node. Every other node has exactly one parent. A binary tree has distinct left and right child positions, each possibly empty. A binary search tree (BST) adds an ordering invariant. A balanced shape and correct ordering are independent properties.

A graph has vertices and edges. Edges can be directed or undirected. A directed acyclic graph (DAG) allows several parents and contains no directed cycle. The deployment diagram is a DAG. A grid is an implicit graph whose neighbors come from coordinate rules. A combination search also has an implicit structure. A partial selection is a state and adding an eligible item creates a child state.

Use n for a tree's node count, h for the number of nodes on its longest root-to-leaf path and w for the maximum number of nodes at any level. An empty tree has h = 0. For a graph use V vertices and E directed edge entries. Undirected adjacency lists commonly store each logical edge twice.

| Representation | Storage | Enumerate neighbors of u | Good fit |
|---|---|---|---|
| Binary node with two references | O(n) | O(1) | Tree operations |
| Adjacency lists | O(V + E) | O(outdegree(u)) | Sparse graphs, dependency planning |
| Boolean adjacency matrix | O(V²) | O(V) | Dense graphs or frequent edge membership queries |
| Rectangular grid with fixed moves | O(rows × columns) input | O(1) per cell | Maps, regions and flood fill |
| Choices generated on demand | Depends on current state | Depends on available choices | Combinations and constrained search |

When using integer vertex IDs, validate their range and state whether IDs are dense. For sparse external IDs, map them to compact positions or use maps keyed by immutable identifiers. Two vertices can share a display name. Decide whether equality means object identity, business ID or value before building a visited set.

### 3.2 Tree traversal orders

```text
           8
         /   \
        3     10
       / \      \
      1   6      14
```

| Traversal | When to process the node | Output | Example use |
|---|---|---|---|
| Preorder | Before both children | 8, 3, 1, 6, 10, 14 | Copy a hierarchy from parents outward |
| Inorder | Between left and right | 1, 3, 6, 8, 10, 14 | Sorted keys of a valid BST |
| Postorder | After both children | 1, 6, 3, 14, 10, 8 | Compute subtree totals or heights |
| Level order | Increasing distance from root | 8, 3, 10, 1, 6, 14 | Process a hierarchy by depth |

A depth-first traversal (DFS) uses call frames or an explicit stack. On a genuine binary tree it needs O(h) working space. Breadth-first search (BFS) uses a FIFO queue with O(w) working space. It may contain parts of two consecutive levels. Saving the entire result adds O(n) output space to either traversal.

A preorder list of values alone can lose the tree shape. A root with one left child and a root with one right child give the same two values. A serialization can include explicit markers for missing children. A traversal log and a reversible serialization have different contracts.

### 3.3 The global BST invariant

For this chapter every left descendant must be strictly smaller than its ancestor and every right descendant strictly larger. Duplicate keys are invalid. A different duplicate policy requires its own boundary rules.

```text
          10
         /  \
        5    15
            /  \
           6    20
```

Every immediate parent-child comparison passes. Yet 6 is in the right subtree of 10. The correct range at 6 is (10,15), which excludes it. A sound validator propagates ancestor bounds or checks that an inorder traversal is strictly increasing.

Lookup compares a target with the current key and eliminates one subtree per step. It costs O(h). A balanced tree has logarithmic height. Inserting ascending keys into an ordinary unbalanced BST can produce a chain with h = n. A full validation must examine every node on valid input regardless of balance.

### 3.4 What visited means

| Algorithm | State recorded | When it changes |
|---|---|---|
| BFS reachability | Already discovered | Mark on enqueue and retain |
| Directed DFS cycle detection | Unseen, active or finished | Enter active on descent, finish after every outgoing edge |
| Undirected simple graph cycle detection | Visited plus incoming parent | Exclude the edge returning directly to the parent |
| Grid component count | Already assigned to a region | Mark before adding to the frontier |
| Enumerating simple paths | Present on the current path | Add on entry and remove on return |
| Combinations in increasing order | Smallest eligible next value | Pass a larger start to the child and restore the selected prefix |

In an undirected multigraph, two parallel edges can join the same vertices. Skipping every edge to the parent can hide a cycle under a definition that permits two-edge cycles. Track the incoming edge ID when that distinction matters. The directed examples below accept self-loops and repeated edges.

### 3.5 State may be larger than a location

Suppose a robot may pass through exactly one locked door using a single key. Reaching the same cell with the key still available can allow a route that was impossible after spending it. A visited flag per cell can discard the only solution. For an at-most-one-use key, record (row, column, keyAvailable). If the task requires using the key exactly once, also check that condition at the destination.

A useful test is to ask whether two arrivals at the same recorded state have identical legal continuations for the objective. Even when continuations agree, counting every path can require accumulating multiplicities. A boolean reachability flag discards that information.

## 4. Internal mechanics

### 4.1 An explicit DFS stack must remember where to resume

A recursive call implicitly saves the caller's next statement. A stack of vertex IDs alone can implement reachability, but a cycle detector needs to know when all outgoing edges have been processed. Store a frame containing the vertex and its next neighbor index.

Trace the opening graph with neighbor order 1 before 2. The stack below is printed from root to current vertex.

| Action | Active path | Finished vertices |
|---|---|---|
| Enter 0, 1, 3 | 0 → 1 → 3 | None |
| Finish 3, then 1 | 0 | 3, 1 |
| Descend into 2 | 0 → 2 | 3, 1 |
| Inspect 2 → 3 | 0 → 2 | 3, 1 |
| Finish 2 and 0 | Empty | All |

Edge 2 → 3 reaches a finished vertex. Now add edge 3 → 0. During the first descent, 0 is still active. The edge closes the directed cycle 0 → 1 → 3 → 0. Follow parent links from 3 back to 0, reverse that chain and append 0 to show the closing edge.

**Why active matters.** The active frames form one ancestor path. An edge back to an active ancestor supplies the final edge of a directed cycle. A vertex merely waiting in a work queue may be a sibling. Calling every queued vertex active would invalidate this argument.

### 4.2 Topological order by remaining prerequisites

A topological order places u before v for every directed edge u → v. Kahn's algorithm counts incoming edges, queues every vertex with zero incoming edges, and removes the outgoing edges of one ready vertex at a time.

| Step | Remaining incoming counts for 0,1,2,3 | FIFO ready queue | Output |
|---|---|---|---|
| Start | 0,1,1,2 | 0 | Empty |
| Remove 0 | 0,0,0,2 | 1,2 | 0 |
| Remove 1 | 0,0,0,1 | 2 | 0,1 |
| Remove 2 | 0,0,0,0 | 3 | 0,1,2 |
| Remove 3 | 0,0,0,0 | Empty | 0,1,2,3 |

The invariant is that each remaining count equals the number of incoming edges from unprocessed vertices. Selecting a zero-count vertex respects every predecessor. If the queue empties with vertices remaining, each remaining vertex has at least one remaining predecessor. Following predecessors in a finite graph must eventually revisit a vertex. A cycle therefore exists.

**Residual vertices can include innocent dependents.** In 0 → 1 → 0 with an extra 1 → 2, all three are blocked. Only 0 and 1 belong to the cycle. Use a DFS witness to explain one loop. To identify all cyclic groups, consider strongly connected components, including singleton components with a self-loop.

### 4.3 Flood fill turns local moves into components

For the grid below, 1 means land and 0 means water.

```text
1 1 0 0
0 1 0 1
1 0 0 1
```

With four-direction movement, the upper-left component has three cells. The right component has two. The bottom-left cell is isolated. With diagonal moves permitted, the bottom-left cell joins the upper-left group and the answer drops from three to two.

Scan the entire grid. An unseen land cell begins a new component. Mark it, then exhaust its reachable land neighbors before resuming the outer scan. Each land cell is enqueued at most once. The outer scan still inspects water and previously discovered cells. Both phases together cost O(rows × columns).

### 4.4 Backtracking explores decisions and restores state

Choose two distinct IDs from 1 through 4. Order within a selection is irrelevant. Generate values in increasing order.

```text
[]
├─ [1] ── [1,2]  [1,3]  [1,4]
├─ [2] ── [2,3]  [2,4]
└─ [3] ── [3,4]
```

After choosing 1, the recursive call starts at 2. Once [1,2] is emitted, remove 2 so the next branch begins with [1]. After all children of [1] finish, remove 1. A global used flag for 2 would incorrectly prevent [2,3].

If r more values are needed and the largest candidate is n, choosing x leaves n − x larger candidates. Feasibility requires n − x ≥ r − 1, or x ≤ n − r + 1. At the root of this example r = 2, so 4 cannot be a first choice. This pruning rule removes only branches that cannot be completed.

Copy the current path at a leaf. Saving the same mutable list repeatedly makes earlier results change during subsequent removals. Counting alone can avoid storing all paths, but generating every k-element selection must write k values per result.

## 5. Implementation

Save each complete listing under its public class name. Keep all files in one directory. Run these commands with a JDK 25 toolchain.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Traversals.java DirectedCycle.java
java Traversals
java DirectedCycle
```

### 5.1 Traversals.java — three DFS orders and one BFS

The input must be a genuine finite tree with no cycles or shared child nodes. Null represents an empty tree. The single DFS below shows exactly where each order observes the same node. Production code that needs only one order can omit the other output lists.

```java
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class Traversals {
    public record Node(int key, Node left, Node right) {
        public Node(int key) { this(key, null, null); }
    }

    public record Orders(List<Integer> pre, List<Integer> in, List<Integer> post) {}

    public static Orders depth(Node root) {
        var pre = new ArrayList<Integer>();
        var in = new ArrayList<Integer>();
        var post = new ArrayList<Integer>();
        visit(root, pre, in, post);
        return new Orders(List.copyOf(pre), List.copyOf(in), List.copyOf(post));
    }

    private static void visit(Node node, List<Integer> pre,
                              List<Integer> in, List<Integer> post) {
        if (node == null) return;
        pre.add(node.key());
        visit(node.left(), pre, in, post);
        in.add(node.key());
        visit(node.right(), pre, in, post);
        post.add(node.key());
    }

    public static List<Integer> level(Node root) {
        if (root == null) return List.of();
        var queue = new ArrayDeque<Node>();
        var result = new ArrayList<Integer>();
        queue.addLast(root);
        while (!queue.isEmpty()) {
            Node node = queue.removeFirst();
            result.add(node.key());
            if (node.left() != null) queue.addLast(node.left());
            if (node.right() != null) queue.addLast(node.right());
        }
        return List.copyOf(result);
    }

    public static void main(String[] args) {
        Node root = new Node(8, new Node(3, new Node(1), new Node(6)),
                               new Node(10, null, new Node(14)));
        Orders orders = depth(root);
        if (!orders.pre().equals(List.of(8, 3, 1, 6, 10, 14))
                || !orders.in().equals(List.of(1, 3, 6, 8, 10, 14))
                || !orders.post().equals(List.of(1, 6, 3, 14, 10, 8))
                || !level(root).equals(List.of(8, 3, 10, 1, 6, 14))
                || !level(null).isEmpty() || !depth(null).in().isEmpty()) {
            throw new AssertionError();
        }
        System.out.println("Traversals OK");
    }
}
```

Expected output is `Traversals OK`. At node 3, preorder records 3 immediately, inorder records it after 1 and postorder records it after both 1 and 6. BFS queues 3 and 10 before processing the next level. To return separate levels, snapshot queue.size() before processing a level and remove exactly that many nodes.

Each traversal takes Θ(n) time. DFS uses O(h) call frames and BFS uses O(w) queued references. Each implementation also builds and copies O(n) output elements. Avoid the recursive version on untrusted depths. The iterative BST solution in §10.1 shows how to carry state explicitly.

### 5.2 DirectedCycle.java — produce a release-blocking cycle witness

The input is a stable adjacency list indexed from 0 through V − 1. Each row lists outgoing destinations. Reject null rows and invalid endpoints, including those in disconnected components. Return an empty list for a DAG or a closed directed path such as [0,1,3,0]. A self-loop returns [v,v]. The search reports the first cycle it finds.

```java
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class DirectedCycle {
    private static final byte UNSEEN = 0, ACTIVE = 1, DONE = 2;

    private static final class Frame {
        final int vertex;
        int next;
        Frame(int vertex) { this.vertex = vertex; }
    }

    static void validate(int[][] graph) {
        Objects.requireNonNull(graph);
        for (int[] row : graph) {
            Objects.requireNonNull(row);
            for (int v : row) Objects.checkIndex(v, graph.length);
        }
    }

    public static List<Integer> find(int[][] graph) {
        validate(graph);
        byte[] state = new byte[graph.length];
        int[] parent = new int[graph.length];
        var stack = new ArrayDeque<Frame>();
        for (int root = 0; root < graph.length; root++) {
            if (state[root] != UNSEEN) continue;
            state[root] = ACTIVE;
            stack.push(new Frame(root));
            while (!stack.isEmpty()) {
                Frame frame = stack.element();
                int u = frame.vertex;
                if (frame.next == graph[u].length) {
                    state[u] = DONE;
                    stack.pop();
                    continue;
                }
                int v = graph[u][frame.next++];
                if (state[v] == UNSEEN) {
                    parent[v] = u;
                    state[v] = ACTIVE;
                    stack.push(new Frame(v));
                } else if (state[v] == ACTIVE) {
                    var path = new ArrayList<Integer>();
                    for (int x = u; x != v; x = parent[x]) path.add(x);
                    path.add(v);
                    Collections.reverse(path);
                    path.add(v);
                    return List.copyOf(path);
                }
            }
        }
        return List.of();
    }

    public static void main(String[] args) {
        int[][] graph = {{1, 2}, {3}, {3}, {0}};
        var cycle = find(graph);
        if (!cycle.equals(List.of(0, 1, 3, 0))
                || !find(new int[][]{{1, 2}, {3}, {3}, {}}).isEmpty()
                || !find(new int[][]{{}, {1}}).equals(List.of(1, 1))) {
            throw new AssertionError();
        }
        System.out.println(cycle);
    }
}
```

Expected output is `[0, 1, 3, 0]`. When frame 3 sees active vertex 0, the parent walk collects 3 and 1, then appends 0. Reversing yields the forward tree edges 0 → 1 → 3. Appending 0 records the actual edge that closed the cycle. This is a valid witness even if a shorter cycle exists elsewhere.

Every frame resumes at the next unexamined edge. Validation costs Θ(V + E), the DFS visits each vertex and edge at most once and reconstruction takes O(V) time. Auxiliary space is O(V) for frames, states and parents. Output space is O(c + 1) for a cycle with c edges. The input remains unchanged.

## 6. Alternatives and trade-offs

| Requirement | Approach | Main trade-off |
|---|---|---|
| Traverse a bounded-depth tree | Recursive DFS | Natural enter and return points, O(h) call stack |
| Traverse a deep chain | Explicit DFS frames | O(h) heap storage with controllable limits |
| Minimum edges in an unweighted graph | BFS with distance and parent arrays | O(V + E) time, O(V) state |
| Identify one directed cycle | Three-state DFS | Produces a witness, may stop before unrelated components |
| Generate a dependency order | Kahn with FIFO | O(V + E), order depends on the ready queue |
| Always choose the smallest ready ID | Kahn with a min-heap | O(E + V log(V + 1)) after initialization |
| Count static grid regions | BFS or DFS | Linear in grid size with fixed neighbor rules |
| Keep component counts as land is added | Disjoint-set union | Efficient merging, deleting a bridge can split a component |
| Emit complete selections | Backtracking | Output volume dominates for large result sets |
| Count unconstrained selections | Binomial coefficient | Avoids enumeration, may require BigInteger |

**Java 8 and 21.** ArrayDeque and the traversal algorithms also work on Java 8. A Java 8 port needs explicit types, ordinary immutable classes in place of records, manual index checks and defensive collection copies in place of List.of and List.copyOf. Replace `path.removeLast()` with `path.remove(path.size() - 1)` on Java 8. The library features used here are also available on Java 21. The verification record covers Java 25.

## 7. Production considerations

- **Validate structure and direction.** Convert a source field such as “task X requires task Y” to edge Y → X. Check referenced IDs, duplicate policy, tenant boundaries and graph size before scheduling. Reject a shared child or cycle when a downstream operation assumes a tree.
- **Bound depth and width independently.** A long chain stresses the call stack. A shallow tree can have a huge frontier. Cap vertices, edges, grid cells, queued work and emitted results. Use widened arithmetic when computing a grid size from dimensions.
- **Use a coherent snapshot.** Capture the vertex list, edges and task definitions under the same revision. Another writer changing an adjacency row while DFS is active can invalidate the saved neighbor position. An immutable outer list alone cannot freeze mutable inner arrays.
- **Distinguish planning from execution.** A topological plan describes legal precedence. A live executor releases dependents only after prerequisite success under the workflow's policy. Deduplicate completion notifications and define failure, retry and cancellation semantics.
- **Limit diagnostic output.** Track visited vertices, edges examined, maximum frontier, peak depth, blocked tasks, elapsed time and output counts. Log safe identifiers from a bounded cycle witness. Avoid dumping full customer graphs or using arbitrary vertex IDs as metric labels.
- **Control enumeration.** Estimate result cardinality before allocating lists. For large outputs, accept a visitor or stream results in bounded batches with cancellation. Return explicit truncation metadata when a limit interrupts enumeration.

## 8. Interview questions and answers

### 1. When does a tree traversal need a visited set?

A genuine rooted tree traversed only from parent to child has a unique path to every node. If input includes parent references, shared objects or arbitrary links, the assumption changes. For an undirected tree I can carry the parent. For an arbitrary graph I need state appropriate to the question.

### 2. Why is a locally ordered binary tree sometimes an invalid BST?

Each node must respect all ancestor decisions. A node in the right subtree of 10 must remain greater than 10 even after turning left under 15. Carrying an exclusive lower and upper bound preserves those decisions.

### 3. Can recursive DFS and iterative DFS produce different orders?

Yes. A stack reverses insertion order, so pushing left before right processes right first. For simple preorder I push right first. For postorder or cycle detection I preserve return state with a frame or explicit enter and exit events.

### 4. Why is BFS suitable for minimum hops?

FIFO expands vertices in distance layers. Every unweighted edge adds one hop, so an earlier undiscovered shorter route would require a predecessor in an already processed layer. I mark on enqueue and save a parent to reconstruct one shortest path.

### 5. Does a cross-edge to a visited vertex prove a directed cycle?

Only an edge to a currently active ancestor supplies that proof in the three-state DFS. An edge into a finished branch can be a shared dependency. The opening diamond is the smallest useful test for that mistake.

### 6. Is a topological order unique?

Only if every step has exactly one ready choice for a DAG. Two ready vertices can be taken in either order, producing distinct legal schedules. A min-heap makes a deterministic choice when several are available, but the graph can still admit other valid orders.

### 7. What happens if a dependency edge is repeated?

Counting it twice and decrementing it twice preserves correctness for the adjacency-list implementation. Counting twice but later traversing a deduplicated list can leave a false dependency. Establish one edge policy and use it consistently during ingestion and processing.

### 8. How do you traverse disconnected graphs?

Start a new search at each undiscovered vertex after the previous search finishes. This covers every vertex. In an undirected graph the search count gives connected components. In a directed graph it depends on edge direction and starting order, so it cannot generally count strongly connected components.

### 9. When should visited state be removed on return?

When it represents a restriction on the current candidate path. A vertex used by one route may be legal on another route. For ordinary reachability I keep it marked globally because re-expanding the same state cannot discover additional reachable vertices.

### 10. Why does pruning preserve completeness?

I need a reason that every removed branch lacks a valid completion. In combinations, fewer remaining candidates than open positions proves impossibility. A heuristic that merely ranks a branch as unlikely can guide search order but cannot safely discard it from an exhaustive answer.

## 9. Production scenarios

### 1. A deployment stalls with hundreds of blocked services. Are they all cyclic?

No. Inspect the remaining prerequisite counts and run cycle detection on the same graph revision. Report one closed path for remediation and identify downstream dependents separately. If operations needs every cyclic group, compute strongly connected components. Rebuild the plan after correcting dependencies.

### 2. A worker finishes twice after a retry. How do you prevent early release?

Record a unique completion for each workflow revision and prerequisite. Apply the transition and successor updates atomically or make each successor consume a completion idempotently. Only the first successful transition decrements outstanding dependencies. Reconcile stuck work against durable completion history after a crash.

### 3. A geographic report suddenly counts more islands. What would you check?

Confirm four versus eight neighbors, missing-data handling and grid boundaries. If the grid was partitioned, inspect labels along tile borders. Independent tile counts double-count regions crossing those borders. Merge corresponding boundary labels before computing a global total and compare against a small whole-grid reference.

### 4. A team-selection endpoint runs out of memory for 30 candidates and 15 positions. What changes?

There are 155,117,520 possible selections before any eligibility constraints. Even a fast search cannot make returning all of them cheap. Clarify whether the caller needs a count, one feasible selection or a bounded page. For full export, use an offline job with cancellation, durable progress and bounded batches. A count-only request can use exact combinatorial arithmetic.

## 10. Solved problems

Each solution includes executable checks. The harness at the end tests additional bounded inputs. Keep Traversals.java and DirectedCycle.java from §5 in the same directory.

### 10.1 StrictBst.java — validate every ancestor constraint

**Problem.** Decide whether a finite binary tree with int keys is a strict BST. Accept an empty tree and both extreme int values. Reject duplicates anywhere. Assume the structure is a genuine tree. Use Traversals.Node from §5.1.

A direct approach rescans each left subtree for its maximum and each right subtree for its minimum, recursively validating both. On a chain this can take Θ(n²) time. Propagate bounds once per node instead. Use long bounds so Integer.MIN_VALUE and Integer.MAX_VALUE remain legal keys.

```java
import java.util.ArrayDeque;

public class StrictBst {
    private record Frame(Traversals.Node node, long low, long high) {}

    public static boolean valid(Traversals.Node root) {
        if (root == null) return true;
        var pending = new ArrayDeque<Frame>();
        pending.push(new Frame(root, Long.MIN_VALUE, Long.MAX_VALUE));
        while (!pending.isEmpty()) {
            Frame f = pending.pop();
            var node = f.node();
            int key = node.key();
            if (key <= f.low() || key >= f.high()) return false;
            if (node.right() != null) {
                pending.push(new Frame(node.right(), key, f.high()));
            }
            if (node.left() != null) {
                pending.push(new Frame(node.left(), f.low(), key));
            }
        }
        return true;
    }

    public static void main(String[] args) {
        var bad = new Traversals.Node(10, new Traversals.Node(5),
                new Traversals.Node(15, new Traversals.Node(6), new Traversals.Node(20)));
        var extremes = new Traversals.Node(0, new Traversals.Node(Integer.MIN_VALUE),
                                             new Traversals.Node(Integer.MAX_VALUE));
        var duplicate = new Traversals.Node(2, null, new Traversals.Node(2));
        if (!valid(null) || valid(bad) || !valid(extremes) || valid(duplicate)) {
            throw new AssertionError();
        }
        System.out.println("StrictBst OK");
    }
}
```

**Walkthrough.** At 10, the right child receives (10,Long.MAX_VALUE). At 15, the left child inherits 10 as its lower bound and receives 15 as its upper bound. The key 6 fails. A valid left child must satisfy the ancestor bounds and the tighter upper bound imposed by its parent. The symmetric argument holds on the right. Induction down each path establishes the global invariant.

Worst-case Θ(n) time, O(h) auxiliary stack space and O(1) output. No arithmetic on a key is needed. If the keys themselves are long, use explicit bound-presence flags or optional bounds so the outer endpoints remain representable.

### 10.2 Deployment.java — return a complete order or a cycle

**Problem.** A directed edge u → v means u must finish before v. Return a complete legal order if possible. Otherwise return a closed cycle witness and no partial plan. An empty graph has a valid empty order. Independent tasks may appear in any legal order.

Repeatedly scanning all unfinished vertices for an eligible task can take quadratic work even on a chain. Maintain incoming counts and update only dependents of the newly removed task. Use DirectedCycle from §5.2 for validation and diagnostics.

```java
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class Deployment {
    public record Plan(List<Integer> order, List<Integer> cycle) {
        public boolean possible() { return cycle.isEmpty(); }
    }

    public static Plan plan(int[][] graph) {
        DirectedCycle.validate(graph);
        int n = graph.length;
        long[] remaining = new long[n];
        for (int[] row : graph) {
            for (int v : row) remaining[v]++;
        }
        var ready = new ArrayDeque<Integer>();
        for (int v = 0; v < n; v++) {
            if (remaining[v] == 0) ready.addLast(v);
        }
        var order = new ArrayList<Integer>();
        while (!ready.isEmpty()) {
            int u = ready.removeFirst();
            order.add(u);
            for (int v : graph[u]) {
                if (--remaining[v] == 0) ready.addLast(v);
            }
        }
        if (order.size() < n) return new Plan(List.of(), DirectedCycle.find(graph));
        return new Plan(List.copyOf(order), List.of());
    }

    public static void main(String[] args) {
        var ok = plan(new int[][]{{1, 2}, {3}, {3}, {}});
        var blocked = plan(new int[][]{{1}, {0, 2}, {}, {}});
        if (!ok.possible() || !ok.order().equals(List.of(0, 1, 2, 3))
                || blocked.possible() || !blocked.order().isEmpty()
                || !blocked.cycle().equals(List.of(0, 1, 0))
                || !plan(new int[][]{{1, 1}, {}}).order().equals(List.of(0, 1))
                || !plan(new int[0][]).possible()) throw new AssertionError();
        System.out.println("Deployment OK");
    }
}
```

**Walkthrough.** In the blocked graph, vertex 3 is independent and can leave the queue. The remaining counts for 0, 1 and 2 never reach zero. Returning [3] as a successful deployment would violate the complete-order contract. The second traversal finds [0,1,0], leaving downstream vertex 2 out of the witness.

Every edge contributes one increment and one decrement if its source is processed. Each vertex reaches zero at most once. The proof in §4.2 shows that a stalled queue implies a cycle. The optional second traversal preserves O(V + E) total time, with O(V) auxiliary and O(V) worst-case output space. Long counters accommodate many incoming entries across multiple rows.

### 10.3 Islands.java — count connected land regions without mutating the grid

**Problem.** Given rectangular strings containing only 0 and 1, count components of land using vertical and horizontal movement. Accept an empty grid or zero-width rows. Reject a ragged grid, null rows or unknown cells. Preserve the input. Return a long count.

Starting a fresh search at every land cell can repeatedly scan the same component. Share a discovered matrix across the complete scan. The queue holds coordinates so the implementation never needs to flatten a potentially large product into an int index.

```java
import java.util.ArrayDeque;
import java.util.Objects;

public class Islands {
    private record Cell(int row, int col) {}
    private static final int[] STEP = {-1, 0, 1, 0, -1};

    public static long count(String[] grid) {
        Objects.requireNonNull(grid);
        if (grid.length == 0) return 0;
        int cols = Objects.requireNonNull(grid[0]).length();
        for (String row : grid) {
            if (Objects.requireNonNull(row).length() != cols) {
                throw new IllegalArgumentException("ragged grid");
            }
            for (int c = 0; c < cols; c++) {
                char value = row.charAt(c);
                if (value != '0' && value != '1') throw new IllegalArgumentException("cell");
            }
        }
        if (cols == 0) return 0;
        boolean[][] seen = new boolean[grid.length][cols];
        var queue = new ArrayDeque<Cell>();
        long components = 0;
        for (int r = 0; r < grid.length; r++) {
            for (int c = 0; c < cols; c++) {
                if (grid[r].charAt(c) == '0' || seen[r][c]) continue;
                components++;
                seen[r][c] = true;
                queue.addLast(new Cell(r, c));
                while (!queue.isEmpty()) {
                    Cell cell = queue.removeFirst();
                    for (int i = 0; i < 4; i++) {
                        int nr = cell.row() + STEP[i];
                        int nc = cell.col() + STEP[i + 1];
                        if (nr < 0 || nr >= grid.length || nc < 0 || nc >= cols) continue;
                        if (seen[nr][nc] || grid[nr].charAt(nc) == '0') continue;
                        seen[nr][nc] = true;
                        queue.addLast(new Cell(nr, nc));
                    }
                }
            }
        }
        return components;
    }

    public static void main(String[] args) {
        if (count(new String[]{"1100", "0101", "1001"}) != 3
                || count(new String[]{"10", "01"}) != 2
                || count(new String[]{"111", "101", "111"}) != 1
                || count(new String[]{"", ""}) != 0 || count(new String[0]) != 0) {
            throw new AssertionError();
        }
        System.out.println("Islands OK");
    }
}
```

The adjacent pairs of STEP generate up, right, down and left. In the diagonal example the two land cells do not share an edge. Each starts a separate search. A BFS can only reach land connected to its seed. Conversely, along any land path, each discovered predecessor eventually examines its successor. This proves that the search marks the entire component and nothing outside it.

For R rows and C columns, time is O(R + RC) including validation of empty rows. For nonempty dimensions the matrix and frontier use O(RC) auxiliary space. Output is a scalar. On a mutable private grid you could mark visited land as water to omit the matrix, but the frontier still needs storage.

### 10.4 Teams.java — enumerate k-element combinations

**Problem.** Return every choice of k distinct IDs from 1 through n in lexicographic order. Each ID can appear at most once per result. Choosing zero gives one empty selection. Choosing more than n gives no results. Reject negative arguments. Assume the search depth and materialized results fit available resources.

Enumerating every subset and filtering by size examines 2ⁿ subsets. Instead, choose exactly k values in increasing order and stop a branch when too few candidates remain.

```java
import java.util.ArrayList;
import java.util.List;

public class Teams {
    public static List<List<Integer>> choose(int n, int k) {
        if (n < 0 || k < 0) throw new IllegalArgumentException("negative size");
        if (k > n) return List.of();
        var result = new ArrayList<List<Integer>>();
        search(n, 1L, k, new ArrayList<>(), result);
        return List.copyOf(result);
    }

    private static void search(int n, long start, int needed,
                               ArrayList<Integer> path, List<List<Integer>> result) {
        if (needed == 0) {
            result.add(List.copyOf(path));
            return;
        }
        long last = (long) n - needed + 1;
        for (long value = start; value <= last; value++) {
            path.add((int) value);
            search(n, value + 1, needed - 1, path, result);
            path.removeLast();
        }
    }

    public static void main(String[] args) {
        var pairs = choose(4, 2);
        if (!pairs.equals(List.of(List.of(1, 2), List.of(1, 3), List.of(1, 4),
                                  List.of(2, 3), List.of(2, 4), List.of(3, 4)))
                || !choose(0, 0).equals(List.of(List.of()))
                || !choose(2, 3).isEmpty()
                || !choose(3, 3).equals(List.of(List.of(1, 2, 3)))) {
            throw new AssertionError();
        }
        System.out.println(pairs);
    }
}
```

**Walkthrough.** After [1,4] is copied, the child removes 4 and returns with [1]. The caller removes 1. Its next sibling starts at [2] and chooses only 3 or 4. The result [2,1] is impossible because every child starts strictly above its parent's choice.

Every valid combination has one increasing representation. Its next value always satisfies the feasibility bound in §4.4. The traversal therefore reaches it once, and ascending choices yield lexicographic order. The long loop variable lets the cursor advance beyond Integer.MAX_VALUE without wrapping. Every selected value fits int.

For 0 ≤ k ≤ n let B = C(n,k). Every explored prefix extends to at least one leaf, so there are at most 1 + kB visited prefixes. Copying and returning the results takes Θ(1 + kB) time and output space including the k = 0 case. The live path and recursion use O(k + 1) auxiliary space, plus O(B) temporary outer references during the final defensive copy. For k near n the output count can be small while recursion depth is large. Use an iterative successor algorithm if depth is unbounded.

### SearchCheck.java — verify results without assuming one correct traversal order

The harness checks four independent properties.

- Generate binary trees of zero through four nodes over keys 0 through 3. Compare propagated bounds with strict increase in the inorder sequence.
- Enumerate all three-vertex directed graphs including possible self-loops, then four-vertex directed graphs without self-loops. Compute positive-length reachability by transitive closure. A reachable diagonal proves a cycle. For a DAG, verify every edge against the returned positions. For a cycle, check every consecutive edge and the closing vertex.
- Enumerate every 3 × 4 binary grid. Count components independently by joining labels of adjacent land cells and counting remaining distinct labels.
- For n from 0 through 10 and k from 0 through n + 1, enumerate bit masks with exactly k set bits. Compare the complete ordered result, including the empty selection.

```java
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

public class SearchCheck {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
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

    static List<Traversals.Node> trees(int size) {
        var result = new ArrayList<Traversals.Node>();
        if (size == 0) {
            result.add(null);
            return result;
        }
        for (int left = 0; left < size; left++) {
            var leftTrees = trees(left);
            var rightTrees = trees(size - 1 - left);
            for (var a : leftTrees) {
                for (var b : rightTrees) {
                    for (int key = 0; key < 4; key++) {
                        result.add(new Traversals.Node(key, a, b));
                    }
                }
            }
        }
        return result;
    }

    static int checkTrees() {
        int cases = 0;
        for (int n = 0; n <= 4; n++) {
            for (var root : trees(n)) {
                var keys = Traversals.depth(root).in();
                boolean increasing = true;
                for (int i = 1; i < keys.size(); i++) {
                    if (keys.get(i - 1) >= keys.get(i)) increasing = false;
                }
                check(StrictBst.valid(root) == increasing, "tree " + root);
                cases++;
            }
        }
        return cases;
    }

    static void witness(int[][] graph, List<Integer> path) {
        int last = path.size() - 1;
        check(last >= 1 && path.get(0).equals(path.get(last)), "closure " + path);
        var seen = new HashSet<Integer>();
        for (int i = 0; i < last; i++) {
            int u = path.get(i), v = path.get(i + 1);
            check(seen.add(u), "repeated interior " + path);
            boolean edge = false;
            for (int to : graph[u]) if (to == v) edge = true;
            check(edge, "missing edge " + path);
        }
    }

    static int graphs(int n, boolean loops) {
        int limit = 1 << (loops ? n * n : n * (n - 1));
        for (int mask = 0; mask < limit; mask++) {
            int[][] graph = new int[n][];
            boolean[][] reach = new boolean[n][n];
            int bit = 0;
            for (int u = 0; u < n; u++) {
                int[] row = new int[n];
                int size = 0;
                for (int v = 0; v < n; v++) {
                    if (!loops && u == v) continue;
                    if ((mask & (1 << bit)) != 0) {
                        row[size++] = v;
                        reach[u][v] = true;
                    }
                    bit++;
                }
                graph[u] = Arrays.copyOf(row, size);
            }
            for (int via = 0; via < n; via++) {
                for (int u = 0; u < n; u++) {
                    for (int v = 0; v < n; v++) {
                        reach[u][v] |= reach[u][via] && reach[via][v];
                    }
                }
            }
            boolean cyclic = false;
            for (int i = 0; i < n; i++) cyclic |= reach[i][i];
            var plan = Deployment.plan(graph);
            var cycle = DirectedCycle.find(graph);
            String label = "n=" + n + " mask=" + mask;
            check(plan.possible() == !cyclic && cycle.isEmpty() == !cyclic, label);
            if (cyclic) {
                check(plan.order().isEmpty(), label);
                witness(graph, cycle);
                witness(graph, plan.cycle());
            } else {
                check(plan.order().size() == n, label);
                int[] position = new int[n];
                Arrays.fill(position, -1);
                for (int i = 0; i < n; i++) {
                    int v = plan.order().get(i);
                    check(position[v] == -1, label);
                    position[v] = i;
                }
                for (int u = 0; u < n; u++) {
                    for (int v : graph[u]) check(position[u] < position[v], label);
                }
            }
        }
        return limit;
    }

    static void join(int[] labels, int a, int b) {
        int from = labels[a], to = labels[b];
        if (from == 0 || to == 0 || from == to) return;
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] == from) labels[i] = to;
        }
    }

    static int grids() {
        int limit = 1 << 12;
        for (int mask = 0; mask < limit; mask++) {
            String[] grid = new String[3];
            int[] labels = new int[12];
            for (int r = 0; r < 3; r++) {
                var row = new StringBuilder();
                for (int c = 0; c < 4; c++) {
                    int i = r * 4 + c;
                    boolean land = (mask & (1 << i)) != 0;
                    row.append(land ? '1' : '0');
                    if (land) labels[i] = i + 1;
                }
                grid[r] = row.toString();
            }
            for (int i = 0; i < 12; i++) {
                if (i % 4 != 0) join(labels, i, i - 1);
                if (i >= 4) join(labels, i, i - 4);
            }
            long expected = Arrays.stream(labels).filter(x -> x != 0).distinct().count();
            String[] copy = grid.clone();
            check(Islands.count(grid) == expected && Arrays.equals(grid, copy), "grid " + mask);
        }
        return limit;
    }

    static int teams() {
        int cases = 0;
        for (int n = 0; n <= 10; n++) {
            for (int k = 0; k <= n + 1; k++) {
                var expected = new ArrayList<List<Integer>>();
                for (int mask = 0; mask < (1 << n); mask++) {
                    if (Integer.bitCount(mask) != k) continue;
                    var team = new ArrayList<Integer>();
                    for (int i = 0; i < n; i++) {
                        if ((mask & (1 << i)) != 0) team.add(i + 1);
                    }
                    expected.add(team);
                }
                expected.sort((a, b) -> {
                    for (int i = 0; i < a.size(); i++) {
                        int cmp = Integer.compare(a.get(i), b.get(i));
                        if (cmp != 0) return cmp;
                    }
                    return 0;
                });
                check(Teams.choose(n, k).equals(expected), "n=" + n + " k=" + k);
                cases++;
            }
        }
        return cases;
    }

    public static void main(String[] args) {
        rejects(NullPointerException.class, () -> DirectedCycle.find(null));
        rejects(NullPointerException.class, () -> Deployment.plan(new int[][]{{}, null}));
        rejects(IndexOutOfBoundsException.class, () -> DirectedCycle.find(new int[][]{{0}, {2}}));
        rejects(IllegalArgumentException.class, () -> Islands.count(new String[]{"1", "11"}));
        rejects(IllegalArgumentException.class, () -> Islands.count(new String[]{"1x"}));
        rejects(NullPointerException.class, () -> Islands.count(new String[]{null}));
        rejects(IllegalArgumentException.class, () -> Teams.choose(-1, 0));
        rejects(IllegalArgumentException.class, () -> Teams.choose(3, -1));
        System.out.println(checkTrees() + " trees, " + (graphs(3, true) + graphs(4, false))
                + " graphs, " + grids() + " grids, " + teams() + " selection cases OK");
    }
}
```

Compile and run the seven files together.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Traversals.java DirectedCycle.java StrictBst.java Deployment.java Islands.java Teams.java SearchCheck.java
java Traversals
java DirectedCycle
java StrictBst
java Deployment
java Islands
java Teams
java SearchCheck
```

Expected output

```text
Traversals OK
[0, 1, 3, 0]
StrictBst OK
Deployment OK
Islands OK
[[1, 2], [1, 3], [1, 4], [2, 3], [2, 4], [3, 4]]
3941 trees, 4608 graphs, 4096 grids, 77 selection cases OK
```

These enumerations are exhaustive within the stated bounds. They do not measure practical stack limits, memory pressure on large graphs or throughput under concurrent deployment activity.

## 11. Quick revision

| Prompt | Invariant to explain | Counterexample to test |
|---|---|---|
| Traverse a tree | Preorder on entry, inorder between children, postorder on return | Root with one right child |
| Validate a BST | Each node satisfies every ancestor's exclusive bounds | 6 inside the right subtree of 10 |
| Verify a directed cycle | An edge reaches an active ancestor | A diamond with a shared finished vertex |
| Schedule prerequisites | Remaining counts equal unfinished incoming edges | A cycle with an innocent downstream task |
| Count islands | Each marked land cell belongs to exactly one component | Diagonal land cells |
| Generate combinations | Path strictly increases, siblings start with a restored prefix | k = 0, k = n and k > n |

**Opening question.** “Can nodes be shared or revisited, which direction do edges point, and do you need one answer, a count or every answer?”

**Correctness argument.** “I can explain exactly what a mark proves. Reachability is permanent for this traversal. An active DFS mark lasts until return. Each backtracking choice is undone before the next branch.”

**Cost argument.** “I count vertices and adjacency entries for a graph, height and width for a tree, and output size for enumeration. A small input can still produce a very large answer.”

## 12. References

- [Java 25 ArrayDeque](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/ArrayDeque.html) documents stack and queue operations, null restrictions and complexity. [List](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/List.html) covers defensive copies and removeLast. [Objects](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Objects.html) documents null and index checks.
- [Java 25 PriorityQueue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/PriorityQueue.html) describes head selection and the costs of implementing a smallest-ready-first policy.
- [Topological sorting](https://cp-algorithms.com/graph/topological-sort.html) describes the DFS finishing-order alternative. [Directed cycle detection](https://cp-algorithms.com/graph/finding-cycle.html) covers three-state traversal and parent-based reconstruction. [Generating K-combinations](https://cp-algorithms.com/combinatorics/generating_combinations.html) gives an iterative lexicographic alternative.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C04 — Sorting, search, heaps and intervals](C04-sorting-search-heaps-and-intervals.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C05 generated.** Next is **C06 — Dynamic programming and greedy** (P0). Use `NEXT` to generate C06 or `READ AND NEXT` to confirm C05 as read and generate C06.

**Verification.** All seven listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All seven ran successfully, including the bounded reference checks. The examples use stable single-threaded inputs. No live deployment was performed.
