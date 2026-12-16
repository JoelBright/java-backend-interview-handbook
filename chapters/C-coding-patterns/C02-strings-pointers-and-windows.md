# C02 — Strings, pointers and windows

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · A03 introduces Java strings. C01 covers hash tables and half-open ranges. This chapter restates the rules used in each solution.
- **Environment** · JDK 25, standard library, UTF-8 source files, no preview features. Five standalone programs and one test harness.
- **Goals** · Define what a character means, prove which candidate starts can be discarded, maintain a window in linear time and return a slice in the caller's coordinate system.

[Text units](#3-fundamentals) · [Window mechanics](#4-internal-mechanics) · [Examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

An interviewer asks for the longest substring without repeating characters in `A😀B😀C`. You find a best length of three and return `s.substring(0, 3)`. The interviewer sees `A😀`. Where did B go?

The search counted Unicode code points. The Java slice counted UTF-16 code units. The earliest answer is `A😀B`, at offsets [0,4). The second equally long answer is `B😀C`. Even a correct length leaves two decisions open — which tie wins and how the caller locates the result.

A **two-pointer algorithm** uses two positions to track the remaining candidates. A **sliding window** tracks a contiguous interval while its boundaries advance. Both save work by proving that some candidates can never improve the answer. Interviewers often change the question just enough to invalidate a memorized movement rule.

| Question | State | When to move |
|---|---|---|
| Is the text a palindrome? | Unchecked interior | Compare both ends and move inward after a match |
| Worst burst in any k events? | Running failure count | Evict the oldest event when the next arrives |
| Longest unique substring? | Last occurrence of each symbol | Jump past an earlier copy inside the current window |
| Shortest substring covering a request? | Outstanding occurrences per symbol | Shrink while the request remains satisfied |

## 3. Fundamentals

### 3.1 Specify the unit before the algorithm

| Unit | Java operation | Appropriate question |
|---|---|---|
| Encoded byte | `s.getBytes(StandardCharsets.UTF_8).length` for well-formed text | Will this payload fit the UTF-8 limit? |
| UTF-16 code unit | `length()`, `charAt(i)`, substring offsets | Where does a Java slice begin? |
| Unicode code point | `codePointAt(i)`, `codePoints()` | Does the same code point occur twice? |
| Extended grapheme cluster | Java regex `\X` with a Matcher | Where can an editor split a displayed sequence under this segmentation rule? |
| Business token | Explicit parser or tokenizer | Which events or words occur in the interval? |

For well-formed input, a supplementary code point occupies a high and low surrogate pair. A Java char can represent one half of that pair. The public indexing rules apply regardless of the JVM's internal string storage.

```text
text                    A       😀        B       😀        C
code-point index        0       1         2       3         4
UTF-16 interval       [0,1)   [1,3)     [3,4)   [4,6)     [6,7)
```

Moving forward, read `s.codePointAt(i)` and add `Character.charCount(cp)`. Moving backward from an exclusive boundary j, read `s.codePointBefore(j)` and subtract the width. Both operations assume the initial offsets are aligned. Starting at the low surrogate of a pair loses the original code point.

A Java String can contain an unpaired surrogate. The code-point methods treat an unmatched unit as a standalone value. The exercises follow that behavior. A service requiring well-formed Unicode should validate its input at the boundary and specify rejection or replacement before assigning offsets.

### 3.2 Define equality separately from position

The precomposed letter `é` and the sequence `e\u0301` can look identical. The first has one code point and the second has two. Java String equality distinguishes the sequences. NFC normalization makes these particular strings equal. A family emoji can contain several code points even after normalization.

- **Exact equality** preserves original code-point identity. This is the default throughout the worked problems.
- **Canonical equality** can require normalization. Choose a form explicitly and state whether offsets address the original or normalized text.
- **Case-insensitive matching** needs a specified policy. A simple per-code-point lowercase operation cannot express every multi-code-point case mapping. Locale-sensitive display and language-neutral identifier comparison have different requirements.
- **Grapheme equality** first requires segmentation, then an equality rule for each cluster. Cluster boundaries alone do not make canonically equivalent sequences equal.

Changing the order of operations changes the problem. Filtering out combining marks before normalization can remove an accent that a precomposed letter retains. Keep transformations separate from the search and test the sequence in which they run.

### 3.3 Define the interval and the result

A substring is contiguous. A subsequence can skip positions. In `abca`, `aca` is a subsequence. It is absent as a substring. We use [left,right) throughout. Equal boundaries represent an empty range. Length is right − left in the unit of those boundaries.

For an optimization problem agree on the following before coding.

1. Which units determine the best length?
2. Does the caller need the length, offsets, actual text or every match?
3. How are ties, missing matches, empty targets and null handled?
4. Can the input be revisited, or is it a one-way stream?

Let n denote source code points, m target code points and u distinct source code points. For Java strings the input has between n and 2n UTF-16 units. The asymptotic scan cost is the same in either unit, but the numeric indices can differ. Budget O(L) time and storage for producing a result string of L units. Returning a pair of offsets takes constant space.

## 4. Internal mechanics

### 4.1 Opposite ends

For exact palindrome recognition, everything outside [left,right) has already matched its mirror. Comparing the first and last remaining code points either produces a decisive mismatch or leaves a smaller instance of the same problem. An empty interior and a single middle symbol are both valid stopping cases.

```text
a 😀 x 😀 a       compare a with a
  😀 x 😀         compare 😀 with 😀
     x            middle, done
```

This proof relies on fixed mirror partners. If one deletion is allowed, a mismatch opens two possibilities. Try skipping the left symbol or the right symbol, then perform an exact check on each remainder. Choosing a side arbitrarily can lose the solution. With a single deletion budget those two scans still cost O(n) in total.

### 4.2 Fixed width

For a window of k values, compute its first total once. Each shift removes one contribution and adds one. After processing event i, the full window covers [i − k + 1,i + 1). The outgoing item is at i − k. A random-access input already holds it. A one-way stream needs retained history such as a ring buffer.

An additive count is reversible in constant time. A maximum has no equivalent subtraction rule. When the maximum expires, a monotonic deque can retain candidate maxima in order. C03 develops the underlying data structure.

### 4.3 Longest valid window

Uniqueness is preserved when a window shrinks. Once a start produces a duplicate, extending the right boundary cannot eliminate that duplicate. For each new symbol, keep the earliest valid start for that end. This gives the longest valid candidate ending there.

Trace `abba` using code-point positions. The map stores the boundary just after the previous occurrence. Missing entries contribute zero.

| New position | Symbol | Previous boundary | New left | Valid suffix | Best so far |
|---:|---|---:|---:|---|---|
| 0 | a | 0 | 0 | a | a |
| 1 | b | 0 | 0 | ab | ab |
| 2 | b | 2 | 2 | b | ab |
| 3 | a | 1 | 2 | ba | ab |

On the last row, resetting left to 1 would admit `bba`. The correct update is `left = Math.max(left, previousBoundary)`. A stale entry is harmless if left never retreats. The solution in §10.2 stores both the code-point boundary and its corresponding UTF-16 offset.

### 4.4 Shortest covering window

Coverage works in the other direction. Adding symbols preserves a complete cover. Each time coverage is complete, record the candidate **before** discarding its leftmost symbol. Continue until one required occurrence is missing.

Let `balance[x] = required[x] - inWindow[x]` for required symbols. Positive means missing, zero means exact and negative means surplus. Maintain `missing` as the sum of positive balances.

| Change | Old balance | New balance | Effect on missing |
|---|---:|---:|---|
| Add a needed A | 1 | 0 | Decrease by one |
| Add an extra A | 0 | −1 | Unchanged |
| Remove an extra A | −1 | 0 | Unchanged |
| Remove a necessary A | 0 | 1 | Increase by one |

For target `AAB`, seeing `AB` satisfies both distinct keys but still misses one A. Initialize missing to three. Ignoring multiplicity silently changes the question.

### 4.5 Proving the bound

In the coverage scan, right advances at most n times and left advances at most n times over the entire run. A single iteration may shrink many times. Charging each removal to its own earlier insertion bounds the total. With expected constant-time map operations, scanning costs expected O(n + m).

This proof only bounds pointer motion. Calling `substring` and scanning or copying every candidate, recomputing `codePointCount(0, end)` at each step, or comparing two large maps inside the loop can dominate it. Save boundaries and materialize the winner once.

A window also needs a sound discard rule. For exact sum with signed numbers, [5, −2] reaches 3 after first exceeding it. Discarding 5 immediately is unsafe. C01 uses prefix sums for that case.

## 5. Implementation

Save each complete Java listing under its class name in the same empty directory. Use a JDK 25 terminal.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror TextUnits.java FailureBurst.java
java TextUnits
java FailureBurst
```

### 5.1 TextUnits.java — inspect a slice before using it

```java
import java.text.Normalizer;
import java.util.regex.Pattern;

public class TextUnits {
    public static void main(String[] args) {
        String s = "A😀e\u0301";
        int units = s.length();
        int points = s.codePointCount(0, units);
        long clusters = Pattern.compile("\\X").matcher(s).results().count();
        String normalized = Normalizer.normalize(s, Normalizer.Form.NFC);
        if (units != 5 || points != 4 || clusters != 3
                || !normalized.equals("A😀é")
                || !s.substring(1, 3).equals("😀")) {
            throw new AssertionError();
        }
        System.out.println(units + " units, " + points + " points, "
                + clusters + " clusters");
    }
}
```

Expected output is `5 units, 4 points, 3 clusters`. The emoji occupies two UTF-16 units. The e and its combining accent occupy two code points within one cluster. Normalization shortens the string, so an original end offset of five is invalid on the normalized result.

### 5.2 FailureBurst.java — find the worst batch of consecutive outcomes

A gateway emits a compact, ordered diagnostic sequence. Each ASCII symbol is one completed attempt, S for success and F for failure. Return the earliest k-attempt window with the most failures. Reject malformed input and widths outside 1 through the input length. A count of attempts measures a different operational question from a time interval.

```java
import java.util.Objects;

public class FailureBurst {
    public record Burst(int start, int end, int failures) {}

    public static Burst worst(String events, int k) {
        Objects.requireNonNull(events);
        if (k <= 0 || k > events.length()) throw new IllegalArgumentException("width");
        int failures = 0, peak = -1, start = 0;
        for (int i = 0; i < events.length(); i++) {
            char event = events.charAt(i);
            if (event == 'F') failures++;
            else if (event != 'S') throw new IllegalArgumentException("event " + i);
            if (i >= k && events.charAt(i - k) == 'F') failures--;
            if (i >= k - 1 && failures > peak) {
                peak = failures;
                start = i - k + 1;
            }
        }
        return new Burst(start, start + k, peak);
    }

    public static void main(String[] args) {
        Burst result = worst("SFFSFFF", 3);
        if (!result.equals(new Burst(4, 7, 3))
                || !worst("SSS", 1).equals(new Burst(0, 1, 0))
                || !worst("FSF", 3).equals(new Burst(0, 3, 2))) {
            throw new AssertionError();
        }
        for (Runnable bad : new Runnable[]{
                () -> worst("S", 0), () -> worst("S", 2), () -> worst("FF?", 2)}) {
            try {
                bad.run();
                throw new AssertionError("Invalid batch accepted");
            } catch (IllegalArgumentException expected) {
                // Invalid width or event.
            }
        }
        System.out.println(result);
    }
}
```

Expected output is `Burst[start=4, end=7, failures=3]`. The successive counts are 2, 2, 2, 2 and 3. The strict comparison retains the earliest tie. Continuing after an all-failure window validates the remaining events. Runtime is Θ(n) with O(1) auxiliary space since the input supports indexed eviction.

## 6. Alternatives and trade-offs

| Technique | Choose it when | Cost or constraint |
|---|---|---|
| Two UTF-16 offsets with code-point reads | Comparing both ends once | O(1) extra space. Keep offsets aligned |
| `s.codePoints().toArray()` | Repeated indexed access makes the proof simpler | O(n) extra space. Convert winning boundaries back once |
| Primitive last-seen table | The specification guarantees a small alphabet such as ASCII | O(R) initialization and storage for R possible keys. Validate the alphabet |
| Active HashSet with eviction | Only current membership matters | Expected linear scan. Remove from the left until the new value is absent |
| Last-seen map | Jump directly past a duplicate | O(u) entries including symbols outside the current window |
| Deficit map | Required symbols may repeat | O(distinct target symbols) map entries. Store surplus for those symbols |
| Grapheme segmentation | Editing must respect cluster boundaries | Keep original offsets. Hashing and comparing variable-length clusters can cost more than integer operations |

**Java 8 comparison.** String code-point traversal, Normalizer and the core map operations used here are available on Java 8. A Java 8 port needs ordinary immutable value classes instead of records, explicit local types and an alternative to the Java 25 regex cluster demonstration. The search invariants also apply on Java 21. Retest segmentation data when upgrading runtimes.

## 7. Production considerations

- **Wire contract.** Publish the offset unit, end exclusivity and text revision alongside a range. A UTF-8 byte offset from a downstream service cannot be passed directly to substring. Reject out-of-range or split-pair offsets when a valid code-point boundary is required.
- **Resource limits.** Bound encoded bytes before decoding and bound decoded input before building indexes. A limit on displayed clusters alone permits very long combining sequences. Avoid logging message contents. Record size distributions, malformed input counts and duration without using raw text as a metric label.
- **Concurrency.** A String is immutable. Keep mutable maps and matchers local to one scan. When several workers process a stream, preserve ordering per logical stream. Decide which events count as retries before scanning.
- **Chunk boundaries.** A byte chunk can end inside a UTF-8 sequence. Use a stateful decoder and retain incomplete input across reads. A char chunk can split a surrogate pair. A grapheme can span several complete code points. Carry the state required by the chosen unit.
- **Memory diagnosis.** Compare long repeated input with high-distinctness input. Measure allocation profiles for boxed keys, per-position records and intermediate strings. The longest-unique solution retains O(u) map entries but can allocate O(n) boundary records over time.
- **Recovery.** If an event sequence has a gap, mark the interval incomplete or replay from a known checkpoint. Persist offsets together with the corresponding window state so restart cannot double-count arrivals.

## 8. Interview questions and answers

### 1. How does a sliding window differ from two pointers?

A sliding window uses two boundaries plus a fact about their contiguous interior. Two pointers also cover other traversals, such as reading a palindrome from opposite ends or merging two sorted sequences. I choose a movement rule by explaining what each move eliminates.

### 2. Why can charAt fail on emoji?

It reads one UTF-16 unit. Two different supplementary code points can share a high surrogate. A set of char values can therefore report a duplicate where the code points differ. I use integer code points and advance by their UTF-16 widths.

### 3. Does a code-point solution count what a user sees?

Sometimes. A combining sequence or a joined emoji can form one extended grapheme cluster. For a cursor or truncation feature I would clarify the required segmentation and test it against product examples. Display width is yet another property.

### 4. Why is an if sometimes enough to shrink and sometimes a while necessary?

A fixed-width window grows by exactly one event, so a single eviction restores its width. With a membership set, a duplicate can lie several positions inside the window. Remove until the duplicate disappears or jump directly using its last position.

### 5. Can the last-seen map keep obsolete positions?

Yes. Compare the previous end boundary with the current left boundary. A previous occurrence outside the current interval cannot constrain it. Keeping stale entries trades memory for simpler updates.

### 6. Why does the longest solution update after repair while minimum cover updates before removal?

For longest unique, the extended candidate may be invalid until the duplicate is removed. For minimum cover, the valid candidate can become invalid on the very next removal. In both algorithms the saved answer must satisfy the contract at the instant it is recorded.

### 7. Can a set solve minimum cover?

Only when the request has no multiplicity and we also know when the final copy of a required symbol leaves. A target set alone loses that information. With target AA and source A, simple membership gives a false match.

### 8. How do you return the earliest of equally good answers?

Traverse endpoints in ascending order and replace the best only on strict improvement. For equal lengths measured in the same units, a later end implies a later start. If the tie rule is lexicographic, comparing candidate contents may change the time bound.

### 9. Is a map over Unicode constant space?

With a fixed finite alphabet it has a fixed theoretical upper bound. O(min(n, alphabet size)) describes growth more usefully for real input. Once keys become arbitrary tokens or grapheme strings, a bound on entry count also needs a bound on retained key size.

### 10. Can the longest-unique solution work on a stream?

For the length and offsets, yes. Keep last-seen boundaries and the best interval. Use counters sized for the stream. Returning the actual winning text also needs replayable input or retained content. Repeatedly copying the growing winner can make an otherwise linear scan quadratic.

## 9. Production scenarios

### 1. An API highlights the wrong word only when emoji precede it. How would you isolate the fault?

Trace `😀cat` end to end. The c starts at code-point index 1, UTF-16 offset 2 and UTF-8 byte offset 4. Compare the producer's and consumer's documented units and confirm they use the same text revision. Convert once at the boundary, add a round-trip test and reject stale ranges.

### 2. Search finds a normalized match but highlighting fails on accented text. What should change?

Check whether normalization changed length or reordered marks. For a normalized display, search and highlight that same representation. If the original spelling must remain visible, retain a mapping from transformed spans to original spans during processing. A single constant offset correction cannot account for multiple compositions.

### 3. The gateway now wants the worst five minutes instead of the worst 300 attempts. Can the old algorithm stay?

Only with a guaranteed fixed event rate and compatible boundaries. For ordered timestamps, define a window such as (t − 5 minutes,t], enqueue arrivals and remove events at or before the cutoff. Track both failures and total attempts if the metric is a rate. Specify a minimum sample size and a policy for late events. Memory follows event volume within the horizon.

### 4. A worker pool scans a large document in chunks and returns the best local answer. Is this safe?

Split `ab` and `cd` between workers. The local maximum is two and the global maximum is four. Prefer an ordered scan carrying the last-seen state. Independent chunks require a proven merge rule or a justified overlap bound. If exact replay becomes impossible after a missing chunk, flag the result as incomplete.

## 10. Solved problems

All three programs compare exact code points, preserve case and punctuation, and reject null with NullPointerException. None normalizes input. Sample offsets always address the supplied Java String. Each solution returns constant-size metadata or a boolean. The direct enumeration versions used for comparison appear in WindowCheck.java.

### 10.1 Palindrome.java — compare without allocating a reversal

**Problem.** Decide whether the code-point sequence reads identically in both directions. Empty input is a palindrome. `😀a😀` returns true and `Aa` returns false.

A direct solution builds an int array and compares mirrored positions. The array costs O(n) space. Use two aligned UTF-16 boundaries to avoid that allocation.

```java
import java.util.Objects;

public class Palindrome {
    public static boolean test(String s) {
        Objects.requireNonNull(s);
        int left = 0, right = s.length();
        while (left < right) {
            int first = s.codePointAt(left);
            int last = s.codePointBefore(right);
            if (first != last) return false;
            left += Character.charCount(first);
            right -= Character.charCount(last);
        }
        return true;
    }

    public static void main(String[] args) {
        if (!test("") || !test("😀") || !test("😀a😀") || !test("abba")
                || test("Aa") || test("😀😁") || test("ab")) {
            throw new AssertionError();
        }
        System.out.println("Palindrome OK");
    }
}
```

**Walkthrough.** For `😀a😀`, [0,5) becomes [2,3) after the two emoji match. Both reads now identify a. The boundaries cross after that comparison and the loop ends. Every removed pair matched and every mismatch would have returned false. Worst-case Θ(n) time, best-case O(1) for an immediate mismatch and O(1) auxiliary space.

**Follow-up.** If punctuation should be ignored, skip excluded symbols independently at both ends and recheck the boundaries before comparing. Define whether marks are excluded and whether case folding can expand a symbol. The exact solution above intentionally keeps punctuation significant.

### 10.2 UniqueSpan.java — longest substring without repeated code points

**Problem.** Return the earliest longest unique substring as UTF-16 boundaries and a code-point length. Empty input returns [0,0) with length zero. For `A😀B😀C`, return [0,4) with length three.

A direct search grows a fresh set from every start until the first repetition. It can do quadratic work on distinct input. Keep the boundary after each last occurrence so one lookup can skip every invalid start.

```java
import java.util.HashMap;
import java.util.Objects;

public class UniqueSpan {
    private record Boundary(int points, int offset) {}
    public record Span(int start, int end, int lengthInPoints) {}

    public static Span find(String s) {
        Objects.requireNonNull(s);
        var last = new HashMap<Integer, Boundary>();
        Boundary left = new Boundary(0, 0);
        Span best = new Span(0, 0, 0);
        int end = 0, points = 0;
        while (end < s.length()) {
            int cp = s.codePointAt(end);
            end += Character.charCount(cp);
            points++;
            Boundary previous = last.put(cp, new Boundary(points, end));
            if (previous != null && previous.points() > left.points()) {
                left = previous;
            }
            int length = points - left.points();
            if (length > best.lengthInPoints()) {
                best = new Span(left.offset(), end, length);
            }
        }
        return best;
    }

    public static void main(String[] args) {
        String s = "A😀B😀C";
        Span result = find(s);
        if (!result.equals(new Span(0, 4, 3))
                || !s.substring(result.start(), result.end()).equals("A😀B")
                || !find("abba").equals(new Span(0, 2, 2))
                || !find("😀😀ab").equals(new Span(2, 6, 3))
                || !find("").equals(new Span(0, 0, 0))
                || !find("abb😀").equals(new Span(0, 2, 2))) {
            throw new AssertionError();
        }
        System.out.println("UniqueSpan OK");
    }
}
```

**Walkthrough.** After `A😀B`, the previous emoji boundary is (2 points, offset 3). The next emoji advances left to that boundary. The valid suffix is now `B😀`. Adding C yields a tie, so the first answer survives. In `abb😀`, the later `b😀` occupies more UTF-16 units than `ab` but ties in code points.

**Proof.** Before each insertion the active suffix is unique. Only the incoming symbol can create a duplicate. Map.put returns its previous boundary. If inside the window, every earlier start still includes both copies. Moving just beyond the old copy removes the conflict and preserves every other symbol's uniqueness. Taking the longest such suffix across all ends yields the optimum.

Expected O(n) time and O(u) retained auxiliary space. The map never stores null values, so a null return from put unambiguously means first occurrence.

### 10.3 MinimumCover.java — shortest substring covering a multiset

**Problem.** Find the shortest source substring containing every target code point at least as many times as requested. Minimize code-point length, then prefer the earliest start. Return UTF-16 offsets. An empty target matches [0,0). An impossible request returns Optional.empty(). For `ADOBECODEBANC` and `ABC`, return [9,13), the text `BANC`.

A direct search checks candidate intervals in increasing length order. To avoid rebuilding counts, maintain only balances for target keys. Here we materialize source code points to simplify left and right movement. Convert the winning boundaries once.

```java
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;

public class MinimumCover {
    public record Span(int start, int end) {}

    public static Optional<Span> find(String source, String target) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        if (target.isEmpty()) return Optional.of(new Span(0, 0));
        var balance = new HashMap<Integer, Integer>();
        int missing = 0;
        for (int i = 0; i < target.length();) {
            int cp = target.codePointAt(i);
            balance.merge(cp, 1, Integer::sum);
            missing++;
            i += Character.charCount(cp);
        }
        int[] a = source.codePoints().toArray();
        int left = 0, bestStart = -1, bestLength = 0;
        for (int right = 0; right < a.length; right++) {
            Integer before = balance.get(a[right]);
            if (before != null) {
                if (before > 0) missing--;
                balance.put(a[right], before - 1);
            }
            while (missing == 0) {
                int length = right - left + 1;
                if (bestStart < 0 || length < bestLength) {
                    bestStart = left;
                    bestLength = length;
                }
                int outgoing = a[left++];
                Integer old = balance.get(outgoing);
                if (old != null) {
                    balance.put(outgoing, old + 1);
                    if (old == 0) missing++;
                }
            }
        }
        if (bestStart < 0) return Optional.empty();
        int start = source.offsetByCodePoints(0, bestStart);
        int end = source.offsetByCodePoints(start, bestLength);
        return Optional.of(new Span(start, end));
    }

    public static void main(String[] args) {
        if (!find("ADOBECODEBANC", "ABC").orElseThrow().equals(new Span(9, 13))
                || !find("AAAB", "AAB").orElseThrow().equals(new Span(1, 4))
                || !find("A😀BxxAxB", "AB").orElseThrow().equals(new Span(0, 4))
                || !find("", "").orElseThrow().equals(new Span(0, 0))
                || find("A", "AA").isPresent() || find("", "x").isPresent()) {
            throw new AssertionError();
        }
        System.out.println("MinimumCover OK");
    }
}
```

**Walkthrough.** For source `AAAB` and target `AAB`, missing starts at three. The first two As reduce it to one. The third creates a surplus, so missing stays one. B completes the request. Record `AAAB`, remove a surplus A and record `AAB`. Removing the next A makes the window invalid. In the code, right is an inclusive array index, hence the +1 when measuring the current window. Returned end offsets are exclusive.

**Proof.** The balance invariant tracks exactly the outstanding occurrences. When missing is zero, each removed start has already produced a valid candidate and keeping that start for a later end could only increase its length. Once missing becomes positive, shrinking further cannot restore coverage. Advancing the end is then necessary. The empty-target branch prevents unbounded shrinking on a condition that would always be true.

Expected O(n + m) time including final offset conversion. Auxiliary space is O(n + d) for the array and d distinct target keys. To reduce it to O(d), walk the original text using separate UTF-16 offsets for insertion and eviction, updating a code-point length counter on each move.

### WindowCheck.java — test the proofs against independent searches

The harness generates every string of zero through five symbols over a, b and 😀, and every target of zero through three symbols over the same alphabet. It checks palindrome recognition, the entire unique result and exact minimum-cover offsets. The reference cover test consumes one source occurrence per requested symbol. This deliberately avoids the optimized balance rule.

```java
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

public class WindowCheck {
    static List<String> words(int limit) {
        var all = new ArrayList<String>();
        all.add("");
        int first = 0;
        for (int depth = 0; depth < limit; depth++) {
            int end = all.size();
            for (int i = first; i < end; i++) {
                for (String token : List.of("a", "b", "😀")) {
                    all.add(all.get(i) + token);
                }
            }
            first = end;
        }
        return all;
    }

    static boolean palindrome(int[] a) {
        int[] reverse = new int[a.length];
        for (int i = 0; i < a.length; i++) reverse[a.length - 1 - i] = a[i];
        return Arrays.equals(a, reverse);
    }

    static int offset(int[] a, int end) {
        return new String(a, 0, end).length();
    }

    static UniqueSpan.Span unique(int[] a) {
        int start = 0, length = 0;
        for (int i = 0; i < a.length; i++) {
            var seen = new HashSet<Integer>();
            for (int j = i; j < a.length && seen.add(a[j]); j++) {
                if (j + 1 - i > length) {
                    start = i;
                    length = j + 1 - i;
                }
            }
        }
        return new UniqueSpan.Span(offset(a, start), offset(a, start + length), length);
    }

    static boolean covers(int[] a, int start, int size, int[] need) {
        boolean[] used = new boolean[size];
        for (int cp : need) {
            int i = 0;
            while (i < size && (used[i] || a[start + i] != cp)) i++;
            if (i == size) return false;
            used[i] = true;
        }
        return true;
    }

    static Optional<MinimumCover.Span> cover(int[] a, int[] need) {
        for (int size = need.length; size <= a.length; size++) {
            for (int i = 0; i + size <= a.length; i++) {
                if (covers(a, i, size, need)) {
                    return Optional.of(new MinimumCover.Span(
                            offset(a, i), offset(a, i + size)));
                }
            }
        }
        return Optional.empty();
    }

    public static void main(String[] args) {
        for (Runnable action : new Runnable[]{() -> Palindrome.test(null),
                () -> UniqueSpan.find(null), () -> MinimumCover.find(null, ""),
                () -> MinimumCover.find("", null)}) {
            try {
                action.run();
                throw new AssertionError("Accepted null");
            } catch (NullPointerException expected) {
                // Required by the input contract.
            }
        }
        var sources = words(5);
        var targets = words(3);
        int cases = 0;
        for (String s : sources) {
            int[] a = s.codePoints().toArray();
            if (palindrome(a) != Palindrome.test(s) || !unique(a).equals(UniqueSpan.find(s))) {
                throw new AssertionError("source=" + s);
            }
            for (String t : targets) {
                if (!cover(a, t.codePoints().toArray()).equals(MinimumCover.find(s, t))) {
                    throw new AssertionError("source=" + s + " target=" + t);
                }
                cases++;
            }
        }
        System.out.println(sources.size() + " sources, " + cases + " cover cases OK");
    }
}
```

Compile and run the solved problems and harness together.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Palindrome.java UniqueSpan.java MinimumCover.java WindowCheck.java
java Palindrome
java UniqueSpan
java MinimumCover
java WindowCheck
```

Expected output

```text
Palindrome OK
UniqueSpan OK
MinimumCover OK
364 sources, 14560 cover cases OK
```

The bounded enumeration tests every combination within its alphabet and lengths. It does not establish correctness for every Unicode sequence. Keep separate tests for normalization, malformed inputs and segmentation whenever those behaviors form part of the application contract.

## 11. Quick revision

| Prompt | Invariant to say aloud | Trap |
|---|---|---|
| Palindrome | All removed mirror pairs matched | Splitting a surrogate pair |
| Fixed k events | Count describes exactly the active events | Recording a partial first window |
| Longest unique | Left is the earliest valid start for this end | Moving left backward on a stale occurrence |
| Minimum cover | Missing is the number of outstanding occurrences | Removing a necessary symbol before saving the answer |
| Return a Java slice | Offsets address the same String in UTF-16 units | Using code-point length as an end offset |

**Opening question.** “What counts as one symbol, what defines equality, and which units should I return?”

**Proof.** “For every start I discard, I can show either that it stays invalid as the end advances or that I already saved its shortest valid candidate.”

**Complexity.** “Each boundary only advances. I account separately for map operations, conversion to code points and producing the final output.”

## 12. References

- [Java 25 String](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/String.html) documents UTF-16 indexing, codePointAt, codePointBefore, offsetByCodePoints and substring.
- [Java 25 Character](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Character.html) defines surrogate pairs and charCount. [Normalizer](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/text/Normalizer.html) describes canonical and compatibility forms.
- [Java 25 Pattern](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/regex/Pattern.html) documents the extended grapheme cluster matcher `\X`. [HashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/HashMap.html) describes performance assumptions and the return value of put.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C01 — Complexity, arrays and hashing](C01-complexity-arrays-and-hashing.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C02 generated.** Next is **C03 — Linked lists, stacks and queues** (P0). Use `NEXT` to generate C03 or `READ AND NEXT` to confirm C02 as read and generate C03.

**Verification.** The six listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All six ran successfully, including the bounded differential checks. Time and space bounds are analytical. No production load test was run.
