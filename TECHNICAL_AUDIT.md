# Independent handbook audit

Audit target is commit `56fdf0e`. The original 68 chapters, examples and reading status are frozen for this review. The [supplemental backlog](AUDIT_BACKLOG.md) was reviewed first.

**68 of 68 chapters reviewed on 17 December 2026.** The first correction should be H04. A valid input can cause an unsafe promotion. The original example tests all passed, including H04. The counterexamples below came from independent checks.

## Evidence and limits

- Ran 169 standalone Java entry points across 39 chapters with assertions enabled, including the programs extracted from A–D. Used Temurin 25.0.5.1+2, UTF-8, `javac --release 25 -Xlint:all,-preview` and `java -ea`. Only B06 StructuredQuote used preview flags. The separate A03 strict diagnostic was intentional.
- Ran 20 Maven 3.9.9 projects from clean scratch copies of their sources and POMs with `mvn -B -ntp -o clean verify` on Java 25. All 141 tests passed with zero skips. The two extra database tests and targeted reruns are excluded from that total. E01 Minimal printed Hello Spring. E11's offline Gradle 8.10.2 check used a Java 21 launcher to inspect the Java 25 artifact and reported Rules.class 69.0.
- Ran the other nine chapters using six isolated PostgreSQL 17 scripts, F05 Redis and Elasticsearch, H01 Java 25 Compose smoke and H02 offline Kubernetes checks. No shared database, provider account or live cluster was used.
- Reviewed contracts, assumptions, version claims and failure paths alongside execution. Rows report fresh results and the most important check or caveat for each chapter. Passing a lab establishes the exercised behavior only. Illustrative fragments, every possible schedule, legacy runtimes and remote production systems were outside the execution scope.
- The [generation record](PROGRESS.md) remains historical. The register below records the independent review before any edits to teaching material. No reading status changed.

## Volume A

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [A01](chapters/A-core-java/A01-java-execution-and-language-fundamentals.md) | 8 Java runs | Checked class launch, primitives and reference passing. Compact Launch25 ran without preview. Historical Java 8 target examples remain version scoped. |
| [A02](chapters/A-core-java/A02-oop-and-object-contracts.md) | 7 Java runs | Verified defensive copies, equality and comparison behavior. Constructor25 runs on 25. Its pre-super validation is subject to early-construction restrictions. |
| [A03](chapters/A-core-java/A03-strings-and-exception-handling.md) | 7 Java runs | Warning. ResourceDemo compiles and runs but emits four javac [try] warnings for unused resources. Strict -Werror rejects this intentional suppression demo. Explain the exception to the strict command or narrowly suppress the diagnostic after review. |
| [A04](chapters/A-core-java/A04-generics-and-type-system.md) | 6 Java runs | Checked erasure, capture, variance and scoped-value use. ScopedValue is final on 25. Generic arguments still require reference types. |
| [A05](chapters/A-core-java/A05-collections-and-internals.md) | 5 Java runs | Checked mutable keys, ordered views and heap selection. Collision thresholds are implementation observations. Compact headers are opt-in on the audit HotSpot build. |
| [A06](chapters/A-core-java/A06-functional-java-and-streams.md) | 6 Java runs | DemandDemo and Windows25 cover elided traversal and bounded windowing. The stream contract permits skipped callbacks. Gatherers are permanent on 25. |
| [A07](chapters/A-core-java/A07-java-8-to-25-evolution.md) | 6 Java runs | Reviewed preview timeline and migration addendum. Java 24 monitor changes supersede the older 21 behavior. String templates are absent on 25. Historical programs ran on 25. |
| [A08](chapters/A-core-java/A08-reflection-annotations-and-io.md) | 5 Java runs | Checked exact cents allocation, proxy invocation and time handling. Fractional cents fail closed. Keep processor configuration explicit on newer JDKs. |

## Volume B

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [B01](chapters/B-jvm-concurrency/B01-jvm-architecture-and-memory.md) | 5 Java runs | Class initialization, loader identity and thread-local lifecycle examples ran. MemorySnapshot is an observation of one runtime. Class unloading still depends on reachability. |
| [B02](chapters/B-jvm-concurrency/B02-garbage-collection-and-tuning.md) | 5 Java runs | Checked reachability, bounded heap estimates and collector caveats. AllocationReplay executed with 32 as its input. No throughput ranking follows from this audit run. |
| [B03](chapters/B-jvm-concurrency/B03-java-memory-model-and-thread-safety.md) | 5 Java runs | Checked visibility versus atomicity and ordered locking. LostUpdate and DeadlockLab reproduced their controlled cases. This run cannot prove freedom from races in other schedules. |
| [B04](chapters/B-jvm-concurrency/B04-concurrent-collections-and-synchronization.md) | 5 Java runs | Verified contention tests, latch coordination, permit release and bounded queue behavior. Permit scope stays local to the process. |
| [B05](chapters/B-jvm-concurrency/B05-executors-and-asynchronous-programming.md) | 5 Java runs | Reviewed completion, rejection, cancellation and deadline isolation. Future completion and interruption do not establish remote cancellation. |
| [B06](chapters/B-jvm-concurrency/B06-virtual-threads-and-concurrency-choices.md) | 6 Java runs | Five stable programs and one preview program ran. StructuredQuote required preview at compile and launch. MonitorProbe observed the signal before its timeout with one carrier configured. |
| [B07](chapters/B-jvm-concurrency/B07-performance-investigation.md) | 4 Java runs | Ran the four programs and JMH 1.37 with GC profiler, two forks and all three inputs per method. Used a 128 MiB benchmark maximum heap. Timing scores are environment-specific. JMH emits the described Unsafe warning. |

## Volume C

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [C01](chapters/C-coding-patterns/C01-complexity-arrays-and-hashing.md) | 7 Java runs | CrossCheck covered 19,531 arrays and 214,841 target cases. Reviewed long target bounds and prefix-frequency initialization, including the empty prefix. |
| [C02](chapters/C-coding-patterns/C02-strings-pointers-and-windows.md) | 6 Java runs | WindowCheck covered 364 sources and 14,560 cover cases. The code-point unit still differs from a user-perceived grapheme. Keep the offset contract explicit. |
| [C03](chapters/C-coding-patterns/C03-linked-lists-stacks-and-queues.md) | 7 Java runs | StructureCheck exercised 561 chains, 21,845 strings, 3,280 arrays and 16,384 graph/source cases. Checked cycle, bracket and FIFO traversal invariants. |
| [C04](chapters/C-coding-patterns/C04-sorting-search-heaps-and-intervals.md) | 7 Java runs | OrderCheck exercised 16,400 searches and 27,884 selections. Checked adjacency and comparison semantics plus heap size and ties. |
| [C05](chapters/C-coding-patterns/C05-trees-graphs-and-backtracking.md) | 7 Java runs | SearchCheck exercised 3,941 trees, 4,608 graphs, 4,096 grids and 77 selection cases. Tree ordering and graph visited-state logic address different invariants. |
| [C06](chapters/C-coding-patterns/C06-dynamic-programming-and-greedy.md) | 7 Java runs | DecisionCheck covered 1,344 coin cases, 74,648 packs and 1,024 schedules. Verified the 0/1 update direction and the unweighted scheduling assumption. |
| [C07](chapters/C-coding-patterns/C07-java-streams-coding-and-sql-style-aggregation.md) | 7 Java runs | SQLite 3.45.3 and ReportCheck matched 7,850 rows over 1,025 snapshots. Checked empty departments, tied salaries, nulls and duplicate delivery normalization. |

## Volume D

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [D01](chapters/D-software-design/D01-solid-and-design-principles.md) | 5 Java runs | CalculatorCheck completed 147 comparisons. Reviewed provider capability boundaries and how unknown authorization outcomes affect substitution. |
| [D02](chapters/D-software-design/D02-creational-and-structural-patterns.md) | 6 Java runs | CatalogCheck exercised 256 callers with one catalog. Verified wrapper order and factory roles. Singleton scope cannot guarantee a fleet-wide instance. |
| [D03](chapters/D-software-design/D03-behavioral-patterns.md) | 6 Java runs | WorkflowCheck exercised replay, forbidden transitions and observer recovery. A single-process observer is insufficient evidence of durable external delivery. |
| [D04](chapters/D-software-design/D04-application-architecture.md) | 2 Java runs | BookingCheck showed one event for competing keys and shared-key replay. A real database adapter must provide the port's atomicity and identity guarantees. |
| [D05](chapters/D-software-design/D05-lld-interview-case-studies.md) | 5 Java runs | CaseChecks covered 50,000 limiter comparisons and seven admissions among 128 contenders. Limiter credit accrues one token per configured period up to capacity. |

## Volume E

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [E01](chapters/E-spring-framework-and-boot/E01-spring-ioc-and-dependency-injection.md) | 12 Maven tests | Checked ambiguous candidates, qualifiers, singleton ownership and prototype cleanup. Running the packaged app created distinct drafts 1 and 2 for P7 and P8. Direct prototype injection captures a single resolution. |
| [E02](chapters/E-spring-framework-and-boot/E02-spring-boot-internals.md) | 12 Maven tests | The packaged application returned 200 with LAB-7 when enabled and 503 when disabled. The fallback route survives configuration backoff. Reviewed override and malformed property behavior. |
| [E03](chapters/E-spring-framework-and-boot/E03-aop-and-proxies.md) | 10 Maven tests | Checked subclass versus interface proxy entry, direct self-invocation, exceptions and disabled advice. A passing collaborator call depends on crossing the proxy boundary. |
| [E04](chapters/E-spring-framework-and-boot/E04-spring-mvc-and-rest-apis.md) | 17 Maven tests | Reviewed validation, duplicate handling, negotiation, cursor bounds and HTTP error mapping. A fresh packaged service returned 200 with an empty items list and null nextAfter. Pagination tests assume the lab ordering. |
| [E05](chapters/E-spring-framework-and-boot/E05-spring-data-jpa-and-hibernate.md) | 9 Maven tests | Checked managed versus detached identity, rollback after flush, lazy traversal, stale write and NOWAIT. Count SQL statements separately from JDBC batch executions. A focused rerun traced Sale inserts in groups of 16, 16 and 3. A reduced statement count alone says little about join row volume. |
| [E06](chapters/E-spring-framework-and-boot/E06-spring-transaction-management.md) | 11 Maven tests | Checked joined rollback, checked exceptions, savepoint and independent commit, replay after lost acknowledgement and isolation snapshots. A local outbox commit still requires retry-safe delivery. |
| [E07](chapters/E-spring-framework-and-boot/E07-spring-security.md) | 17 Maven tests | Verified authentication versus authorization, ownership, preflight, browser POST and deny-by-default cases. Mock users cannot establish external issuer or browser behavior. |
| [E08](chapters/E-spring-framework-and-boot/E08-scheduling-asynchronous-and-reactive-spring.md) | 9 Maven tests | Checked bounded admission, worker exceptions, ordered responses, demand, cancellation and virtual-time timeout. A virtual scheduler test establishes operator behavior under controlled time only. |
| [E09](chapters/E-spring-framework-and-boot/E09-configuration-and-production-readiness.md) | 6 Maven tests | Checked profile overrides, invalid startup, readiness, metric exposure and drain. A local transition provides no upper bound on downstream routing convergence. |
| [E10](chapters/E-spring-framework-and-boot/E10-spring-testing.md) | 11 Maven tests | Reviewed slice and integration test boundaries. Duplicate creation and separate transactions exercise committed visibility. MVC tests alone cannot establish database uniqueness. |
| [E11](chapters/E-spring-framework-and-boot/E11-build-dependency-and-migration.md) | 4 Maven tests | Public and protected paths, validation constraints and package checks passed. Distinguish the Maven Java 25 build from Gradle's separate class-file inspection. |

## Volume F

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [F01](chapters/F-databases/F01-sql-interview-problems.md) | PostgreSQL script | PostgreSQL assertions passed. Checked grouping, tie handling and treatment of missing rows. Output ordering requires a final ordering clause even when a window has its own order. |
| [F02](chapters/F-databases/F02-indexing-and-query-optimization.md) | PostgreSQL script | Checked predicate and index alignment against the plan exercise. Planner decisions depend on statistics and selectivity. Retain the distinction between result correctness and plan choice. |
| [F03](chapters/F-databases/F03-transactions-and-database-concurrency.md) | PostgreSQL script | Two-session dblink cases show stale writes, retry against a fresh snapshot and write skew on distinct rows. PostgreSQL repeatable read still permits serialization anomalies. |
| [F04](chapters/F-databases/F04-data-modeling-and-scaling.md) | PostgreSQL script | Checked staged column ownership and bounded backfill. Removing the old path depends on retiring old writers. Sequential fixture success cannot demonstrate safe mixed-fleet cutover. |
| [F05](chapters/F-databases/F05-caching-and-nosql-choices.md) | Redis and search | Redis passed. Elasticsearch 8.14.3 passed unchanged in isolation after a startup timeout and a subsequent PUT timeout. The final run verified direct GET, pre-refresh absence and post-refresh tenant filtering. Validate derived reads against their freshness contract. A successful cache operation cannot establish search visibility. |

## Volume G

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [G01](chapters/G-microservices/G01-architecture-evolution-and-service-boundaries.md) | 1 Java run | Reviewed epoch routing and accepted-command replay. Snapshot consistency relies on trusted migration input. A constructed negative receipt passed the aggregate check and inflated remaining stock. See the boundary cases below. |
| [G02](chapters/G-microservices/G02-service-communication-and-api-design.md) | 4 Maven tests | Verified timeout after a decision, conflict on inconsistent retry, validation and additive response data. The client timeout leaves a potentially committed decision, which explains the stable retry key. |
| [G03](chapters/G-microservices/G03-discovery-gateways-and-configuration.md) | 1 Java run | Checked monotone revision publication, endpoint eligibility and stale routing. The lab controls its numeric revisions. Do not infer globally comparable revisions from unrelated registries. |
| [G04](chapters/G-microservices/G04-resilience-and-failure-handling.md) | 7 Maven tests | Checked residual retry budget, oversleep, interrupted waits, rejected permits and half-open recovery. A slow client must enforce the supplied timeout for the caller to have a hard bound. |
| [G05](chapters/G-microservices/G05-distributed-data-and-consistency.md) | 1 Java run | Reviewed price reconciliation and fenced writes. Rejecting a stale writer requires enforcement by the protected resource. An updated lease record alone is insufficient. |
| [G06](chapters/G-microservices/G06-distributed-transactions-and-sagas.md) | PostgreSQL script | Checked one-unit reservation, failure compensation and duplicate release handling. The separate SQL transactions model message boundaries. No broker crash or relay durability is exercised. |
| [G07](chapters/G-microservices/G07-event-driven-architecture-and-kafka.md) | 1 Maven test | One broker, two partitions. Group restart and independent replay passed. The retry inspects only the first record before committing poll positions. This cannot test ISR shrinkage, failover or simultaneous group reassignment. |
| [G08](chapters/G-microservices/G08-reliable-message-processing.md) | 1 Maven test | Aborted output and input progress were excluded together. Explicit abort gives a known outcome. It cannot establish recovery after losing the commit response. |
| [G09](chapters/G-microservices/G09-distributed-security.md) | 2 Maven tests | Checked untrusted-token rejection and operation and resource authorization. Fixed local keys do not exercise overlap, refresh or client-certificate binding. |
| [G10](chapters/G-microservices/G10-observability-and-incident-response.md) | 1 Maven test | The in-memory test checks parent association and slow/error accounting. Malformed-header handling and collected counts do not establish outbound injection, cross-process ancestry or loss under exporter failure. |
| [G11](chapters/G-microservices/G11-microservice-testing-and-evolution.md) | 3 Maven tests | Checked both consumers against the current provider and the current consumer against the previous provider. Incompatible data and service errors remain distinguishable. Coverage is confined to those fixture versions. |
| [G12](chapters/G-microservices/G12-scaling-and-reliability-engineering.md) | 1 Java run | Checked bounded partition admission, expiry, completion and backlog accounting. A tick-based simulation is useful for conservation checks. Tail latency under a real arrival distribution needs separate measurement. |
| [G13](chapters/G-microservices/G13-advanced-distributed-architecture-patterns.md) | 1 Java run | Checked ordered event replay and projection delivery. Duplicate suppression does not repair a missing predecessor. The stream and projection are memory models with no durable checkpoint recovery. |

## Volume H

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [H01](chapters/H-cloud-operations/H01-docker-for-java-services.md) | Compose smoke | Compose smoke exercised health, non-root execution and idle stop. A fixed worker pool has an unbounded work queue. Idle shutdown gives no evidence of bounded admission, peer DNS or draining an active request. |
| [H02](chapters/H-cloud-operations/H02-kubernetes-fundamentals-and-troubleshooting.md) | 3 offline tests | Offline render and negative tests passed. Two independent mutations passed validation incorrectly for the intended deployment, a zero CPU request and a different HPA target kind. No cluster admission or live scaling was tested. |
| [H03](chapters/H-cloud-operations/H03-aws-microservice-architecture.md) | 1 Java run | Checked duplicate delivery, conflicting amounts and usable capacity assumptions. A local ledger illustrates the need for idempotency under at-least-once delivery. It does not measure managed-service failover. |
| [H04](chapters/H-cloud-operations/H04-ci-cd-and-safe-releases.md) | 1 Java run | **High priority.** The stated signed-product bound is false. Fresh Java 25 probes reversed both edge decisions despite passing original assertions. See the arithmetic and reproducer below. |
| [H05](chapters/H-cloud-operations/H05-production-troubleshooting-playbook.md) | 1 Java run | Reviewed sample thresholds, retry ratio, pool waiters and cohort comparison. A positive new error count against zero stable errors can trigger the signal at the minimum sample. This is a prompt to investigate, not causal attribution. |

## Volume I

| Chapter | Fresh execution | Technical assessment |
|---|---|---|
| [I01](chapters/I-system-design/I01-system-design-interview-framework.md) | 1 Java run | Checked stale scans, same-revision conflict and minimum revision reads. Enum ordering encodes a single forward progression. A returns or correction workflow would require explicit transition rules. |
| [I02](chapters/I-system-design/I02-payment-service-design.md) | PostgreSQL script | Verified request identity, callback deduplication and two signed postings from one journal row. Balanced postings do not enforce append-only history. No update or delete protection is defined in the fixture itself. |
| [I03](chapters/I-system-design/I03-notification-platform-design.md) | 1 Java run | Checked tenant key conflicts, per-tick admission, retries and terminal state. SUBMITTED records provider acceptance. A thrown adapter exception after side effects can leave a job eligible again. Reconciliation is outside this state model. |
| [I04](chapters/I-system-design/I04-e-commerce-order-and-inventory-system.md) | 2 Maven tests | Independent release versus fulfillment race passed in addition to the suite. Exactly one transition won, stock reflected that winner and repeat terminal calls failed. See the concurrency protocol below. |
| [I05](chapters/I-system-design/I05-booking-and-reservation-platform.md) | 2 Maven tests | Independent lock-wait probe confirmed stale-time acceptance. This is a documented caller-clock limitation with a concrete late-confirmation consequence. Database-time eligibility remains unproven. |
| [I06](chapters/I-system-design/I06-modernization-and-technical-leadership.md) | 1 Java run | Checked snapshot position, state drift and owner epoch. Equal position alone is insufficient. A synchronized gate supplies only process-local exclusion, so the writer must also enforce fencing in storage. |
| [I07](chapters/I-system-design/I07-multi-region-and-advanced-architecture.md) | 1 Java run | Checked rights conservation, duplicate transfer and promotion preconditions. The quorum flag is an input and the applied position is numeric. Neither verifies an actual quorum or the identity of a recovered log prefix. |

## Reproduction notes and revision order

### 1. H04 can reverse a release decision

In [ReleaseGate.java](examples/H04-ci-cd-and-safe-releases/ReleaseGate.java), the two absolute checks permit exactly 1,000,000 bad requests per billion. The relative allowance is five basis points. Both inputs below satisfy the constructor, the sample minimum and the absolute checks. Run this probe in the same unnamed package as ReleaseGate using Java 25.

```java
class GateProbe {
    public static void main(String[] args) {
        var clean = new ReleaseGate.Window(1_000_000_000, 0);
        var edge = new ReleaseGate.Window(1_000_000_000, 1_000_000);
        System.out.println(ReleaseGate.evaluate(clean, edge, false, true, true));
        System.out.println(ReleaseGate.evaluate(edge, clean, false, true, true));
    }
}
```

| Baseline → candidate | Expected | Observed |
|---|---|---|
| 0 → 10 basis points | ROLLBACK | PROMOTE |
| 10 → 0 basis points | PROMOTE | ROLLBACK |

The signed difference can reach ±10¹⁵. Multiplication by 10,000 then reaches ±10¹⁹, beyond signed long. [Java 25 integer multiplication](https://docs.oracle.com/javase/specs/jls/se25/html/jls-15.html#jls-15.17.1) wraps, contradicting the explanation at chapter line 210. Both the chapter listing and executable contain this expression. Divide both sides mathematically by five before evaluating. With the existing guards, `2_000L * delta > canary.requests() * baseline.requests()` keeps magnitudes at most 2 × 10¹⁸ and 10¹⁸. Retain strict greater-than and test both cases above plus equality at five basis points. Keep the separate emergency stop signal distinct from permission to deploy an incompatible old binary.

### 2. Concurrency and recovery evidence

- **I05, time-of-decision limitation.** In a fresh database using the BookingTest schema, create a hold expiring at caller time T plus two seconds. Lock the row with SELECT FOR UPDATE in another transaction. Start confirm(id, T) on a separate connection. Verify the update is waiting for a lock in pg_stat_activity. Sleep 2.2 seconds in the lock holder, verify clock_timestamp() exceeds expires, then commit. The waiting confirmation returned true. The fixture intentionally uses supplied time. A production rule requiring eligibility when the lock is obtained needs an authoritative decision instant after acquiring the lock. PostgreSQL [time functions](https://www.postgresql.org/docs/17/functions-datetime.html) distinguish transaction start from the advancing clock. Retest alongside expiry, reclaim and late provider results before treating this as a production guarantee.
- **I04, backlog race exercised.** Using InventoryTest's isolated schema with one unit, reserve one order, synchronize two independent workers on a barrier and race release against fulfill. Assert exclusive success, one free unit only if release wins, and rejection of both repeated calls. All assertions passed in the observed race. One execution does not cover every interleaving. Retain this case as a regression test in a revision.
- **G07, reuse hazard.** OrderLog.collect appends an entire poll until a minimum is reached. On retry the fixture inspects getFirst() and calls commitSync() with no map. The one remaining record makes this safe here. With a larger returned batch the [consumer commit contract](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html) can advance past unchecked records. Test multiple pending records and commit only contiguous processed positions per partition.

### 3. Boundary checks and repeatability

- **G01.** Constructing `new ReservationCutover.Snapshot(1, 2, Map.of("x", new ReservationCutover.Receipt(-1, true, 2)))` succeeded. A negative accepted count cancels the inflated remaining stock. Normal commands reject that input. If importing independently constructed snapshots, validate positive receipt amounts, inventory bounds and replay identity before transfer.
- **H02.** In separate deep copies of Contracts.stack, change the Deployment CPU request to "0" or change only scaleTargetRef.kind to StatefulSet. Calling validate accepted each copy. The original 100m request and Deployment target are intact. Test positive quantities and the target API group, kind and name. A source check cannot establish [live HPA behavior](https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/).
- **F05.** One Elasticsearch start exceeded 100 seconds. A later run reached the server but curl timed out creating products at eight seconds. The unchanged script subsequently passed alone. Record phase-specific diagnostics and configurable bounded waits. A timed-out write can have taken effect, so inspect its result before retrying it.
- **A03.** Running `javac --release 25 -Xlint:all -Werror ResourceDemo.java` failed on the deliberately unreferenced resources at lines 22–23 and 35–36 of the extracted listing. Ordinary compilation and execution passed. This is a strict-build caveat.
- **B07.** The CheckoutStall recording lasted 15 seconds and contained two JavaMonitorEnter events and one ThreadPark. Event counts are observations from this run, not stable assertions.

## Backlog disposition and reference checks

Of the nine original backlog items, I04 has fresh direct evidence and I05 has a counterexample for the supplied-time model. G07, G08, G09, G10, H01, H02 and I07 remain supplemental integration scenarios. The original backlog is preserved. None of those seven larger exercises is counted as executed.

- A–B version boundaries were checked against [Java language changes](https://docs.oracle.com/en/java/javase/25/language/java-language-changes-release.html), [virtual threads](https://docs.oracle.com/en/java/javase/25/core/virtual-threads.html) and [StructuredTaskScope](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/StructuredTaskScope.html).
- E03 and E06 use the [proxy invocation rules](https://docs.spring.io/spring-framework/reference/core/aop/proxying.html) and [declarative transaction semantics](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html). E07 and G09 distinguish [JWT validation](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/jwt.html) from [certificate-bound tokens](https://www.rfc-editor.org/rfc/rfc8705.html).
- F03 and I05 rely on PostgreSQL's [isolation behavior](https://www.postgresql.org/docs/17/transaction-iso.html) and [range constraints](https://www.postgresql.org/docs/17/rangetypes.html). G10's test boundary follows the distinction between [injection and extraction](https://opentelemetry.io/docs/concepts/context-propagation/).
- H01's queue caveat follows the [Java 25 fixed-pool contract](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html). H03's duplicate handling matches [standard SQS delivery semantics](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues-at-least-once-delivery.html).
