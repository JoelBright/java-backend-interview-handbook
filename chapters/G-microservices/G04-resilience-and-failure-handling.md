# G04 — Resilience and failure handling

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · Resilience4j 2.3.0 · JUnit Jupiter via Spring Boot 3.5.16 dependency management.

Prerequisites are G02 on ambiguous network outcomes and G03 on routing. Review Java interruption and executor lifecycles before adapting the synchronous lab to futures.

After this chapter you should be able to allocate one time budget across a call tree, classify retryable outcomes, bound concurrent and aggregate demand separately, design a safe fallback and explain exactly what a breaker measures. You should also be able to reject an unsafe retry proposal for a payment write.

## 2. Executive overview

A catalogue page asks a pricing service for display prices. A network fault makes 1% of requests slow. The page retries every timeout. The gateway retries the page. Connections stay leased while callers wait. Eventually healthy products are slow too. Which component should change first?

Resilience is the ability to preserve defined outcomes under failure and return to normal operation when capacity recovers. Here the essential outcomes are a useful page, truthful price freshness and a separate authoritative price at checkout. Bound the work admitted, limit the time spent on it, repeat only safe operations and provide a cheaper degraded result. A retry consumes spare capacity precisely when spare capacity may be disappearing.

An interviewer can change one fact to test the design. Replace a price lookup with a debit and the same timeout now leaves an unresolved financial outcome. Keep the time budget. Change the recovery protocol.

## 3. Fundamentals

### What can be repeated?

| Observation | What is known | Decision |
|---|---|---|
| Pool acquisition timed out before dispatch | This attempt sent nothing | Shed or retry within a budget only if pressure is transient |
| Read stalled after body sent | Server may have committed | Repeat safe reads, resolve writes by operation identity |
| HTTP 429 | A quota or admission rule rejected demand | Respect server delay and scope, give up if it exceeds remaining budget |
| HTTP 503 | Temporary unavailability is plausible | Check contract, spare capacity and replay safety |
| HTTP 400 for malformed SKU | Same request is defective | Return validation error |
| Caller interrupted | Work is no longer wanted | Propagate cancellation and release resources |

Idempotency concerns the intended effect of repetitions. A second DELETE may return 404 after the first returned 204. A POST with a stable operation key can also be repeatable. Persist a unique tuple of tenant, operation and key with a canonical request digest, state, result reference and retention deadline. Concurrent claims need an atomic uniqueness boundary. Reject a different payload with the same key. Replay a completed result only after authorizing the caller. Expose a pending state for work still resolving. The retention horizon must cover realistic replay delays.

If a bank accepted a charge and the caller crashed before recording success, a local unique key alone cannot resolve that gap. Send the same operation identity to a provider supporting deduplication, query its status and reconcile. Without such a contract, route uncertainty to review before another debit.

### Distinct controls

- A timeout bounds a particular wait. A deadline bounds the operation including earlier work. Configure pool acquisition, DNS where supported, connect, TLS, write and response handling. A socket inactivity limit can be defeated by a slow stream of bytes.
- A semaphore bulkhead partitions scarce concurrency. A separate pool can isolate blocking code and queue capacity. A shared database may still couple two pools.
- A rate limiter restricts admissions over time. Six permits per refresh period can admit a burst on either side of a boundary. A token bucket adds an explicit burst allowance and refill rate.
- A circuit breaker observes outcomes over a window and temporarily suppresses calls. It cannot bound the first wave of concurrent requests.
- A fallback implements a weaker, explicitly permitted product contract. Missing evidence of stock never justifies a confirmed booking.

## 4. Internal mechanics

### Deadline propagation and retries

Assume an incoming page budget of 250 ms. Spend up to 70 ms on search and reserve 30 ms for assembly. At most 150 ms remains for prices on that serial path. At dispatch recompute the minimum of the configured cap and actual remaining time. For parallel fan-out use the longest required branch for elapsed time and the sum of attempts for capacity. Cancel losing work where possible.

Measure elapsed time locally with a monotonic clock. A process-local nanoTime origin cannot travel between JVMs. Pass a bounded remaining duration with allowance for transit, or an agreed absolute deadline with a skew policy. Clamp untrusted budgets at ingress. Cancel transport work on expiry when supported. A future completing exceptionally does not prove a remote worker stopped or a payment rolled back.

For retry number i starting at one, full jitter draws uniformly from zero through min(cap, base × 2^(i−1)). Cap the exponent safely. Jitter spreads wakeups. A retry budget limits their number, for example by requiring each extra call to spend a token earned from recent first attempts. Isolate tenants. For server-directed delays obey the lower bound or abandon the retry. Never sleep holding a database transaction or concurrency permit.

### Pricing call path

```text
GET /catalogue/{sku}
    |-- authorized cache candidate (sku, currency, market, priceVersion, observedAt)
    |-- one logical display operation
          |-- each attempt
          |     rate -> slots -> breaker -> remaining time -> pricing client
          |     release slot on return or throw
          |-- transient only -> jitter outside slot -> recheck budget
    |-- fresh amount OR labelled recent amount OR unavailable
POST /checkout -> authoritative quote validation and confirmation
```

Assume the caller has already scoped and validated the cache candidate including a maximum age at response time. A real response should carry currency, quote identifier, observation time and freshness. The simplified lab receives integer cents for one currency. If a cached candidate can expire during the call, recheck before returning it. Avoid reusing customer-specific offers across identities.

A count-based breaker retains the most recent N recorded outcomes. A time-based breaker aggregates recent time buckets. Resilience4j maintains aggregates as old entries are evicted. A snapshot can be read without scanning every recorded call. Minimum sample count prevents opening on a lone failure. At or above the configured failure or slow-call percentage the closed breaker opens. After the wait, eligible traffic can enter half-open and a bounded number of probes decide recovery. Default lazy transition needs a subsequent request. Configure probe timeouts too. A hung probe can delay a decision.

In this lab four recorded attempts suffice. Two failures and two successes reach 50%. Ignored exceptions contribute neither successes nor failures. Configuring only a list of recorded exceptions can make other exceptions count as successes unless explicitly ignored. An outer retry sees each inner attempt separately. A breaker outside retry instead sees one logical result and total duration including backoff. Choose based on the signal required. Track both metrics regardless.

The outer rate gate charges an admitted attempt even if the inner breaker rejects it. This limits demand but can delay probes. Slot exhaustion and rate rejection cannot poison the breaker. A breaker outside the gates would need explicit exception classification. These objects must live across requests, typically one set per bounded dependency/operation class per process. A new breaker per call has no memory.

## 5. Implementation

### Minimal policy

Illustrative pseudocode for a read with one retry follows. A fixed per-attempt timeout of 150 ms twice would already exceed the operation budget.

```text
try read with min(80 ms, remaining minus reserve)
on known transient failure
    if safe and spare budget exists
        wait random 0..20 ms
        recompute remaining and attempt once if useful
otherwise follow the product's explicit failure contract
```

### Executable pricing policy

Run from the repository root with Maven 3.9.9 using Java 25.

```shell
mvn -f examples/G04-resilience-and-failure-handling/pom.xml clean verify
```

Expect seven passing tests and BUILD SUCCESS. The standalone library uses the Boot parent for managed testing dependencies. There is no Spring container, proxy, HTTP server or transaction. Resilience4j implements admission and breaker state. An explicit retry loop exposes residual time, sleep interruption and a single jitter interval. For longer policies the Retry module offers maxAttempts including the initial call, exception/result predicates and interval functions. Keep a single owner of repetitions.

The client adapter must translate only eligible transient faults to `Temporary`, enforce the supplied timeout across its transport and validate successful payloads. This policy bounds dispatch using millisecond precision. It cannot forcibly interrupt a client ignoring that contract. Reserve additional response time and verify deadlines again at the caller where a strict late-result rule applies.

#### [pom.xml](../../examples/G04-resilience-and-failure-handling/pom.xml)

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>
    <groupId>handbook</groupId>
    <artifactId>g04-quotes</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>io.github.resilience4j</groupId>
            <artifactId>resilience4j-circuitbreaker</artifactId>
            <version>2.3.0</version>
        </dependency>
        <dependency>
            <groupId>io.github.resilience4j</groupId>
            <artifactId>resilience4j-bulkhead</artifactId>
            <version>2.3.0</version>
        </dependency>
        <dependency>
            <groupId>io.github.resilience4j</groupId>
            <artifactId>resilience4j-ratelimiter</artifactId>
            <version>2.3.0</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
            <exclusions>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-core</artifactId>
                </exclusion>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-junit-jupiter</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
    </dependencies>
</project>
```

#### [src/main/java/handbook/resilience/Quotes.java](../../examples/G04-resilience-and-failure-handling/src/main/java/handbook/resilience/Quotes.java)

```java
package handbook.resilience;

import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

final class Quotes {
    interface Client {
        int readCents(long timeoutMs);
    }
    interface Pause {
        void sleep(long ms) throws InterruptedException;
    }
    static final class Temporary extends RuntimeException {}
    static final class Deadline extends RuntimeException {}
    record Quote(int cents, boolean stale) {}

    final CircuitBreaker breaker = CircuitBreaker.of("prices",
        CircuitBreakerConfig.custom()
            .slidingWindowSize(4).minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(2)
            .ignoreException(e -> !(e instanceof Temporary)).build());
    final Bulkhead slots = Bulkhead.of("prices", BulkheadConfig.custom()
        .maxConcurrentCalls(2).maxWaitDuration(Duration.ZERO).build());
    final RateLimiter rate;

    private final LongSupplier clock;
    private final Pause pause;
    private final LongSupplier jitter;

    Quotes() {
        this(System::nanoTime, Thread::sleep,
            () -> ThreadLocalRandom.current().nextLong(21));
    }

    Quotes(LongSupplier clock, Pause pause, LongSupplier jitter) {
        this(clock, pause, jitter, Duration.ofSeconds(1));
    }

    Quotes(LongSupplier clock, Pause pause, LongSupplier jitter, Duration period) {
        rate = RateLimiter.of("prices", RateLimiterConfig.custom()
            .limitForPeriod(6).limitRefreshPeriod(period)
            .timeoutDuration(Duration.ZERO).build());
        this.clock = clock;
        this.pause = pause;
        this.jitter = jitter;
    }

    Quote display(Client client, int recentCents) throws InterruptedException {
        long start = clock.getAsLong();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    int cents = rate.executeSupplier(() ->
                        slots.executeSupplier(() ->
                            breaker.executeSupplier(() -> {
                                long left = 150 - (clock.getAsLong() - start) / 1_000_000;
                                if (left <= 5) throw new Deadline();
                                return client.readCents(Math.min(80, left - 5));
                            })));
                    return new Quote(cents, false);
                } catch (Temporary failure) {
                    if (attempt == 2) throw failure;
                    long delay = jitter.getAsLong();
                    if ((clock.getAsLong() - start) / 1_000_000 + delay + 5 >= 150)
                        throw new Deadline();
                    pause.sleep(delay);
                }
            }
        } catch (Temporary | Deadline | CallNotPermittedException |
                 BulkheadFullException | RequestNotPermitted unavailable) {
            return new Quote(recentCents, true);
        }
    }
}
```

## 6. Alternatives and trade-offs

| Choice | Strength | Failure boundary |
|---|---|---|
| Reject immediately | Protects latency and leaves time to degrade | Throws away work that a tiny bounded queue might absorb |
| Queue with expiry | Smooths short bursts | Waiting consumes budget and memory, cancellation needs removal |
| Semaphore on caller | Little scheduling overhead and explicit concurrency | Blocking call occupies its caller and can retain a scarce connection |
| Dedicated executor | Isolates worker exhaustion | Queue, context propagation and thread handoffs need explicit limits |
| Client-side policy | Knows operation safety and fallback meaning | Policy drift across languages |
| Mesh or gateway policy | Consistent coarse limits on many clients | Hidden attempts multiply application retries |
| Shared quota | Enforces a fleet or account ceiling | Coordinator availability, hot keys and network cost |
| Per-instance quota | Local decision and failure isolation | Scaling out raises the aggregate allowance |

Virtual threads make many blocking waits affordable in JVM thread terms. A database with 40 connections still has 40 connections. Bound the scarce operation even if creating another task is inexpensive.

A hedged read starts another copy before the original fails. Use only for eligible operations with independent paths, measured tail benefit and a separate load budget. Correlated overload makes the hedge expensive. Cancellation may arrive after both copies have used capacity.

## 7. Production considerations

Instrument logical requests, transport attempts, retry causes, remaining budget on entry, delay, slot utilization, queue age, limiter refusals, breaker transitions, probe outcomes, late completions and fallback age. Break down by stable operation and dependency. Keep request IDs in traces, outside metric labels. Track the fraction of pages with usable **fresh** prices alongside HTTP availability. An all-stale site returning 200 can miss its business objective.

Derive starting thresholds from latency distributions at relevant load, downstream capacity and acceptable false timeouts. Test cold TLS handshakes and pool exhaustion independently. Try slow-success responses as well as explicit failures. Use controlled local fault injection, then review a bounded rollout plan. Preserve the ability to disable retries without disabling admission control.

When a dependency recovers, synchronized breaker resets and cache refreshes can form a second surge. Stagger eligible probes, coalesce same-key refreshes, cap background concurrency and gradually restore traffic. Keep recovery probes representative. A lightweight health URL can be healthy while real queries time out.

For a Spring application construct shared components as beans, call through a clearly defined boundary and test the actual decorator order. Annotation advice depends on proxy interception and ordering. A self-call may bypass it. Keep the retry outside any short local transaction so backoff holds no locks. Give each write attempt an explicit idempotency protocol. Prevent an exception-catching fallback from silently committing partial business state.

## 8. Interview questions and answers

1. **Why can shorter timeouts worsen latency?** A cutoff below normal tail latency creates artificial failures. Repeated work increases queueing, and abandoned calls may keep running. Compare useful throughput, late successes and attempt volume before changing the cutoff.
2. **Does exponential backoff guarantee recovery?** No. Identical clients can wake together and an unlimited population can still overwhelm a service. Add jitter, admission limits, a maximum number of attempts and an overall deadline.
3. **Which layer should retry?** Choose one with enough contract knowledge and visibility of remaining time. Audit SDK, proxy, gateway and application behavior, including transparent retries.
4. **When is a timeout on a write safe to repeat?** When no dispatch occurred or an end-to-end operation identity and deduplication guarantee make a repeat safe. A lost response alone proves neither.
5. **Why keep a bulkhead with a breaker?** A breaker needs observations. Hundreds of concurrent calls can start before the first slow failure completes. A semaphore bounds that exposure immediately.
6. **Can a low-volume breaker stay closed during an outage?** Yes. A time window may never collect the minimum sample. Add independent low-rate monitoring or adjust windows using actual volume. Avoid interpreting no samples as healthy.
7. **Should a 404 open a breaker?** A legitimate missing product is a domain outcome. A deployment returning 404 for every valid route indicates a different failure. Map using operation semantics and monitor unexpected distributions.
8. **What is the risk of a successful fallback?** It may hide dependency failure from metrics and mislead consumers. Preserve the original outcome internally and carry degradation in the response contract.
9. **Does limiting requests per second fix saturation?** Only if service time remains bounded appropriately. At constant arrival rate an increase in duration increases mean in-flight work. Bound both.
10. **How would you test half-open recovery?** Force the state in a deterministic policy test, verify the permitted probes and transition, then separately exercise timing and concurrent arrivals in an integration test. A forced transition supplies no evidence about scheduling.

## 9. Production scenarios

### A checkout retry produced two charges

Stop automatic repeats for ambiguous outcomes. Preserve operation IDs, provider references and timestamps. Reconcile against provider records before refunding a verified duplicate with a separate idempotent refund key. Return pending with a status URL during investigation. Fix the original flow by persisting the operation before dispatch and using the same key across retries. A new UUID per attempt only deduplicates retransmissions of that particular attempt.

### A dashboard is green while customers see yesterday's prices

Split freshness and response metrics, inspect cache timestamps and compare breaker state with upstream successes. Enforce per-offer expiry and disable purchase against stale display data. Prefer a price-unavailable card after expiry. Serving arbitrarily old discounts can violate the product contract even when it improves apparent availability.

### One partner consumes every outbound connection

Identify the shared pool and measure per-partner leases. Give critical partners reserved concurrency with a bounded common overflow and an overall connection cap. Use weighted scheduling if traffic is uneven. A single first-come global limiter can let a bursty tenant dominate every refresh interval.

### Breakers oscillate after a deployment

Compare changes in sample rate, thresholds, route mix and cold-start latency. If first calls after deployment pay connection setup, warm connections with bounded concurrency or separate initialization from readiness. Roll back a regression if timing correlates with a bad build. Increasing the timeout globally may retain more failing work and delay detection.

## 10. Solved problems

### 1. Compute retry amplification and propose a ceiling

A gateway, catalogue and SDK each allow two retries after an initial attempt. Input is 200 logical requests/s during a sustained fault. Assume all attempts reach the next layer, no deadlines cut them short and no requests succeed.

Each level multiplies by three. One request can create 27 leaf attempts. A steady stream can generate 5,400 attempts/s after delays settle. These are worst-case work estimates, not instantaneous arrival guarantees. Jitter changes the distribution in time. Give retry ownership to the catalogue, allow one repeat, and limit extra attempts to ten per hundred original calls over a defined accounting interval with no initial burst. The resulting sustained ceiling is 220/s if the base rate holds. If even 200/s exceeds recovery capacity, shed originals too.

Test the arithmetic with zero retries at all layers (200/s) and a single repeat at one layer without a budget (400/s). For L layers multiply their positive attempt limits in O(L) operations and O(1) fixed-width storage, checking overflow or saturating at the capacity threshold.

### 2. Size the in-flight limit

A dependency grants 96 concurrent leases. There are eight replicas and a rollout may add four. Reserve 24 leases for maintenance and recovery. The safe symmetric static allocation is floor((96 − 24) / 12) = 6 concurrent calls per replica, assuming each consumes one lease. With eight replicas only 48 slots are normally active at saturation. Dynamic leasing can recover unused capacity at the cost of coordination.

At 50 requests/s per replica and 80 ms mean holding time, Little's law gives about four calls in flight in a stable unconstrained system. At 400 ms the offered demand would require about 20. Six slots protect the dependency but force queueing or rejection. Check a thirteenth replica before autoscaling, since 13 × 6 exceeds the reserved allocation. Test parallel fan-out by charging a slot for each physical lease. The calculation is constant time. Tail latency and burstiness require load testing.

### 3. Prove the pricing policy under interrupted and delayed execution

Use a fake monotonic time source and deterministic pause. The first client consumes 80 ms and fails. A 15 ms pause leaves 55 ms of the 150 ms total. Five milliseconds belong to the caller, so the next timeout must be 50 ms. A 160 ms scheduling delay should suppress the second transport call entirely. Acquire both slots explicitly for the saturation case. Exhaust the limiter with a long test period to avoid a refresh racing the assertion.

The four failures in the breaker test take two logical calls. The next attempt is rejected. Drive half-open manually and report two successful probes directly to the breaker to isolate its transition from rate limits. The remaining tests distinguish invalid input and interruption from dependency unavailability. For a bounded two-attempt policy the local decision work and request state are constant. Breaker storage scales with the configured window and number of distinct breakers.

#### [src/test/java/handbook/resilience/QuotesTest.java](../../examples/G04-resilience-and-failure-handling/src/test/java/handbook/resilience/QuotesTest.java)

```java
package handbook.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QuotesTest {
    long ms;
    final Quotes q = new Quotes(() -> ms * 1_000_000, d -> ms += d, () -> 15);
    final AtomicInteger calls = new AtomicInteger();
    final Quotes.Client down = t -> {
        calls.incrementAndGet();
        throw new Quotes.Temporary();
    };
    final Quotes.Quote cached = new Quotes.Quote(900, true);

    @Test void secondAttemptReceivesOnlyResidualBudget() throws Exception {
        assertEquals(new Quotes.Quote(975, false), q.display(t -> {
            if (calls.incrementAndGet() == 1) {
                assertEquals(80, t);
                ms += 80;
                throw new Quotes.Temporary();
            }
            assertEquals(50, t);
            return 975;
        }, 900));
        assertEquals(2, calls.get());
        assertEquals(1, q.breaker.getMetrics().getNumberOfSuccessfulCalls());
    }

    @Test void oversleepPreventsSecondDispatch() throws Exception {
        Quotes delayed = new Quotes(() -> ms * 1_000_000, d -> ms += 160, () -> 10);
        assertEquals(cached, delayed.display(down, 900));
        assertEquals(1, calls.get());
        assertEquals(1, delayed.breaker.getMetrics().getNumberOfFailedCalls());
    }

    @Test void opensThenRecoversOnTwoProbes() throws Exception {
        assertEquals(cached, q.display(down, 900));
        assertEquals(cached, q.display(down, 900));
        assertEquals(State.OPEN, q.breaker.getState());
        assertEquals(cached, q.display(down, 900));
        assertEquals(4, calls.get());
        q.breaker.transitionToHalfOpenState();
        for (int i = 0; i < 2; i++) {
            if (i == 1) assertEquals(State.HALF_OPEN, q.breaker.getState());
            assertEquals(950, q.breaker.executeSupplier(() -> 950).intValue());
        }
        assertEquals(State.CLOSED, q.breaker.getState());
    }

    @Test void fullBulkheadIsNotADependencyFailure() throws Exception {
        assertTrue(q.slots.tryAcquirePermission());
        assertTrue(q.slots.tryAcquirePermission());
        try {
            assertEquals(cached, q.display(down, 900));
            assertEquals(0, calls.get());
            assertEquals(0, q.breaker.getMetrics().getNumberOfBufferedCalls());
        } finally {
            q.slots.releasePermission();
            q.slots.releasePermission();
        }
    }

    @Test void invalidRequestIsNeitherRetriedNorHidden() {
        assertThrows(IllegalArgumentException.class, () -> q.display(t -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException();
        }, 900));
        assertEquals(1, calls.get());
        assertEquals(0, q.breaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test void noPermitSkipsTheClient() throws Exception {
        Quotes capped = new Quotes(() -> 0, d -> {}, () -> 0,
            java.time.Duration.ofHours(1));
        for (int i = 0; i < 6; i++) assertTrue(capped.rate.acquirePermission());
        assertEquals(cached, capped.display(down, 900));
        assertEquals(0, calls.get());
        assertEquals(0, capped.breaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test void interruptionPropagatesOutsidePermit() {
        Quotes stopping = new Quotes(() -> 0, d -> {
            throw new InterruptedException();
        }, () -> 10);
        assertThrows(InterruptedException.class, () -> stopping.display(down, 900));
        assertEquals(2, stopping.slots.getMetrics().getAvailableConcurrentCalls());
        assertEquals(1, calls.get());
    }
}
```



## 11. Quick revision

- Allocate one deadline across queueing, execution, retry delay and response work.
- Separate dependency failures, permanent input errors, local rejections and cancellation.
- Count actual attempts all the way to the leaf. Jitter spreads retries. Budgets cap them.
- Limit concurrency and rate separately. Review per-replica limits during rollouts.
- Record breaker outcomes before fallback and expose degraded business results.
- Recover uncertain writes by identity and reconciliation. Probe recovery with bounded useful work.

## 12. References

- [Resilience4j circuit breaker windows and states](https://resilience4j.readme.io/docs/circuitbreaker)
- [Resilience4j retry attempts and interval functions](https://resilience4j.readme.io/docs/retry)
- [Resilience4j bulkhead implementations](https://resilience4j.readme.io/docs/bulkhead)
- [Resilience4j rate limiter cycles](https://resilience4j.readme.io/docs/ratelimiter)
- [Amazon Builders’ Library on timeouts, retries and jitter](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/)
- [Resilience4j 2.3.0 release](https://github.com/resilience4j/resilience4j/releases/tag/v2.3.0)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G03 — Discovery, gateways and configuration](G03-discovery-gateways-and-configuration.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G04 generated.** Next is [G05 — Distributed data and consistency](G05-distributed-data-and-consistency.md) (P0).

**Verification.** Maven 3.9.9 on Temurin 25.0.5.1 ran clean verify with Resilience4j 2.3.0. Six initial tests passed. After adding a configurable refresh period and the rate-exhaustion case, seven passed with zero failures, errors or skips. Time and transport are controlled locally. Breaker timing, real network cancellation, fleet quotas and load behavior remain outside these tests.
