# C07 — Java Streams coding and SQL-style aggregation

## 1. Metadata and learning objectives

**Volume C · Coding interview patterns · P0 · Java 25 LTS**

- **Background** · A06 introduces Streams, C01 covers frequency maps and C04 develops ranking and tie-breaking. This chapter defines the complete reporting contract before choosing an implementation.
- **Environment** · JDK 25, standard library, UTF-8 source, no preview features. Seven Java listings share one directory. The SQL lab uses SQLite with window functions and runs independently of Java.
- **Goals** · Translate a reporting question into grouping and ranking operations, preserve meaningful nulls, distinguish retries from salary ties, implement a mergeable collector and verify Java results against SQL.

[Reporting contract](#2-executive-overview) · [Streams and SQL](#3-fundamentals) · [Ranking mechanics](#4-internal-mechanics) · [Sample data](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

“Find the second-highest salary in each department.” Engineering has salaries of 120000, 120000, 90000, 90000 and 70000 in minor currency units. What is the answer?

| Interpretation | Engineering answer |
|---|---|
| Second employee after sorting by salary descending and ID ascending | Employee 102 at 120000 |
| Second distinct salary | 90000 |
| All employees at the second distinct salary | Employees 103 and 104 |
| Employees with competition rank 2 | Nobody. Two employees share rank 1 and the next rank is 3 |

One word changes the algorithm. **Rank the thing the caller wants to distinguish.** For salary levels, employees earning the same amount are peers. Employee IDs are useful for presentation but adding ID to the salary ranking key splits those peers.

We will build a report for one tenant, one snapshot, one currency and one pay period. All names and figures are synthetic. The department catalog contains ENG, OPS, QA and SALES.

- A positive employee ID identifies one employee within this snapshot. Collapse exact replay rows. Reject conflicting rows for the same ID because the data supplies no revision order.
- Department is required and must exist in the catalog. A nullable Long stores salary in minor units. Null means unknown. Zero is a known salary. Reject negative values for this exercise.
- Count every canonical employee once in headcount. Count only known salaries in paidCount, including zero. This field measures salary availability, not payment settlement.
- Report the two highest **distinct known salaries** and every employee at each level. Preserve departments with no eligible salaries and departments with no employees.
- Return missing salary levels explicitly. Sort departments by code and tied employees by ascending ID. Avoid relying on input order.

The resulting report is the acceptance test for the chapter. A dash denotes absence.

| Department | Headcount | Known salaries | Highest | Second | IDs at highest | IDs at second |
|---|---:|---:|---:|---:|---|---|
| ENG | 6 | 5 | 120000 | 90000 | 101, 102 | 103, 104 |
| OPS | 0 | 0 | — | — | — | — |
| QA | 1 | 0 | — | — | — | — |
| SALES | 2 | 2 | 0 | — | 301, 302 | — |

OPS and QA have identical salary levels but different headcounts. SALES demonstrates why returning zero for an absent salary would corrupt the report.

## 3. Fundamentals

### 3.1 Establish the input grain

The **grain** is what one row represents. A raw delivery row, a canonical employee, an employee-month and one distinct salary level are different units. Label the grain after every operation.

```text
10 delivery rows
    ↓ validate and collapse an exact replay by employee ID
 9 canonical employees
    ├─ count by department                         → 3 observed departments
    ├─ retain known salaries                       → 7 employees
    │    ├─ distinct (department, salary)          → 4 levels
    │    └─ retain top two levels per department   → 6 employees
    └─ join aggregates to department catalog       → 4 report rows
```

Employee 101 appears twice in the input. Employees 101 and 102 both earn 120000. The first pair is a replay. The second pair is a tie. Removing duplicate salaries before counting employees would collapse valid people. Removing only duplicate rows after a one-to-many join can obscure a faulty join condition.

For a historical report, ID alone may be insufficient. If a worker is allowed several contracts, use the actual reporting key, such as tenant, period, employee and contract. If a feed includes corrections, specify how a later revision supersedes an earlier one before calculating the ranking.

### 3.2 Map SQL operations to Java deliberately

| Question | Java operation | SQL operation |
|---|---|---|
| Which source rows qualify? | `filter(predicate)` before grouping | WHERE |
| Which fields matter? | `map` to a scalar or record | SELECT expressions |
| What defines a group? | `groupingBy(classifier, downstream)` | GROUP BY |
| How many rows? | `counting()` | COUNT(*) before an outer join |
| How many known salaries? | `filtering(hasSalary, counting())` downstream | COUNT(salary_minor) |
| Which complete groups qualify? | Filter collected entries | HAVING |
| What are the distinct levels per group? | Map to salary within each department, then distinct | SELECT DISTINCT department, salary_minor |
| How do I keep all peers? | Compute levels and revisit employee rows | DENSE_RANK over a partition |
| How do I include absent groups? | Iterate the department catalog | LEFT JOIN from the catalog |
| What determines presentation? | Explicit comparator or sorted map | Final ORDER BY |

A group reduction produces one result per key. A window function can annotate each employee while preserving row identity. A group maximum alone cannot recover who earned it. Joining the maximum back to the original rows or filtering by the computed level restores the employees and their ties.

### 3.3 Stream execution and collector responsibilities

A pipeline has a source, zero or more intermediate operations and a terminal operation. Intermediate operations are lazy. A terminal operation such as collect drives evaluation. A stream is single-use. For a two-pass algorithm, create two streams from a replayable snapshot or arrange for the data to be read again consistently.

A collector describes a mutable reduction. It has three type parameters, input T, accumulation state A and result R.

| Part | Responsibility in a top-two collector |
|---|---|
| Supplier | Create an independent empty accumulator |
| Accumulator | Incorporate one salary while retaining at most two distinct levels |
| Combiner | Merge two partial summaries without losing a valid candidate |
| Finisher | Publish an immutable result |
| Characteristics | Declare only properties the implementation actually satisfies |

In a normal non-concurrent parallel reduction, separate partial containers can be populated independently and merged. A mutable object shared by every supplier invocation breaks that model. A shared external HashMap updated inside parallel forEach has a different and unsafe concurrency contract.

A pipeline can be correct without being cheaper than a loop. Sorting, boxing, building intermediate lists and merging partial maps all cost work. Keep the data transformations visible enough to explain how much state survives each step.

### 3.4 Null, zero and missing groups

Compare three possible departments.

| Input salaries | Headcount | COUNT(salary) | Maximum |
|---|---:|---:|---|
| No employees | 0 | 0 | Missing |
| [null] | 1 | 0 | Missing |
| [0, null] | 2 | 1 | 0 |

Upstream filtering removes whole rows before the classifier sees them. A group containing only unknown salaries can vanish. A downstream filtering collector runs after the group exists, so that group can produce a count of zero. Neither operation invents a department with no input rows. Only the catalog supplies OPS.

Avoid depending on a grouping classifier returning null. This example rejects missing departments at ingestion. If a business report requires an unassigned group, model that category explicitly and avoid a placeholder that can collide with a real code.

A primitive long cannot express unknown. This chapter uses nullable Long on input and OptionalLong for absent computed levels. Filter unknown salaries before unboxing. An absent second salary is a normal result for a department with one distinct level.

### 3.5 Equality and numeric representation

Stream.distinct uses object equality. A record's generated equality compares its components. Distinct employees remain distinct even if they share a salary. To deduplicate levels, first project to the salary value inside the correct department. Calling distinct on a stream of all salary values globally would also erase department identity.

For decimal data, `new BigDecimal("10.0")` and `new BigDecimal("10.00")` compare numerically as equal but differ under equals. A HashSet can retain both while a TreeSet using natural ordering can collapse them. Decide what the database considers equal. Normalize to the agreed scale with explicit rounding rules or use exact integer minor units where the domain permits.

When sums enter the report, avoid assuming a long total fits just because each salary fits. Use checked arithmetic or an exact wider type when necessary. For a mean, merge sums and counts and divide once at the agreed precision. Averaging per-department averages without weighting changes the result.

## 4. Internal mechanics

### 4.1 Trace three rankings

For Engineering, exclude the unknown salary before ranking. Use ID only to resolve the order of individual rows for ROW_NUMBER. Use salary alone to define peers for the other two columns.

| Employee ID | Salary | ROW_NUMBER | RANK | DENSE_RANK |
|---:|---:|---:|---:|---:|
| 101 | 120000 | 1 | 1 | 1 |
| 102 | 120000 | 2 | 1 | 1 |
| 103 | 90000 | 3 | 3 | 2 |
| 104 | 90000 | 4 | 3 | 2 |
| 105 | 70000 | 5 | 5 | 3 |

- ROW_NUMBER assigns a separate position to every row. A unique final ordering key makes the assignment deterministic.
- RANK gives peers the same position and leaves gaps after ties.
- DENSE_RANK counts distinct ordering keys. It places the second salary level at 2 however many people tie at the top.

The Java equivalent of taking the second row is sorting employees and skipping one. The equivalent of taking the second distinct level is projecting to salary, removing duplicate values, sorting descending and skipping one **within each department**. Neither method alone returns all employees at that level.

### 4.2 Retain two values without sorting

Maintain a highest and second-highest value. Empty slots have explicit absence. For each known salary x, apply the following rules in order.

1. If highest is absent or x exceeds it, move the previous highest to second and store x as highest.
2. Otherwise, if x is strictly less than highest and exceeds the current second or fills an empty second slot, store x as second.
3. Ignore repeated highest values, repeated second values and smaller observations.

| Salary observed | Highest | Second | Reason |
|---:|---:|---:|---|
| 90000 | 90000 | — | First known salary |
| 70000 | 90000 | 70000 | First lower level |
| 90000 | 90000 | 70000 | Tie at the top |
| 120000 | 120000 | 90000 | Promote and shift |
| 120000 | 120000 | 90000 | Preserve the second distinct value |
| 90000 | 120000 | 90000 | Tie at second |

**Invariant.** After every prefix, the two occupied slots contain exactly the greatest two distinct known values seen so far. The second value, if present, is strictly lower than the first. A new maximum pushes the previous maximum down. A smaller salary can only affect second. An equal maximum cannot create a new level.

### 4.3 Why two partial summaries are enough

Let T(S) retain the greatest two distinct values in S. Consider a value discarded from partial input A. At least two distinct values in A outrank it. Both still exist in the union with B, so that discarded value can never be in the union's top two.

```text
T(A ∪ B) = T(T(A) ∪ T(B))

A = [120000, 90000, 70000]   T(A) = [120000, 90000]
B = [120000, 110000]         T(B) = [120000, 110000]
Combined                            [120000, 110000]
```

The summary of an empty input acts as an identity. Applying the equality repeatedly shows that different parenthesizations yield the same final values. A combiner that inspects only each side's maximum fails in this example because both maxima are equal. Each side's second candidate matters.

The proof concerns levels. If the request changes to all tied employees, a summary of two numbers cannot recover their identities. Either retain the matching groups during accumulation or make a second pass over the same snapshot.

### 4.4 Counts and ranking need different input filters

A common implementation filters out every row with a missing salary, calculates ranks and then counts employees from the ranked relation. That reports five employees for ENG and loses QA entirely. Filtering again to rank ≤ 2 loses employee 105 as well. The correct ENG headcount is six.

Branch after canonicalization. Compute headcount and known-salary count on all canonical employees. Compute salary ranks on known values. Bring those results together using department keys. If the rank result still contains one row per employee, aggregate it to department grain before joining to a department-level count that will later be summed.

## 5. Implementation

Save the Java blocks in one directory using their public class names. The first two files establish the shared data contract and group counts.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror PayData.java DeptCounts.java
java PayData
java DeptCounts
```

### 5.1 PayData.java — validate and canonicalize a snapshot

The class centralizes the catalog, example rows and result types. The map key is the employee ID. A duplicate row is harmless only if the entire employee record agrees. An arbitrary first-wins policy would conceal a correction or a cross-department conflict.

```java
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Collectors;

public class PayData {
    public static final Set<String> DEPARTMENTS = Set.of("ENG", "OPS", "QA", "SALES");

    public record Employee(long id, String dept, Long salary) {
        public Employee {
            Objects.requireNonNull(dept);
            if (id <= 0 || !DEPARTMENTS.contains(dept) || (salary != null && salary < 0)) {
                throw new IllegalArgumentException("invalid employee");
            }
        }
    }

    public record Levels(OptionalLong first, OptionalLong second) {
        public Levels {
            Objects.requireNonNull(first);
            Objects.requireNonNull(second);
            if (second.isPresent() && (first.isEmpty()
                    || second.getAsLong() >= first.getAsLong())) {
                throw new IllegalArgumentException("invalid levels");
            }
        }

        static Levels of(Long first, Long second) {
            return new Levels(first == null ? OptionalLong.empty() : OptionalLong.of(first),
                              second == null ? OptionalLong.empty() : OptionalLong.of(second));
        }
    }

    public static final Levels EMPTY = Levels.of(null, null);

    public static List<Employee> sample() {
        return List.of(new Employee(103, "ENG", 90000L),
                       new Employee(105, "ENG", 70000L),
                       new Employee(101, "ENG", 120000L),
                       new Employee(106, "ENG", null),
                       new Employee(104, "ENG", 90000L),
                       new Employee(102, "ENG", 120000L),
                       new Employee(101, "ENG", 120000L),
                       new Employee(201, "QA", null),
                       new Employee(302, "SALES", 0L),
                       new Employee(301, "SALES", 0L));
    }

    public static List<Employee> canonical(List<Employee> raw) {
        var byId = raw.stream().collect(Collectors.toMap(
                Employee::id, e -> e,
                (a, b) -> {
                    if (!a.equals(b)) throw new IllegalArgumentException("conflicting ID");
                    return a;
                }, LinkedHashMap::new));
        return List.copyOf(byId.values());
    }

    public static void main(String[] args) {
        var rows = canonical(sample());
        if (rows.size() != 9 || rows.stream().filter(e -> e.salary() != null).count() != 7) {
            throw new AssertionError();
        }
        System.out.println("PayData OK");
    }
}
```

Expected output is `PayData OK`. LinkedHashMap preserves first encounter order for this sequential reduction. The report later specifies its own presentation order. The returned list and its immutable records provide a stable source for repeated traversals. Null elements fail during key extraction. For r raw rows and n unique employees, expected processing time is O(r) with well-distributed bounded-cost keys and O(n) storage.

### 5.2 DeptCounts.java — count all rows and known salaries

The following code expects canonical employees. The downstream teeing collector feeds each employee into two reductions and combines their final counts into a record. A TreeMap provides ascending code order. The loop gives an independent version with the same contract.

```java
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class DeptCounts {
    public record Counts(long headcount, long paidCount) {}
    private static final Counts ZERO = new Counts(0, 0);

    public static Map<String, Counts> streams(List<PayData.Employee> rows) {
        var counts = rows.stream().collect(Collectors.groupingBy(
                PayData.Employee::dept, TreeMap::new,
                Collectors.teeing(
                        Collectors.counting(),
                        Collectors.filtering(e -> e.salary() != null, Collectors.counting()),
                        Counts::new)));
        PayData.DEPARTMENTS.forEach(d -> counts.putIfAbsent(d, ZERO));
        return counts;
    }

    public static Map<String, Counts> loop(List<PayData.Employee> rows) {
        var counts = new TreeMap<String, Counts>();
        PayData.DEPARTMENTS.forEach(d -> counts.put(d, ZERO));
        for (var e : rows) {
            Counts old = counts.get(e.dept());
            counts.put(e.dept(), new Counts(old.headcount() + 1,
                    old.paidCount() + (e.salary() == null ? 0 : 1)));
        }
        return counts;
    }

    public static void main(String[] args) {
        var rows = PayData.canonical(PayData.sample());
        var report = streams(rows);
        if (!report.equals(loop(rows))
                || !report.get("ENG").equals(new Counts(6, 5))
                || !report.get("QA").equals(new Counts(1, 0))
                || !report.get("OPS").equals(ZERO)
                || !report.get("SALES").equals(new Counts(2, 2))) {
            throw new AssertionError();
        }
        System.out.println("DeptCounts OK");
    }
}
```

Expected output is `DeptCounts OK`. QA reaches groupingBy before the salary filter, so its headcount is one. OPS enters only during catalog completion. With d catalog entries, the sequential TreeMap implementations cost O((n + d) log(d + 1)) time for bounded-cost codes and O(d) retained group state. The loop creates a new immutable count record for each update. A mutable per-group accumulator can reduce allocation in a hot path.

### 5.3 SQL lab — reproduce the report in SQLite

Save the three SQL blocks below in order as `payroll.sql`. Run them in an empty in-memory database. The SQLite shell command is `sqlite3 -bail -header -column ":memory:" ".read payroll.sql"`. Alternatively, execute the setup as a script and the two SELECT statements separately on the same Python sqlite3 connection. The verification used SQLite 3.45.3 through Python.

**Setup.** The raw table accepts identical deliveries. SELECT DISTINCT removes exact duplicate triples. Inserting the remaining rows into a primary-key table rejects conflicting rows for the same employee. Stop on any error and roll back a failed import. Use a fresh connection for each run.

```sql
PRAGMA foreign_keys = ON;
BEGIN;
CREATE TABLE department (
    code TEXT PRIMARY KEY NOT NULL
);
CREATE TABLE delivery (
    employee_id INTEGER NOT NULL CHECK (employee_id > 0),
    dept TEXT NOT NULL REFERENCES department(code),
    salary_minor INTEGER CHECK (salary_minor IS NULL OR salary_minor >= 0)
);
CREATE TABLE employee (
    employee_id INTEGER PRIMARY KEY CHECK (employee_id > 0),
    dept TEXT NOT NULL REFERENCES department(code),
    salary_minor INTEGER CHECK (salary_minor IS NULL OR salary_minor >= 0)
);

INSERT INTO department VALUES ('ENG'), ('OPS'), ('QA'), ('SALES');
INSERT INTO delivery VALUES
    (103, 'ENG', 90000), (105, 'ENG', 70000), (101, 'ENG', 120000),
    (106, 'ENG', NULL), (104, 'ENG', 90000), (102, 'ENG', 120000),
    (101, 'ENG', 120000), (201, 'QA', NULL),
    (302, 'SALES', 0), (301, 'SALES', 0);

INSERT INTO employee (employee_id, dept, salary_minor)
SELECT DISTINCT employee_id, dept, salary_minor FROM delivery;

CREATE VIEW ranked AS
SELECT employee_id, dept, salary_minor,
       DENSE_RANK() OVER (
           PARTITION BY dept ORDER BY salary_minor DESC
       ) AS salary_level
FROM employee
WHERE salary_minor IS NOT NULL;
COMMIT;
```

**Query 1 — department summary.** Count the non-null employee ID on the left join. COUNT(*) there would count OPS's null-extended placeholder as one employee. Aggregate ranks before joining to counts so ties cannot multiply the headcount.

```sql
WITH counts AS (
    SELECT d.code, COUNT(e.employee_id) AS headcount,
           COUNT(e.salary_minor) AS paid_count
    FROM department AS d
    LEFT JOIN employee AS e ON e.dept = d.code
    GROUP BY d.code
), levels AS (
    SELECT dept,
           MAX(CASE WHEN salary_level = 1 THEN salary_minor END) AS highest,
           MAX(CASE WHEN salary_level = 2 THEN salary_minor END) AS second_highest
    FROM ranked
    GROUP BY dept
)
SELECT c.code, c.headcount, c.paid_count, l.highest, l.second_highest
FROM counts AS c
LEFT JOIN levels AS l ON l.dept = c.code
ORDER BY c.code;
```

Expected rows, with missing values shown as NULL

```text
ENG    6  5  120000  90000
OPS    0  0  NULL    NULL
QA     1  0  NULL    NULL
SALES  2  2  0       NULL
```

**Query 2 — employee detail.** Apply the rank predicate outside the window computation. Order peers by employee ID only in the final presentation.

```sql
SELECT dept, salary_level, employee_id, salary_minor
FROM ranked
WHERE salary_level <= 2
ORDER BY dept, salary_level, employee_id;
```

Expected rows

```text
ENG    1  101  120000
ENG    1  102  120000
ENG    2  103   90000
ENG    2  104   90000
SALES  1  301       0
SALES  1  302       0
```

Use `salary_level = 2` when the interviewer wants only runners-up. The detail query deliberately emits no placeholder employees for OPS and QA. The summary preserves those departments.

**Dialect and data assumptions.** PRAGMA and the shell invocation are SQLite-specific. This lab supplies validated integer values. For a production import, explicitly validate type and range at ingestion, especially with SQLite's flexible typing. Choose column types wide enough for IDs and amounts in the target database. Confirm collation and transaction isolation. Filtering unknown salaries before ranking avoids relying on a dialect's default null placement. The view also avoids needing a dialect-specific post-window filtering clause.

## 6. Alternatives and trade-offs

Let n be canonical employees, d catalog departments, u distinct known (department, salary) pairs, z returned employee rows and uᵢ the number of levels in department i. Assume bounded-cost comparisons. Hash-based operations use expected costs with well-distributed keys. All Java alternatives below start from the same canonical input, whose storage is separate.

| Approach | Time for salary levels or detail | Working storage and trade-off |
|---|---|---|
| Group and sort distinct salaries | Expected O(n + Σ uᵢ log(uᵢ + 1) + d log(d + 1)) with hash grouping | Keeps distinct levels and copied sort data. Easy to generalize to more ranks |
| Imperative two-slot scan | Expected O(n + d log(d + 1)) with hash grouping and sorted output | O(d) working state. Direct control over updates |
| Sequential downstream two-slot collector | Same asymptotic bound as the loop with hash grouping | O(d) working state. Combiner needs a correctness argument |
| Second pass for tied employees | Expected O(n + z log(z + 1)) with hash lookup or a fixed catalog | O(z) for materialized detail and ordering. Requires a replayable snapshot |
| Window function in the database | Depends on the plan, indexes, partition sizes and available sort memory | Avoids transferring all source rows to the JVM when only results are needed |

If a single group has a million employees tied at the maximum, the two-level summary stays small while an all-winners report must return at least a million identities. Exposing only two salary values and exposing everyone who earns them have different output lower bounds.

**Java 8 comparison.** Streams, groupingBy, counting, mapping and Collector.of exist in Java 8. Downstream filtering arrived in Java 9 and teeing in Java 12. A Java 8 implementation can use the imperative counter or a custom accumulator. Replace records with immutable classes, var with explicit types, List.copyOf and List.of with suitable defensive copies and factories, OptionalLong.isEmpty with a presence check, and Stream.toList with an appropriate collector. Java 21 supports the main reporting APIs shown here. The verification targets Java 25.

## 7. Production considerations

1. **Control access before aggregation.** Filter by authorized tenant and reporting scope before constructing groups. A department name alone need not be globally unique. Salary details and small groups can reveal individual compensation. Apply the report's access and disclosure rules to exports as well as interactive views.
2. **Keep both passes consistent.** A salary correction between the levels query and the employees query can produce a winning salary with no matching employee. Use a coherent snapshot or one query. Include the period, currency, tenant and revision in cache keys. Recheck the same revision when investigating discrepancies.
3. **Track the grain after joins.** If an employee appears once per skill or assignment, joining those rows before a salary sum multiplies the amount. Pre-aggregate the child relation or use an existence predicate. COUNT(DISTINCT employee_id) can repair one count while leaving a sum inflated. SUM(DISTINCT salary_minor) also collapses legitimate ties.
4. **Choose the execution location.** For database-resident data, inspect the query plan and rows transferred. An index beginning with department and salary may help the window ordering. Evaluate write cost, filters and actual plans before adding it. Avoid fetching an entire entity graph solely to generate a small grouped report.
5. **Avoid shared side effects.** Do not mutate a shared result map from a parallel lambda. The collector in §10.3 relies on independent accumulation containers. Parallel grouping can create several maps, one per partial reduction, and incurs merge costs. Measure with realistic group counts and skew.
6. **Monitor reconciliation without leaking payroll.** Track delivered, canonical, rejected, conflicting, unknown-salary and ranked row counts. The sum of department headcounts must equal the canonical population. Report anomalies with a protected audit reference. Avoid raw salaries or employee IDs in routine logs and metric labels.
7. **Handle failed imports explicitly.** Reject conflicting records before exposing the new report. Preserve a previous successful revision only if callers can see its freshness. A partially processed payroll snapshot can yield plausible but wrong ranks.

## 8. Interview questions and answers

### 1. What should you clarify before coding second-highest salary?

I ask whether the requirement is the second row, second distinct amount or everyone at that amount. Then I clarify the reporting period, unknown values, duplicate deliveries, departments with no known salaries and the representation of a missing second rank.

### 2. Why can sorted().skip(1) be wrong?

It skips one element. Two employees tied for first can leave the highest amount in the second row. For the second distinct level I project salaries and remove duplicates inside each department before selecting the second value. For two ranks a bounded scan also works.

### 3. What is the difference between groupingBy and toMap?

GroupingBy classifies rows and applies a downstream reduction to each group. The two-argument toMap expects a unique mapped key and fails on collisions. I use a merge function when the domain provides an explicit rule, such as accepting exact replays and rejecting conflicting employee data.

### 4. How do you preserve a group when no employee meets a predicate?

Use downstream filtering when the group has source rows and only some rows should count. To include groups absent from the source entirely, start from or complete against the department catalog. An SQL left join provides the analogous catalog-driven result.

### 5. Can maxBy return every employee tied for first?

It returns at most one selected element per reduction. If only one winner is allowed, I define a total order including a tie-breaker. To preserve all winners I compute the maximum salary per group and then select every matching employee from the same snapshot.

### 6. What is the difference between mapping and flatMapping downstream?

Mapping produces one downstream value per source element, such as a salary per employee. FlatMapping can emit zero or many values, such as every skill in each employee's skill list. Counting after flattening measures skill occurrences, so I keep employee headcount in a separate reduction.

### 7. Why does a parallel collector need a combiner if the sequential run passes?

Sequential execution may never merge partial results. A parallel run can partition the data arbitrarily. The combiner must agree with accumulating the combined input and preserve the empty identity. I test explicit partitions, repeated maxima across partitions and empty groups.

### 8. How do you get deterministic results from an unordered map?

I choose a defined output order, such as department code ascending, and sort the final keys or use a TreeMap. Within equal salary levels I order employee IDs independently. A sorted outer map does not impose an order on an inner set.

### 9. How would you compute a company-wide average from departmental summaries?

I need each department's sum and count of known salaries. Add the sums and counts separately and divide once, handling the zero-count case. A department of one employee and a department of a hundred employees should have different weights. Retaining only rounded group averages loses information.

### 10. When would you prefer an imperative loop over Streams?

When the algorithm has several coupled updates and a loop makes the invariant easier to see. For a conventional group and count, a downstream collector often expresses the intent directly. I compare the two against the same output contract and profile a realistic workload before claiming a speed advantage.

## 9. Production scenarios

### 1. QA vanished after adding a salary filter. How would you recover it?

Trace the rows before and after the filter. If all QA salaries are unknown, upstream filtering prevents its group from being created. Compute both counts on all canonical employees, filter only the ranking branch and complete the final map from the catalog. Add separate tests for QA and empty OPS.

### 2. Headcount doubled after an employee-skills join. Should you apply distinct?

Inspect the intended key first. One employee with two skills legitimately generates two joined rows. If skills are a qualification condition, use an existence check or deduplicate employee IDs before joining salary data. Reconcile both counts and totals against the canonical employee snapshot.

### 3. The database returns one runner-up and Java returns two. Which is correct?

Check whether the SQL uses ROW_NUMBER or includes employee ID in the DENSE_RANK ordering. Reproduce the ENG example. If the contract calls for everyone at the second distinct amount, both 103 and 104 must appear. Apply ID ordering outside the ranking window and confirm both systems use the same effective salary and revision.

### 4. The collector works locally but loses the second salary in production. What would you inspect?

Force a split with [120000,90000] on one side and [120000,110000] on the other. If the result has one level, the combiner may be discarding both second values. Verify supplier isolation, check merge direction and compare sequential, parallel and explicitly partitioned results with a sorted reference. Use the verified sequential implementation while correcting the defect.

## 10. Solved problems

Run each algorithm on canonical rows from PayData. The methods return sorted maps for presentation. Callers own the returned maps. Salary-level records are immutable. The last example returns a sorted list of employees and deliberately excludes absent levels.

### 10.1 SortedLevels.java — highest and second-highest distinct salaries with Streams

**Problem.** Produce one result per catalog department. Keep unknown salaries out of the ranking. Tied salaries consume one level. Return absent optionals when fewer than two levels exist.

A straightforward pipeline groups by department, collects known salaries into a set and sorts the distinct amounts within each group. This is a useful reference for a bounded top-two implementation.

```java
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class SortedLevels {
    private static PayData.Levels rank(Set<Long> amounts) {
        var top = amounts.stream().sorted(Comparator.reverseOrder()).limit(2).toList();
        return PayData.Levels.of(top.isEmpty() ? null : top.get(0),
                                 top.size() < 2 ? null : top.get(1));
    }

    public static Map<String, PayData.Levels> find(List<PayData.Employee> rows) {
        var grouped = rows.stream()
                .filter(e -> e.salary() != null)
                .collect(Collectors.groupingBy(PayData.Employee::dept, HashMap::new,
                        Collectors.mapping(PayData.Employee::salary, Collectors.toSet())));
        var result = new TreeMap<String, PayData.Levels>();
        for (String dept : PayData.DEPARTMENTS) {
            result.put(dept, rank(grouped.getOrDefault(dept, Set.of())));
        }
        return result;
    }

    public static void main(String[] args) {
        var report = find(PayData.canonical(PayData.sample()));
        if (!report.get("ENG").equals(PayData.Levels.of(120000L, 90000L))
                || !report.get("SALES").equals(PayData.Levels.of(0L, null))
                || !report.get("QA").equals(PayData.EMPTY)
                || !report.get("OPS").equals(PayData.EMPTY)) throw new AssertionError();
        System.out.println("SortedLevels OK");
    }
}
```

**Walkthrough.** Engineering's five known observations become three values in the set. Sorting gives 120000, 90000 and 70000. Only the first two are retained. SALES has a singleton set containing zero. OPS and QA both use the empty fallback for ranking. Their headcounts remain distinguishable in DeptCounts.

Every distinct known salary appears once in its group, so the first two descending values are the required levels. A limit after sorted does not generally avoid sorting the input. For ordinary hash dispersion the grouping pass is expected O(n), sorting costs O(Σ uᵢ log(uᵢ + 1)), and publishing the sorted map costs O(d log(d + 1)). Working space is O(u + d), with O(d) output.

### 10.2 LoopLevels.java — solve the same problem in one imperative pass

**Problem.** Keep only two candidate values per department even when every salary is different. Match the complete output of SortedLevels.

```java
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class LoopLevels {
    public static Map<String, PayData.Levels> find(List<PayData.Employee> rows) {
        var slots = new HashMap<String, Long[]>();
        for (String dept : PayData.DEPARTMENTS) slots.put(dept, new Long[2]);
        for (var employee : rows) {
            if (employee.salary() == null) continue;
            long x = employee.salary();
            Long[] pair = slots.get(employee.dept());
            if (pair[0] == null || x > pair[0]) {
                pair[1] = pair[0];
                pair[0] = x;
            } else if (x < pair[0] && (pair[1] == null || x > pair[1])) {
                pair[1] = x;
            }
        }
        var result = new TreeMap<String, PayData.Levels>();
        slots.forEach((dept, pair) -> result.put(dept, PayData.Levels.of(pair[0], pair[1])));
        return result;
    }

    public static void main(String[] args) {
        var rows = PayData.canonical(PayData.sample());
        if (!find(rows).equals(SortedLevels.find(rows))
                || !find(List.of()).get("ENG").equals(PayData.EMPTY)) {
            throw new AssertionError();
        }
        System.out.println("LoopLevels OK");
    }
}
```

The first known ENG salaries in delivery order are 90000, 70000 and 120000. After the third update the slots are [120000,90000]. A repeated 120000 satisfies neither branch. Primitive long comparisons give numeric ordering even for boxed amounts outside small wrapper caches.

The invariant from §4.2 holds separately in each department. Expected time is O(n + d log(d + 1)) including publication. Working and output space are each O(d). There are two slots per department, independent of the number of distinct salaries. The full canonicalization step still requires employee-level state if the feed can replay earlier IDs.

### 10.3 TopTwo.java — design a collector that also works in parallel

**Problem.** Use groupingBy with a reusable downstream collector. Unknown observations contribute no candidate. A sequential stream, a parallel stream and an explicit merge of partial summaries must agree.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class TopTwo {
    static final class State {
        private Long first;
        private Long second;

        void add(Long amount) {
            if (amount == null) return;
            long x = amount;
            if (first == null || x > first) {
                second = first;
                first = x;
            } else if (x < first && (second == null || x > second)) {
                second = x;
            }
        }

        State merge(State other) {
            add(other.first);
            add(other.second);
            return this;
        }

        PayData.Levels finish() {
            return PayData.Levels.of(first, second);
        }
    }

    public static Collector<Long, ?, PayData.Levels> collector() {
        return Collector.of(State::new, State::add, State::merge, State::finish);
    }

    public static Map<String, PayData.Levels> find(Stream<PayData.Employee> rows) {
        var grouped = rows.collect(Collectors.groupingBy(PayData.Employee::dept,
                HashMap::new, Collectors.mapping(PayData.Employee::salary, collector())));
        var result = new TreeMap<String, PayData.Levels>();
        for (String dept : PayData.DEPARTMENTS) {
            result.put(dept, grouped.getOrDefault(dept, PayData.EMPTY));
        }
        return result;
    }

    public static void main(String[] args) {
        var rows = PayData.canonical(PayData.sample());
        var expected = SortedLevels.find(rows);
        var a = new State();
        a.add(120000L);
        a.add(90000L);
        var b = new State();
        b.add(120000L);
        b.add(110000L);
        if (!a.merge(b).finish().equals(PayData.Levels.of(120000L, 110000L))
                || !find(rows.stream()).equals(expected)
                || !find(rows.parallelStream()).equals(expected)
                || !Stream.<Long>empty().collect(collector()).equals(PayData.EMPTY)) {
            throw new AssertionError();
        }
        System.out.println("TopTwo OK");
    }
}
```

**Walkthrough.** The left state already has 120000. Merging the right maximum changes nothing. Merging the right second value of 110000 replaces 90000. The union proof in §4.3 establishes associativity of the finished result. Empty states contribute no values.

The collector does not declare CONCURRENT because an individual state has unsynchronized mutable fields. It does not declare IDENTITY_FINISH because a State is transformed into Levels. No special characteristic is required for parallel reduction with isolated partial states.

Sequential expected cost is O(n + d log(d + 1)) with O(d) working state and O(d) output. For p partial maps, allow up to O(pd) partial group entries and additional map-merging work. A parallel stream can be slower for small inputs or skewed groups. Correctness on a parallel run supplies no throughput guarantee.

### 10.4 Winners.java — return everyone at both levels

**Problem.** Return one detail row per employee at the top two distinct salaries of their department. Include every tie and order by department, rank and ID. For a department with one known level, include only rank 1. An all-null group contributes no detail rows.

Sorting every employee within each department and assigning dense positions works. When a level summary is already available, a second pass can compare each known salary directly with its two department levels.

```java
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

public class Winners {
    public record Winner(String dept, int rank, long id, long salary) {}

    public static List<Winner> find(List<PayData.Employee> rows) {
        var levels = new HashMap<>(TopTwo.find(rows.stream()));
        return rows.stream().<Winner>mapMulti((employee, out) -> {
            if (employee.salary() == null) return;
            long salary = employee.salary();
            var pair = levels.get(employee.dept());
            if (pair.first().isPresent() && pair.first().getAsLong() == salary) {
                out.accept(new Winner(employee.dept(), 1, employee.id(), salary));
            } else if (pair.second().isPresent() && pair.second().getAsLong() == salary) {
                out.accept(new Winner(employee.dept(), 2, employee.id(), salary));
            }
        }).sorted(Comparator.comparing(Winner::dept)
                .thenComparingInt(Winner::rank).thenComparingLong(Winner::id)).toList();
    }

    public static void main(String[] args) {
        var winners = find(PayData.canonical(PayData.sample()));
        var ids = winners.stream().map(Winner::id).toList();
        var second = winners.stream().filter(w -> w.rank() == 2).map(Winner::id).toList();
        if (!ids.equals(List.of(101L, 102L, 103L, 104L, 301L, 302L))
                || !second.equals(List.of(103L, 104L)) || !find(List.of()).isEmpty()) {
            throw new AssertionError();
        }
        System.out.println(ids);
    }
}
```

MapMulti emits zero or one detail row for each employee here. Both 101 and 102 match the first ENG amount. Employee 105 is below the second level and 106 has no known salary. Neither emits a row. The final sort changes presentation without changing membership in either rank.

A canonical employee can match at most one of the two distinct amounts. Every employee with a matching amount is visited, so all ties survive exactly once. End-to-end expected time is O(n + d log(d + 1) + z log(z + 1)) including the sorted summary and detail. Working space is O(d + z) including sorting, with O(z) returned rows. For Java 8, a loop appending accepted rows to an ArrayList is a straightforward substitute for mapMulti.

### ReportCheck.java — verify counts, ranks, ties and merge boundaries

Generate all 4⁵ = 1,024 salary assignments for five employees. Three belong to ENG and two to SALES. Each salary is unknown, zero, 1000 or 2000. Add an exact replay to each batch. Check both count implementations, the three ranking implementations, parallel execution and the full detail output.

An independent reference computes an employee's dense rank as **one plus the number of distinct higher known salaries in the same department**. It scans the other rows directly. This is intentionally quadratic on tiny inputs. The harness also splits the five-value stream at all six boundaries, including empty sides, and verifies the combined summary against a descending set.

```java
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;

public class ReportCheck {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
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

    private static List<Winners.Winner> reference(List<PayData.Employee> rows) {
        var expected = new ArrayList<Winners.Winner>();
        for (var e : rows) {
            if (e.salary() == null) continue;
            var higher = new HashSet<Long>();
            for (var other : rows) {
                if (other.dept().equals(e.dept()) && other.salary() != null
                        && other.salary() > e.salary()) higher.add(other.salary());
            }
            int rank = higher.size() + 1;
            if (rank <= 2) expected.add(new Winners.Winner(e.dept(), rank, e.id(), e.salary()));
        }
        expected.sort(Comparator.comparing(Winners.Winner::dept)
                .thenComparing(Comparator.comparingLong(Winners.Winner::salary).reversed())
                .thenComparingLong(Winners.Winner::id));
        return expected;
    }

    private static void verify(int code, List<PayData.Employee> raw, boolean export) {
        var rows = PayData.canonical(raw);
        var counts = DeptCounts.streams(rows);
        var levels = SortedLevels.find(rows);
        var winners = Winners.find(rows);
        String label = "case " + code;
        check(counts.equals(DeptCounts.loop(rows)), label);
        check(levels.equals(LoopLevels.find(rows)), label);
        check(levels.equals(TopTwo.find(rows.stream())), label);
        check(levels.equals(TopTwo.find(rows.parallelStream())), label);
        check(winners.equals(reference(rows)), label);
        check(levels.keySet().equals(PayData.DEPARTMENTS), label);
        check(counts.keySet().equals(PayData.DEPARTMENTS), label);
        if (code >= 0) check(rows.size() == 5, label);
        if (export) {
            counts.forEach((dept, c) -> {
                var pair = levels.get(dept);
                System.out.println(code + ",S," + dept + "," + c.headcount() + ","
                        + c.paidCount() + "," + pair.first().orElse(-1) + ","
                        + pair.second().orElse(-1));
            });
            for (var w : winners) {
                System.out.println(code + ",D," + w.dept() + "," + w.rank()
                        + "," + w.id() + "," + w.salary());
            }
        }
    }

    private static void splits(List<PayData.Employee> rows) {
        var distinct = new TreeSet<Long>(Comparator.reverseOrder());
        for (var e : rows) if (e.salary() != null) distinct.add(e.salary());
        var expected = PayData.Levels.of(distinct.pollFirst(), distinct.pollFirst());
        for (int split = 0; split <= rows.size(); split++) {
            var left = new TopTwo.State();
            var right = new TopTwo.State();
            for (int i = 0; i < rows.size(); i++) {
                (i < split ? left : right).add(rows.get(i).salary());
            }
            check(left.merge(right).finish().equals(expected), "split " + split);
        }
    }

    public static void main(String[] args) {
        boolean export = args.length == 1 && args[0].equals("--csv");
        Long[] domain = {null, 0L, 1000L, 2000L};
        verify(-1, PayData.sample(), export);
        for (int code = 0; code < 1024; code++) {
            int digits = code;
            var rows = new ArrayList<PayData.Employee>();
            for (int i = 0; i < 5; i++) {
                rows.add(new PayData.Employee(i + 1, i < 3 ? "ENG" : "SALES",
                                              domain[digits % 4]));
                digits /= 4;
            }
            Collections.reverse(rows);
            splits(rows);
            rows.add(rows.get(0));
            verify(code, rows, export);
        }
        var a = new PayData.Employee(1, "QA", null);
        rejects(IllegalArgumentException.class, () -> PayData.canonical(
                List.of(a, new PayData.Employee(1, "QA", 0L))));
        rejects(IllegalArgumentException.class, () -> PayData.canonical(
                List.of(a, new PayData.Employee(1, "ENG", null))));
        rejects(IllegalArgumentException.class, () -> new PayData.Employee(1, "X", 1L));
        rejects(IllegalArgumentException.class, () -> new PayData.Employee(1, "QA", -1L));
        rejects(NullPointerException.class, () -> new PayData.Employee(1, null, 1L));
        check(PayData.canonical(List.of(a, a)).equals(List.of(a)), "null replay");
        verify(-2, List.of(), false);
        verify(-3, List.of(new PayData.Employee(1, "ENG", Long.MAX_VALUE),
                           new PayData.Employee(2, "ENG", 0L)), false);
        if (!export) System.out.println("1024 assignments, 6144 split checks OK");
    }
}
```

Compile and run all listings in the same directory.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror PayData.java DeptCounts.java SortedLevels.java LoopLevels.java TopTwo.java Winners.java ReportCheck.java
java PayData
java DeptCounts
java SortedLevels
java LoopLevels
java TopTwo
java Winners
java ReportCheck
```

Expected output

```text
PayData OK
DeptCounts OK
SortedLevels OK
LoopLevels OK
TopTwo OK
[101, 102, 103, 104, 301, 302]
1024 assignments, 6144 split checks OK
```

For a database comparison, `java ReportCheck --csv` emits case −1 for the sample and cases 0 through 1023 for the generated assignments. Each row starts with the case number and S for summary or D for detail, followed by the columns of the corresponding SQL query. Only this test export encodes absent levels as −1. The nonnegative input contract makes that sentinel unambiguous. Production code keeps absence explicit.

### Optional lab — compare every Java result row with SQLite

Copy this chapter under its original filename into the directory containing the compiled classes. Save the following block as `compare.py` and run `python compare.py` with JDK 25 on PATH. The script uses only the Python standard library. It reads the three SQL blocks directly from the Markdown, generates the same inputs independently and compares the ordered summary and detail rows. This also detects missing departments, extra rows and inconsistent ordering.

```python
import re
import sqlite3
import subprocess
from pathlib import Path

source = Path("C07-java-streams-coding-and-sql-style-aggregation.md").read_text(encoding="utf-8")
setup, summary, detail = re.findall(r"\x60{3}sql\n(.*?)\x60{3}", source, flags=re.S)
java = subprocess.check_output(["java", "ReportCheck", "--csv"], text=True).splitlines()
db = sqlite3.connect(":memory:")
db.executescript(setup)
expected = []
domain = [None, 0, 1000, 2000]
for code in range(-1, 1024):
    if code >= 0:
        rows = [(i + 1, "ENG" if i < 3 else "SALES", domain[(code // 4**i) % 4])
                for i in range(5)]
        rows.reverse()
        db.execute("DELETE FROM employee")
        db.execute("DELETE FROM delivery")
        db.executemany("INSERT INTO delivery VALUES (?, ?, ?)", rows + [rows[0]])
        db.execute("INSERT INTO employee SELECT DISTINCT * FROM delivery")
    for tag, query in [("S", summary), ("D", detail)]:
        for row in db.execute(query):
            fields = ",".join(str(-1 if x is None else x) for x in row)
            expected.append(f"{code},{tag},{fields}")
if java != expected:
    raise AssertionError("Java and SQLite reports differ")
print(f"SQLite {sqlite3.sqlite_version}: {len(expected)} rows matched across 1025 snapshots")
db.close()
```

The verified run matched 7,850 rows across 1,025 snapshots, including the opening example.

## 11. Quick revision

| Requirement | Key decision | Test that exposes a mistake |
|---|---|---|
| Headcount | Count canonical employees | Replay one employee ID |
| Count known salaries | Filter only this measure | An employee whose salary is zero |
| Preserve every department | Complete against catalog | Empty OPS and all-null QA |
| Second distinct salary | Rank salary values within department | Two equal maxima |
| Every runner-up | Compare all employees to level 2 | Two employees tied at second |
| Stable display | Order peers by ID after ranking | Reverse the source rows |
| Parallel collector | Combine both retained levels | Equal maxima, different second values |
| Reconcile SQL and Java | Compare grain, equality and null policy | A one-to-many join or unequal decimal scales |

**Opening question.** “Do you want one employee, the second distinct amount or everyone tied at that amount? Which departments and missing values must remain visible?”

**Correctness argument.** “A discarded salary already has two distinct higher values in its partition. It cannot enter the global top two. I still revisit employees to recover every identity at those levels.”

**Cost argument.** “I separate employee deduplication, group state and output storage. Two values per group are enough for ranking. Returning tied employees can require space proportional to the whole workforce.”

## 12. References

- [Java 25 Stream](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/stream/Stream.html) covers pipeline evaluation, distinct, mapMulti and sorting. [Collectors](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/stream/Collectors.html) documents groupingBy, mapping, filtering, teeing and toMap.
- [Java 25 Collector](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/stream/Collector.html) defines identity, associativity and isolation of non-concurrent accumulators. [TreeMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/TreeMap.html) covers ordered keys and operation costs.
- [Java 25 BigDecimal](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/math/BigDecimal.html) explains comparison, scale and equality.
- The SQLite documentation explains [window functions and peer groups](https://www.sqlite.org/windowfunctions.html), [aggregate functions](https://www.sqlite.org/lang_aggfunc.html) and [SELECT processing](https://www.sqlite.org/lang_select.html), including outer joins and duplicate removal.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C06 — Dynamic programming and greedy](C06-dynamic-programming-and-greedy.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**C07 completes generation of Volume C.** Next is **D01 — SOLID and design principles** (P0), opening Volume D on software design and low-level design. Use `NEXT` to generate D01 or `READ AND NEXT` to confirm C07 as read and generate D01.

**Verification.** All seven Java listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features and ran successfully. Both SQL result sets were compared with the Java output for the sample and all 1,024 generated assignments using Python's SQLite 3.45.3 in memory. The verification covers these bounded datasets and one SQL dialect. No production payroll data or performance benchmark was used.
