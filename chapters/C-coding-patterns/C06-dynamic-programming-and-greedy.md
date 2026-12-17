# C06 — Dynamic programming and greedy

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · C04 covers sorting, binary search and intervals. C05 develops backtracking and dependency order. This chapter derives the necessary recurrences and proofs from first principles.
- **Environment** · JDK 25, UTF-8 source files, standard library only. Six examples and a verification harness share one directory. Two examples reuse types or validation helpers from earlier listings.
- **Goals** · Define a sufficient state, derive a recurrence and base cases, choose an evaluation order, reconstruct an optimal answer and prove or disprove a proposed greedy rule.

[Foundations](#3-fundamentals) · [Table traces](#4-internal-mechanics) · [Scheduling example](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

One maintenance worker can handle one job at a time. Each job requires its entire half-open interval [start,end). A job ending at time 3 is compatible with another starting at 3.

| Job | Interval | Benefit |
|---|---|---:|
| A | [1,3) | 4 |
| B | [3,5) | 4 |
| C | [1,5) | 11 |
| D | [5,7) | 3 |

**Maximize completed jobs.** Choose A, B and D. Taking the earliest finishing available job leaves as much time as possible for later jobs. An exchange proof in §10.4 shows why this rule works.

**Maximize total benefit.** The same three jobs yield 11. Choosing C and D yields 14. Replacing C with an earlier finish frees time but sacrifices benefit. A decision that was safe for one objective has failed for another.

A **greedy algorithm** commits to a local choice and needs a proof that some optimal solution contains that choice. **Dynamic programming (DP)** defines subproblems, evaluates each required state once and combines their answers. It earns its cost when different histories lead to the same remaining problem.

The central interview skill is identifying what can be forgotten. In scheduling, a compatible prefix can be summarized by its best value. In coin counting, the set of denominations still available matters. In 0/1 knapsack, remaining capacity alone cannot tell you which items have already been used.

## 3. Fundamentals

### 3.1 Derive the state before writing a table

A state is a precise description of a subproblem. Two histories may share an answer if they have the same legal continuations and the same rule for evaluating those continuations. Past rewards can be omitted when they simply add to the same future optimum. If past actions unlock a discount or change eligibility, that fact must be represented.

Use five questions in order.

1. **What is the output?** A feasibility flag, a minimum, a maximum, a count or an actual selection?
2. **What information determines the remaining choices?** Name the parameters and give each a unit.
3. **What can the final decision be?** Split the answer into exhaustive cases. For counting, ensure cases are disjoint or account for overlap.
4. **Which states are known immediately?** Separate an empty valid solution from an impossible state.
5. **Which direction makes dependencies available?** Identify a quantity that strictly decreases in recursion or a valid order for filling a table.

| Problem | State meaning | Empty or base case | Combination rule |
|---|---|---|---|
| Minimum coins | Fewest coins totaling exactly a | 0 coins for amount 0 | Minimum over reachable predecessors plus one |
| Coin combinations | Ways to make a with the first i denominations | One way to make 0, even with no denominations | Add disjoint include and exclude counts |
| 0/1 knapsack | Best benefit using first i items with weight at most c | Zero with no items | Maximum of skipping and taking |
| Weighted scheduling | Best benefit among first i jobs sorted by finish | Zero for no jobs | Maximum of skipping and taking with a compatible prefix |

**Optimal substructure** means the relevant parts of an optimal solution can themselves be chosen optimally for the specified subproblems. **Overlapping subproblems** means separate branches reuse those states. An algorithm can have the first property without substantial overlap. Ordinary merge sort splits into distinct index ranges, so caching every sorted range usually buys little.

### 3.2 From a recursion tree to a dependency graph

Count ways to climb n steps using moves of size one or two. Order matters. The last move comes from n − 1 or n − 2. These two cases cannot describe the same route because the last moves differ.

```text
ways(5)
├─ ways(4)
│  ├─ ways(3)
│  │  ├─ ways(2)
│  │  └─ ways(1)
│  └─ ways(2)     already needed above
└─ ways(3)        already needed above
```

There are only six distinct states from 0 through 5. The empty route reaches 0 in one way. One step has one route. Each later answer is the sum of the previous two, producing 1, 1, 2, 3, 5, 8.

- **Naive recursion** expands repeated states again. The call count grows exponentially for this recurrence.
- **Memoization** starts at the requested state, checks a cache, computes missing dependencies and saves each answer. Recursive calls must use the cached helper too.
- **Tabulation** starts at known answers and visits states in dependency order.
- **Rolling storage** keeps only previous entries that a future transition can still read. It can complicate reconstruction.

A recurrence such as `f(a) = 1 + f(a - coin)` progresses only if the coin is positive. A zero denomination can cause self-dependency. An unlimited negative denomination can move away from the target. A memo table alone does not solve a cyclic recurrence. The exercises reject such inputs.

### 3.3 Different objectives require different initial values

| State | Correct starting value | Common bug |
|---|---|---|
| Minimum coins, amount zero | 0 | Treating the empty choice as impossible |
| Minimum coins, positive unvisited amount | Unreachable sentinel | A default int zero wins every minimum |
| Combination count, amount zero | 1 | Starting at zero makes every subsequent count zero |
| Maximum value under a capacity | 0 when skipping all items is allowed | Accidentally requiring a full bag |
| Maximum value at exactly a weight | Reachable only at weight zero initially | Allowing a nonexistent partial fill to contribute value |

A cached result of zero can be meaningful. A sentinel used for “uncomputed” must not collide with that result. For an optimization that allows impossible subproblems, distinguish uncomputed, computed-but-impossible and computed-with-a-value. Before adding to a numeric sentinel, check reachability. Adding one to Integer.MAX_VALUE wraps to a negative number.

### 3.4 Count work by states and transitions

For a table with S states and at most b constant-cost choices per state, a typical upper bound is O(Sb). A tighter analysis sums the actual transition counts. Include table initialization, recursion frames, sorting, copying answers and arithmetic costs.

An amount-indexed algorithm taking O(mA) time for m coin types and amount A is **pseudo-polynomial**. The amount is represented in roughly log₂(A + 1) bits. Adding one binary digit can almost double the table. For A = 100,000,000, a single int array of length A + 1 needs about 381 MiB of element storage before array overhead. The minimum-coin reconstruction below uses two such arrays.

Counts can grow much faster than the index. BigInteger provides exact integer arithmetic within available resources. An array of A + 1 references does not bound the payload to A + 1 machine words. Addition cost and retained magnitude depend on the number of bits in each count.

### 3.5 What makes a greedy proof convincing?

A useful proof has three parts. Start from an optimal solution, show how to exchange one of its choices for the proposed greedy choice without making the answer worse, then show that the remaining problem has the same structure. Induction applies the argument to the rest.

A few successful examples cannot prove the exchange. A single legal counterexample disproves a universal rule.

| Proposed rule | Counterexample | Better answer |
|---|---|---|
| Always take the largest affordable coin | Denominations 1, 3, 4 and amount 6 give 4 + 1 + 1 | 3 + 3 uses two coins |
| Always take the highest benefit job | [0,4) worth 9 conflicts with [0,2) and [2,4) worth 5 each | Two smaller jobs yield 10 |
| Always take the highest value per unit weight | Capacity 50 with (weight,value) pairs (10,60), (20,100), (30,120) | Taking 20 and 30 yields 220 versus 160 |
| Always choose the shortest interval | [2,4) blocks both [0,3) and [3,6) | The two longer intervals fit together |

Value density works for the fractional knapsack model with divisible positive-weight goods and proportional values. A small quantity of lower-density material can be exchanged for equal weight of higher-density material. An indivisible item can make that exchange impossible.

## 4. Internal mechanics

### 4.1 Minimum coins and reconstruction

Let best[a] be the fewest coins needed to form a exactly, with unlimited copies of each allowed positive denomination. Start with best[0] = 0. For every coin c ≤ a whose predecessor is reachable, consider best[a − c] + 1. Keep the minimum and save the chosen coin.

For coins 1, 3 and 4, process coins in ascending order here and replace the saved choice only on strict improvement.

| Amount | Via 1 | Via 3 | Via 4 | Minimum | Saved coin |
|---:|---:|---:|---:|---:|---:|
| 0 | — | — | — | 0 | — |
| 1 | 1 | — | — | 1 | 1 |
| 2 | 2 | — | — | 2 | 1 |
| 3 | 3 | 1 | — | 1 | 3 |
| 4 | 2 | 2 | 1 | 1 | 4 |
| 5 | 2 | 3 | 2 | 2 | 1 |
| 6 | 3 | 2 | 3 | 2 | 3 |

At amount 6, subtract 3 to reach 3 and then subtract 3 again to reach 0. The path is a witness that the reported minimum is achievable. A proof of optimality also needs to show that every possible final coin was considered.

### 4.2 Counting combinations versus ordered sequences

For coins 1 and 2 and amount 3, the combinations are {1,1,1} and {1,2}. Ordered sequences distinguish [1,2] and [2,1], producing three answers in total.

Let ways[i,a] count combinations using only the first i coin types. For the current coin c, a combination contains either zero copies of c or at least one. Removing one copy in the second case leaves a combination still allowed to use c.

```text
ways[i,a] = ways[i−1,a] + ways[i,a−c]    when a ≥ c
ways[i,a] = ways[i−1,a]                  otherwise
```

A single array can represent successive rows. Loop over denominations outside and amounts upward inside.

| After processing | Amount 0 | 1 | 2 | 3 |
|---|---:|---:|---:|---:|
| No types | 1 | 0 | 0 | 0 |
| Coin 1 | 1 | 1 | 1 | 1 |
| Coin 2 | 1 | 1 | 2 | 2 |

At amount 3 during the coin-2 pass, the existing value counts combinations without 2. Adding the current row's value at amount 1 includes those containing a 2. If amounts are outermost and each possible last coin is tried inside, [1,2] and [2,1] follow different last-coin branches. That recurrence counts ordered sequences.

### 4.3 Why 0/1 knapsack scans backward

Let D[i,c] be the maximum value attainable using the first i items with total weight at most c. Item i has weight w and value v.

```text
Skip it       D[i−1,c]
Take it       v + D[i−1,c−w]        when w ≤ c
Answer        maximum of the legal choices
```

Both alternatives read the previous item row. Try one item of weight 2 and value 3 at capacity 4.

| Update direction | c = 0 | 1 | 2 | 3 | 4 |
|---|---:|---:|---:|---:|---:|
| Before the item | 0 | 0 | 0 | 0 | 0 |
| Descending, correct for 0/1 | 0 | 0 | 3 | 3 | 3 |
| Ascending, allows reuse | 0 | 0 | 3 | 3 | 6 |

Descending capacity visits 4 while dp[2] still holds the old value zero. Ascending capacity updates dp[2] first and then reads the newly written 3 at capacity 4. The algorithm has used the single item twice. The direction of the scan determines which logical row is visible after compression.

### 4.4 Weighted scheduling connects binary search and DP

Sort jobs by ascending end, breaking ties by ascending start and ID. Number the sorted jobs from 1 through n. Let p(i) be the number of earlier jobs whose end is ≤ job i's start. Since finish times are sorted, those compatible jobs form a prefix. An upper-bound search over the earlier end times gives its length.

```text
best[0] = 0
best[i] = max(best[i−1], benefit[i] + best[p(i)])
```

For the opening example the sorted order is A, C, B, D. C and B finish together, and C starts earlier.

| i | Job | p(i) | Skip | Take | best[i] |
|---:|---|---:|---:|---:|---:|
| 1 | A | 0 | 0 | 4 | 4 |
| 2 | C | 0 | 4 | 11 | 11 |
| 3 | B | 1 | 11 | 4 + 4 | 11 |
| 4 | D | 3 | 11 | 3 + 11 | 14 |

To recover the jobs, start at i = 4. Take D and jump to 3. Skip B and move to 2. Take C and jump to 0. Reverse the collected jobs to obtain [C,D]. Recording only the final value would lose these decisions.

## 5. Implementation

Save the complete listings under their public class names in one directory. Use a JDK 25 terminal.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Steps.java Maintenance.java
java Steps
java Maintenance
```

### 5.1 Steps.java — evaluate one recurrence three ways

The API returns a signed long. With the base cases in §3.2, 91 steps fit but 92 overflow. Reject values outside the supported domain before allocating a table or entering recursion. Math.addExact makes an unexpected arithmetic overflow visible.

```java
public class Steps {
    private static void validate(int n) {
        if (n < 0 || n > 91) throw new IllegalArgumentException("steps outside 0..91");
    }

    public static long memoized(int n) {
        validate(n);
        return solve(n, new long[n + 1]);
    }

    private static long solve(int n, long[] memo) {
        if (n <= 1) return 1;
        if (memo[n] == 0) {
            memo[n] = Math.addExact(solve(n - 1, memo), solve(n - 2, memo));
        }
        return memo[n];
    }

    public static long table(int n) {
        validate(n);
        long[] ways = new long[n + 1];
        ways[0] = 1;
        for (int i = 1; i <= n; i++) {
            ways[i] = Math.addExact(ways[i - 1], i >= 2 ? ways[i - 2] : 0);
        }
        return ways[n];
    }

    public static long rolling(int n) {
        validate(n);
        long previous = 1, current = 1;
        for (int i = 2; i <= n; i++) {
            long next = Math.addExact(previous, current);
            previous = current;
            current = next;
        }
        return current;
    }

    public static void main(String[] args) {
        for (int n = 0; n <= 91; n++) {
            if (memoized(n) != table(n) || table(n) != rolling(n)) {
                throw new AssertionError("n=" + n);
            }
        }
        if (rolling(5) != 8 || rolling(91) != 7540113804746346429L) {
            throw new AssertionError();
        }
        System.out.println("Steps OK");
    }
}
```

Expected output is `Steps OK`. Zero is a safe uncomputed marker here because every supported step count has a positive answer. The recursive helper computes only the first miss for each non-base state. The iterative table computes every state in order. Both use O(n) storage and the recursive version also has O(n) call depth. Rolling evaluation uses O(1) storage. All three perform O(n) fixed-width additions.

### 5.2 Maintenance.java — select a maximum-benefit schedule

A planning service receives a stable batch of nonempty reservations. Start and end are integral ticks on the same timeline. Benefits are nonnegative int values. Each job is optional. A job ID labels a row and serves as a tie-breaker. The planner does not deduplicate retries. Resolve duplicate business events before calling it if that is required.

Return the maximum total and an immutable list of selected jobs in execution order. On equal total benefit, skip the current job. This deterministic tie rule makes no additional promise about the number of jobs.

```java
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public class Maintenance {
    public record Job(String id, long start, long end, int benefit) {
        public Job {
            Objects.requireNonNull(id);
            if (start >= end || benefit < 0) throw new IllegalArgumentException("job");
        }
    }

    public record Plan(long benefit, List<Job> jobs) {
        public Plan {
            jobs = List.copyOf(jobs);
        }
    }

    static ArrayList<Job> sortedCopy(List<Job> jobs) {
        var sorted = new ArrayList<>(jobs);
        for (Job job : sorted) Objects.requireNonNull(job);
        sorted.sort(Comparator.comparingLong(Job::end)
                .thenComparingLong(Job::start).thenComparing(Job::id));
        return sorted;
    }

    private static int compatibleCount(ArrayList<Job> jobs, int index) {
        long start = jobs.get(index).start();
        int lo = 0, hi = index;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (jobs.get(mid).end() <= start) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    public static Plan optimize(List<Job> input) {
        var jobs = sortedCopy(input);
        int n = jobs.size();
        int size = Math.addExact(n, 1);
        long[] best = new long[size];
        int[] jump = new int[size];
        boolean[] take = new boolean[size];
        for (int i = 1; i <= n; i++) {
            Job job = jobs.get(i - 1);
            int p = compatibleCount(jobs, i - 1);
            long candidate = Math.addExact(best[p], job.benefit());
            take[i] = candidate > best[i - 1];
            best[i] = take[i] ? candidate : best[i - 1];
            jump[i] = take[i] ? p : i - 1;
        }
        var chosen = new ArrayList<Job>();
        for (int i = n; i > 0; i = jump[i]) {
            if (take[i]) chosen.add(jobs.get(i - 1));
        }
        Collections.reverse(chosen);
        return new Plan(best[n], chosen);
    }

    public static void main(String[] args) {
        var a = new Job("A", 1, 3, 4);
        var b = new Job("B", 3, 5, 4);
        var c = new Job("C", 1, 5, 11);
        var d = new Job("D", 5, 7, 3);
        Plan plan = optimize(List.of(d, b, a, c));
        if (plan.benefit() != 14 || !plan.jobs().equals(List.of(c, d))
                || !optimize(List.of()).jobs().isEmpty()
                || !optimize(List.of(new Job("Z", 1, 2, 0))).jobs().isEmpty()) {
            throw new AssertionError();
        }
        System.out.println(plan.benefit() + " " + plan.jobs().stream().map(Job::id).toList());
    }
}
```

Expected output is `14 [C, D]`. The table uses prefix lengths starting at zero. The list uses zero-based job positions. Job i in the recurrence is therefore jobs.get(i − 1). The binary search excludes the current job and returns a count, already suitable as an index into best.

**Proof.** Any optimal plan for the first i jobs either omits job i or contains it. If omitted, the best possible value is best[i − 1]. If included, every other selected job must come from its compatible prefix. Replacing that prefix selection with the best feasible one preserves compatibility and cannot decrease the total. Both candidates are attainable, so taking their maximum is exact. Each reconstruction jump strictly decreases i.

Sorting and n binary searches cost O(n log n) time with bounded-cost ID comparisons. Variable-length IDs can add comparison work. Tables and the sorted copy use O(n) auxiliary space. A plan of z jobs occupies O(z) output space. A direct search for the last compatible job by walking backward on every row can raise the total to O(n²).

## 6. Alternatives and trade-offs

| Method | Choose it when | Main limitation |
|---|---|---|
| Exhaustive search | Inputs are tiny or an independent test reference is needed | Exponential candidate count |
| Memoized recursion | Only a small part of the state space is reachable | Stack depth and cache overhead. A dense cache still pays initialization cost |
| Bottom-up table | Dependencies have a clear order and most states are needed | Full table memory can dominate |
| Rolling array | Older rows will never be read again and only a score is needed | Easy to reuse an item accidentally or lose reconstruction information |
| Sparse map of states | Numeric bounds are large but reachable states are few | Boxing and hashing overhead. The reachable set can still become dense |
| Greedy scan | A proof makes a local commitment safe | A changed objective can invalidate the proof |
| Meet in the middle | Few items but very large numeric capacity | Roughly 2^(n/2) subset storage and combination work, with sorting overhead |

For 0/1 knapsack with modest total value but very large capacity, switch axes. Store the **minimum weight needed for each exact value**. Initialize value zero at weight zero and mark all other values unreachable. Process values backward for each item. The largest value with weight no greater than capacity wins. This changes the numeric dimension from capacity to total value and keeps the single-use rule.

**Java 8 and 21.** The arithmetic, arrays, BigInteger and comparator APIs used here are available on Java 8. A Java 8 port needs explicit types, immutable classes with value equality, older collection factories, defensive copies and collectors in place of var, records, List.of, List.copyOf and Stream.toList. The examples also use APIs available in Java 21. Verification targets Java 25.

## 7. Production considerations

1. **Budget work before allocating.** An integer target from a small request can demand gigabytes. Estimate dimensions using widened or checked arithmetic. Bound transitions as well as bytes, include concurrent requests and reject work exceeding the service budget before allocation. Math.addExact catches an overflowing length calculation but cannot guarantee available heap.
2. **Choose numeric units deliberately.** Use exact units for prices, weights and capacities. Document rounding at the boundary. Scaling kilograms to grams multiplies a capacity-indexed table by 1,000. When all coin values share a greatest common divisor g, a target indivisible by g is impossible. Otherwise divide both target and denominations by g to shrink the table.
3. **Preserve state identity.** A cache keyed by remaining amount alone is correct only for a fixed coin set and policy. Include the input revision and objective in a shared cache key or keep tables local to each request. Mutating a cached selection can contaminate later callers.
4. **Respect dependencies under concurrency.** Parallel updates to the same compressed array can expose partially updated values. For 0/1 knapsack, separate previous and next rows permit independent capacities within a row if a barrier separates successive items. Check memory and synchronization costs before introducing parallelism.
5. **Return a verifiable result.** Recompute the total from chosen items, validate capacities and check adjacent selected intervals for overlap. Match the source revision when executing a plan. A stale optimum may no longer be feasible.
6. **Distinguish failure modes.** An impossible target, an invalid request, a timeout and an interrupted computation mean different things. Avoid returning zero for all four. Track state counts, dimensions, elapsed time, rejection counts and reconstruction failures without logging sensitive inputs.

## 8. Interview questions and answers

### 1. How do you decide whether DP is useful?

I identify choices that lead to the same remaining problem. If different paths reach the same state and the state determines the future answer, I can solve it once. I then estimate reachable states and transition cost before deciding whether the table fits.

### 2. Why might a memoized solution still be slow?

A cache hit saves computation but still requires a lookup. Large composite keys, deep recursion, a dense table initialized up front or expensive transitions can dominate. I check how many distinct states are reached and whether the recursive calls actually pass through the cache.

### 3. How do you prove a recurrence?

Give the state a precise meaning. Partition feasible solutions by a decision such as taking or skipping the last item. Show that each transition constructs a valid solution and that every optimal solution is represented. Establish the base cases and induct over a decreasing dependency measure.

### 4. Why is there one way to make amount zero?

The empty selection is a valid combination. That single starting case lets adding one coin create a reachable positive amount. A minimum-coin query returns zero for the same empty selection because it measures how many coins were used.

### 5. Can coin change be solved with BFS?

Yes for minimum coin count with unlimited positive coins. Treat each amount from zero to the target as a vertex and adding a coin as one edge. BFS finds the fewest edges. It can stop at the target and use parents to reconstruct the coins. The worst-case amount range remains large.

### 6. Can I use the same loop direction for every knapsack variant?

The required predecessor row decides the direction. For single-use items I need the previous row and scan downward. For unlimited copies I need the current row at a smaller capacity and scan upward. With two separate rows the dependency is explicit.

### 7. How do you recover a selection from a compressed DP?

A final score may have overwritten the earlier state needed for reconstruction. For single-use items I can save decisions indexed by both item and capacity, keep full rows or recompute selected portions. A mutable parent array indexed only by capacity can end up pointing at a later row and reuse an item.

### 8. Why is O(nW) potentially impractical?

W is a numeric value. Its encoded length grows logarithmically. A capacity of one billion is compact to transmit yet makes even a single long row roughly eight billion bytes. I would inspect total value, reachable weights and item count before choosing a different dimension or algorithm.

### 9. Is a greedy algorithm always faster?

No. Greedy selection may still require sorting, giving O(n log n), while some DP recurrences run in linear time. I first prove correctness for the required objective, then compare time, space and whether the output can be reconstructed.

### 10. How would you handle a second objective?

Make the comparison explicit. For example, maximize total benefit and among equal benefits minimize the number of jobs. Store a pair of benefit and count per state, increment both appropriately when taking a job and compare pairs by the agreed rule. A local tie preference alone may fail to optimize the global second objective.

## 9. Production scenarios

### 1. A planner times out after switching from whole currency units to cents. What changed?

Check whether the amount dimension grew by a factor of 100. Preserve the required precision, apply exact common-factor reduction when possible and estimate reachable states. If the bound is still too large, route to a suitable offline solver or return a clear resource-limit response. Silent rounding can change feasibility.

### 2. A warehouse optimizer recommends the same physical item twice. Where would you look?

Replay one item of weight 2 and value 3 with capacity 4. An answer of 6 points to an ascending capacity scan or unlimited-item recurrence. If the value is 3 yet the returned list repeats the item, inspect reconstruction for overwritten parents. Validate unique item identities and recalculate weight before dispatch.

### 3. A deployment planner now ranks business benefit instead of job count. Can the old sort remain?

The finish-time sort can remain. The decision after sorting changes. Replay A, B, C and D from the opening example and compare 11 with 14. Use compatible-prefix DP for one worker and check whether real jobs have additional dependencies or multiple resources that would invalidate this state.

### 4. A reporting endpoint gives different counts after a catalog refresh. What would you investigate?

Determine whether repeated denomination rows represent distinct inventory items or duplicate catalog data. Confirm whether order matters and whether supplies are limited. Compare against a small enumerated reference, inspect cache revision keys and verify that numeric counts have not overflowed. Rebuild affected reports from the correct snapshot.

## 10. Solved problems

All four examples leave the supplied input unchanged. Coin denominations are distinct positive integers, with unlimited copies of each. A duplicate denomination is invalid because treating it as a new type can inflate counts. The programs assume table dimensions fit available resources. Each main method runs checks without requiring assertion flags.

### 10.1 MinimumCoins.java — exact amount with an optimal selection

**Problem.** Return a minimum-length list of coins summing to the target, or Optional.empty() if no solution exists. Amount zero returns a present empty list. For [1,3,4] and 6, return [3,3]. For [4,6] and 5, return no solution.

A direct recursion tries every possible next coin, revisiting the same remainder many times. Use the increasing-amount table in §4.1. On ties retain the first winning coin in input order. This defines a reproducible answer for a fixed input order.

```java
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;

public class MinimumCoins {
    static int tableSize(int[] coins, int amount) {
        Objects.requireNonNull(coins);
        if (amount < 0) throw new IllegalArgumentException("negative amount");
        var seen = new HashSet<Integer>();
        for (int coin : coins) {
            if (coin <= 0 || !seen.add(coin)) throw new IllegalArgumentException("coin");
        }
        return Math.addExact(amount, 1);
    }

    public static Optional<List<Integer>> solve(int[] coins, int amount) {
        int size = tableSize(coins, amount);
        int[] best = new int[size];
        int[] chosen = new int[size];
        Arrays.fill(best, -1);
        best[0] = 0;
        for (int a = 1; a <= amount; a++) {
            for (int coin : coins) {
                if (coin > a || best[a - coin] < 0) continue;
                int candidate = best[a - coin] + 1;
                if (best[a] < 0 || candidate < best[a]) {
                    best[a] = candidate;
                    chosen[a] = coin;
                }
            }
        }
        if (best[amount] < 0) return Optional.empty();
        var result = new ArrayList<Integer>();
        for (int a = amount; a > 0; a -= chosen[a]) result.add(chosen[a]);
        return Optional.of(List.copyOf(result));
    }

    public static void main(String[] args) {
        var solution = solve(new int[]{1, 3, 4}, 6).orElseThrow();
        if (!solution.equals(List.of(3, 3)) || solve(new int[]{4, 6}, 5).isPresent()
                || !solve(new int[0], 0).orElseThrow().isEmpty()
                || solve(new int[0], 1).isPresent()
                || !solve(new int[]{4, 3, 1}, 5).orElseThrow().equals(List.of(4, 1))) {
            throw new AssertionError();
        }
        System.out.println(solution);
    }
}
```

**Walkthrough.** With coins [4,3,1] and amount 5, the first winning choice is 4 because best[1] is one. Later 1 plus best[4] also costs two, so the strict comparison keeps 4. Reconstruction moves from 5 to 1 to 0. Every saved coin is positive, so the walk terminates.

**Proof.** For any optimal nonempty solution remove one coin c. If the remainder could be made with fewer coins, replacing it would improve the original solution. The table considers the optimal remainder for every legal c. A reachable predecessor always gives a valid candidate. If none is reachable, no valid final coin exists.

For m types and target A, expected time including hash-based validation and initialization is O(m + A + mA + 1). Auxiliary space is O(m + A + 1) and output space is O(z + 1) for z coins. Positive denominations ensure a finite answer never exceeds A. The checked table length rejects Integer.MAX_VALUE before the loop.

### 10.2 CoinWays.java — count combinations exactly

**Problem.** Count unordered combinations for the same unlimited denominations. For [1,2,5] and amount 5 the combinations are five ones, three ones and a two, one 1 and two 2s, or a single five. The result is four.

A direct search chooses how many copies of each denomination to take before moving to the next type. That enumeration is an excellent small reference. For the count alone, accumulate the number of ways in a single row using §4.2. Save MinimumCoins.java alongside this file for its shared input checks.

```java
import java.math.BigInteger;
import java.util.Arrays;

public class CoinWays {
    public static BigInteger count(int[] coins, int amount) {
        int size = MinimumCoins.tableSize(coins, amount);
        BigInteger[] ways = new BigInteger[size];
        Arrays.fill(ways, BigInteger.ZERO);
        ways[0] = BigInteger.ONE;
        for (int coin : coins) {
            for (int a = coin; a <= amount; a++) {
                ways[a] = ways[a].add(ways[a - coin]);
            }
        }
        return ways[amount];
    }

    public static void main(String[] args) {
        BigInteger result = count(new int[]{1, 2, 5}, 5);
        int[] types = new int[500];
        Arrays.setAll(types, i -> i + 1);
        if (!result.equals(BigInteger.valueOf(4))
                || !count(new int[]{2, 1}, 3).equals(BigInteger.valueOf(2))
                || !count(new int[0], 0).equals(BigInteger.ONE)
                || count(new int[]{2}, 3).signum() != 0
                || !count(types, 500).equals(new BigInteger("2300165032574323995027"))) {
            throw new AssertionError();
        }
        System.out.println(result);
    }
}
```

After processing 1, every amount through 5 has one combination. After 2, amount 5 has three. The pass for 5 adds ways[0], yielding four. Each combination is counted in exactly one of the two cases for each denomination. Since BigInteger is immutable, filling the array with references to the same ZERO is safe. Each addition returns a value that must be assigned back.

The table requires O(A + 1) references plus O(m) validation storage. There are at most mA additions. If intermediate counts have at most b bits, budgeting O(b) bit work per addition and O((A + 1)b) bits for table magnitudes is conservative. Output size depends on the bit length of the final count. The 500-type check exercises a result larger than Long.MAX_VALUE.

### 10.3 Knapsack.java — choose each item at most once

**Problem.** Each input row represents a separate physical item with positive integer weight and nonnegative integer value. Equal rows are different items. Maximize total value without exceeding capacity. Unused capacity is legal. Return the optimal value only.

With capacity 50 and items (10,60), (20,100), (30,120), the best value is 220. A direct solution enumerates 2ⁿ subsets. A two-dimensional include-or-skip table takes O(nW) entries for capacity W. Compress it to one row by reading capacities downward.

```java
import java.util.List;
import java.util.Objects;

public class Knapsack {
    public record Item(int weight, int value) {
        public Item {
            if (weight <= 0 || value < 0) throw new IllegalArgumentException("item");
        }
    }

    public static long best(List<Item> items, int capacity) {
        Objects.requireNonNull(items);
        if (capacity < 0) throw new IllegalArgumentException("negative capacity");
        long[] dp = new long[Math.addExact(capacity, 1)];
        for (Item item : items) {
            Objects.requireNonNull(item);
            for (int c = capacity; c >= item.weight(); c--) {
                long take = Math.addExact(dp[c - item.weight()], item.value());
                dp[c] = Math.max(dp[c], take);
            }
        }
        return dp[capacity];
    }

    public static void main(String[] args) {
        long answer = best(List.of(new Item(10, 60), new Item(20, 100),
                                   new Item(30, 120)), 50);
        Item x = new Item(2, 3);
        Item big = new Item(1, Integer.MAX_VALUE);
        if (answer != 220 || best(List.of(x), 4) != 3 || best(List.of(x, x), 4) != 6
                || best(List.of(x), 0) != 0 || best(List.of(), 5) != 0
                || best(List.of(big, big), 2) != 2L * Integer.MAX_VALUE) {
            throw new AssertionError();
        }
        System.out.println(answer);
    }
}
```

**Walkthrough.** After the first two items, capacity 50 can hold both for 160, and capacity 20 holds the second for 100. When the 30-unit item arrives, capacity 50 compares 160 with 120 + 100. It chooses 220. The previous capacity-20 state has not yet been overwritten in this pass.

**Proof.** Initially every capacity can achieve zero by choosing nothing. For each new item, the old dp[c] is the skip case. Descending order and positive weight guarantee that dp[c − weight] still describes only earlier items. The take case is therefore legal and exhaustive with the skip case.

Including initialization and the item scan, time is O(W + n + nW + 1) and auxiliary space O(W + 1). Output is one long. To return the physical items too, retain a take decision for each item and capacity, then walk item indices backward, decreasing capacity only when taking an item.

### 10.4 MostJobs.java — prove the earliest-finish rule

**Problem.** Select the largest possible number of nonoverlapping jobs for one worker. Ignore benefits. Jobs are nonempty half-open intervals, so an end equal to the next start is compatible. Return a feasible optimal selection. Reuse Maintenance.Job and its ordering helper from §5.2.

An exhaustive solution tests all subsets. Weighted scheduling with every benefit set to one also works. The exchange argument below permits a simpler scan after sorting.

```java
import java.util.ArrayList;
import java.util.List;

public class MostJobs {
    public static List<Maintenance.Job> select(List<Maintenance.Job> input) {
        var result = new ArrayList<Maintenance.Job>();
        long available = Long.MIN_VALUE;
        for (var job : Maintenance.sortedCopy(input)) {
            if (job.start() >= available) {
                result.add(job);
                available = job.end();
            }
        }
        return List.copyOf(result);
    }

    public static void main(String[] args) {
        var a = new Maintenance.Job("A", 1, 3, 4);
        var b = new Maintenance.Job("B", 3, 5, 4);
        var c = new Maintenance.Job("C", 1, 5, 11);
        var d = new Maintenance.Job("D", 5, 7, 3);
        var jobs = List.of(c, b, d, a);
        var selected = select(jobs);
        var early = new Maintenance.Job("E", Long.MIN_VALUE, -1, 0);
        if (!selected.equals(List.of(a, b, d)) || !select(List.of()).isEmpty()
                || !select(List.of(a, early)).equals(List.of(early, a))
                || Maintenance.optimize(jobs).benefit() != 14) throw new AssertionError();
        System.out.println(selected.stream().map(Maintenance.Job::id).toList());
    }
}
```

The sorted order is A, C, B, D. Accept A, reject C because it starts before 3, accept B at 3 and D at 5. The output is [A,B,D]. Its benefit is 11. The weighted optimum from §5.2 instead chooses two jobs for 14.

**Exchange proof.** Consider a nonempty optimal schedule whose first job is F. Let G be the earliest finishing eligible job. G finishes no later than F. Replace F by G. Every later job still starts at or after G's end, and the schedule retains the same count. An optimal schedule therefore exists with the greedy first choice. Apply the same argument to the remaining eligible jobs. The empty suffix is the base case. The argument does not preserve benefit when G is worth less than F.

Sorting costs O(n log n) time for bounded-cost comparisons, followed by a linear scan. This implementation uses O(n) auxiliary space for the sorted copy and O(z) output for z selected jobs. Given preordered input, the scan needs only one availability timestamp besides the output.

### DecisionCheck.java — compare optimized decisions with exhaustive search

A value-only comparison can miss a broken reconstruction. The harness also checks that returned coins belong to the input and sum to the target, and that selected jobs occur in the input, do not repeat and fit the reported execution order.

- For every subset of denominations 1 through 6 and amounts 0 through 20, enumerate multiplicities directly. Compare both the minimum length and the number of combinations.
- Generate every ordered item list of length zero through five from six item types. For capacities 0 through 7, score every subset independently. Repeated physical items are included.
- Build all ten nonempty intervals with endpoints 0 through 4, each with a fixed benefit. For every subset of that catalog, enumerate its candidate schedules and test pairwise intersections. Compare the best count and best benefit separately. Tied optimal selections can differ.

```java
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

public class DecisionCheck {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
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

    private static final class Totals {
        int minimum = Integer.MAX_VALUE;
        long count;
    }

    private static void enumerate(int[] coins, int i, int left, int used, Totals totals) {
        if (i == coins.length) {
            if (left == 0) {
                totals.count++;
                totals.minimum = Math.min(totals.minimum, used);
            }
            return;
        }
        for (int copies = 0; copies * coins[i] <= left; copies++) {
            enumerate(coins, i + 1, left - copies * coins[i], used + copies, totals);
        }
    }

    private static int coins() {
        int cases = 0;
        for (int mask = 0; mask < 64; mask++) {
            int[] types = new int[Integer.bitCount(mask)];
            int index = 0;
            for (int i = 6; i >= 1; i--) {
                if ((mask & (1 << (i - 1))) != 0) types[index++] = i;
            }
            for (int amount = 0; amount <= 20; amount++) {
                String label = Arrays.toString(types) + " amount " + amount;
                Totals totals = new Totals();
                enumerate(types, 0, amount, 0, totals);
                var answer = MinimumCoins.solve(types, amount);
                check(answer.isPresent() == (totals.count > 0), label);
                if (answer.isPresent()) {
                    var chosen = answer.orElseThrow();
                    int sum = 0;
                    for (int c : chosen) {
                        check(Arrays.stream(types).anyMatch(x -> x == c), label);
                        sum += c;
                    }
                    check(sum == amount && chosen.size() == totals.minimum, label);
                }
                check(CoinWays.count(types, amount).equals(BigInteger.valueOf(totals.count)), label);
                cases++;
            }
        }
        return cases;
    }

    private static int packs() {
        var types = List.of(new Knapsack.Item(1, 0), new Knapsack.Item(1, 2),
                            new Knapsack.Item(2, 3), new Knapsack.Item(2, 5),
                            new Knapsack.Item(3, 4), new Knapsack.Item(4, 7));
        int cases = 0;
        for (int n = 0, limit = 1; n <= 5; n++, limit *= types.size()) {
            for (int code = 0; code < limit; code++) {
                var items = new ArrayList<Knapsack.Item>();
                int digits = code;
                for (int i = 0; i < n; i++) {
                    items.add(types.get(digits % types.size()));
                    digits /= types.size();
                }
                for (int capacity = 0; capacity <= 7; capacity++) {
                    long best = 0;
                    for (int mask = 0; mask < (1 << n); mask++) {
                        int weight = 0;
                        long value = 0;
                        for (int i = 0; i < n; i++) {
                            if ((mask & (1 << i)) == 0) continue;
                            weight += items.get(i).weight();
                            value += items.get(i).value();
                        }
                        if (weight <= capacity) best = Math.max(best, value);
                    }
                    check(Knapsack.best(items, capacity) == best,
                            "items " + n + "/" + code + " capacity " + capacity);
                    cases++;
                }
            }
        }
        return cases;
    }

    private static long verify(List<Maintenance.Job> input, List<Maintenance.Job> selected) {
        var seen = new HashSet<String>();
        long end = Long.MIN_VALUE;
        long sum = 0;
        for (var job : selected) {
            check(input.contains(job) && seen.add(job.id()), "invalid job " + job);
            check(job.start() >= end, "overlap " + job);
            end = job.end();
            sum += job.benefit();
        }
        return sum;
    }

    private static int schedules() {
        var catalog = new ArrayList<Maintenance.Job>();
        for (int s = 0; s < 4; s++) {
            for (int e = s + 1; e <= 4; e++) {
                catalog.add(new Maintenance.Job(s + "-" + e, s, e, (3 * s + 5 * e) % 11));
            }
        }
        int cases = 0;
        for (int mask = 0; mask < (1 << catalog.size()); mask++) {
            var jobs = new ArrayList<Maintenance.Job>();
            for (int i = catalog.size() - 1; i >= 0; i--) {
                if ((mask & (1 << i)) != 0) jobs.add(catalog.get(i));
            }
            var original = List.copyOf(jobs);
            long maxBenefit = 0;
            int maxCount = 0;
            for (int subset = 0; subset < (1 << jobs.size()); subset++) {
                boolean feasible = true;
                long sum = 0;
                for (int i = 0; i < jobs.size(); i++) {
                    if ((subset & (1 << i)) == 0) continue;
                    var a = jobs.get(i);
                    sum += a.benefit();
                    for (int j = 0; j < i; j++) {
                        if ((subset & (1 << j)) == 0) continue;
                        var b = jobs.get(j);
                        if (a.start() < b.end() && b.start() < a.end()) feasible = false;
                    }
                }
                if (feasible) {
                    maxBenefit = Math.max(maxBenefit, sum);
                    maxCount = Math.max(maxCount, Integer.bitCount(subset));
                }
            }
            var weighted = Maintenance.optimize(jobs);
            var greedy = MostJobs.select(jobs);
            check(verify(original, weighted.jobs()) == weighted.benefit(), "sum " + mask);
            verify(original, greedy);
            check(weighted.benefit() == maxBenefit && greedy.size() == maxCount,
                    "schedule " + mask);
            check(jobs.equals(original), "mutation " + mask);
            cases++;
        }
        return cases;
    }

    public static void main(String[] args) {
        rejects(IllegalArgumentException.class, () -> Steps.memoized(92));
        rejects(IllegalArgumentException.class, () -> Steps.rolling(-1));
        rejects(IllegalArgumentException.class, () -> MinimumCoins.solve(new int[]{0}, 3));
        rejects(IllegalArgumentException.class, () -> CoinWays.count(new int[]{2, 2}, 4));
        rejects(IllegalArgumentException.class, () -> CoinWays.count(new int[]{1}, -1));
        rejects(NullPointerException.class, () -> MinimumCoins.solve(null, 0));
        rejects(ArithmeticException.class, () -> MinimumCoins.solve(new int[]{1}, Integer.MAX_VALUE));
        rejects(IllegalArgumentException.class, () -> new Knapsack.Item(0, 1));
        rejects(IllegalArgumentException.class, () -> Knapsack.best(List.of(), -1));
        rejects(IllegalArgumentException.class, () -> new Maintenance.Job("bad", 3, 3, 1));
        rejects(NullPointerException.class, () -> MostJobs.select(null));
        System.out.println(coins() + " coin cases, " + packs() + " packs, "
                + schedules() + " schedules OK");
    }
}
```

Compile and run the seven listings together.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Steps.java Maintenance.java MinimumCoins.java CoinWays.java Knapsack.java MostJobs.java DecisionCheck.java
java Steps
java Maintenance
java MinimumCoins
java CoinWays
java Knapsack
java MostJobs
java DecisionCheck
```

Expected output

```text
Steps OK
14 [C, D]
[3, 3]
4
220
[A, B, D]
1344 coin cases, 74648 packs, 1024 schedules OK
```

The harness uses small bounds so bit masks and reference counts fit primitive types. The schedule checks cover all subsets of one fixed catalog and benefit assignment. They complement the proof without establishing correctness for every possible input.

## 11. Quick revision

| Prompt | State or proof | First counterexample to try |
|---|---|---|
| Minimum coins | Reachable amount and best final coin | 1, 3, 4 at amount 6 |
| Count combinations | Types outside, amounts upward | 1 and 2 at amount 3 gives two combinations |
| Count ordered sequences | Amount outside, last coin inside | The same input gives three sequences |
| 0/1 knapsack | Previous item row, descending capacity | One weight-2 item at capacity 4 |
| Maximum job count | Exchange first job for earliest finish | Two touching jobs are compatible |
| Maximum job benefit | Skip or take with best compatible prefix | One high-value long job versus two short jobs |
| Recover a solution | Retain decisions tied to the correct state | Recalculate score and check resource use |

**Opening question.** “Are items reusable, does order matter, must the target be reached exactly, and do you need the value or the actual choices?”

**DP argument.** “I define the state in one sentence, enumerate the legal final decisions and show they use already solved states. Before compressing storage I identify which row each transition reads.”

**Greedy argument.** “I can replace the first optimal choice with my proposed choice without reducing the objective. If the exchange changes the score, I need a different proof or a different algorithm.”

## 12. References

- [Introduction to dynamic programming](https://cp-algorithms.com/dynamic_programming/intro-to-dp.html) covers memoization, tabulation and rolling storage. [Knapsack variants](https://cp-algorithms.com/dynamic_programming/knapsack.html) explains the dependency order for single-use and unlimited items.
- [Java 25 BigInteger](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/math/BigInteger.html) documents immutable integer arithmetic. [Math](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Math.html) covers checked addition and [Arrays](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Arrays.html) covers initialization helpers.
- [Java 25 Comparator](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Comparator.html) documents the comparison and tie-breaking operations used for scheduling.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C05 — Trees, graphs and backtracking](C05-trees-graphs-and-backtracking.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C06 generated.** Next is **C07 — Java Streams coding and SQL-style aggregation** (P0). Use `NEXT` to generate C07 or `READ AND NEXT` to confirm C06 as read and generate C07.

**Verification.** The seven listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All seven ran successfully, including the bounded reference checks. The complexity estimates are analytical. No production workload or concurrent scheduler was tested.
