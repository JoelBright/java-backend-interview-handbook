# G12 — Scaling and reliability engineering

## 1. Metadata and learning objectives

Volume G · Microservices · P1 · Java 25 LTS · Kubernetes autoscaling terminology.

Review G04 rate and concurrency budgets, G05 replication and G10 SLOs. Size a queue and worker fleet, identify skew that makes aggregate capacity misleading, design overload and recovery behavior, and explain what availability, recovery time objective and recovery point objective each measure.

## 2. Executive overview

A sale sends ten times the usual order traffic. Stateless API pods scale, but the inventory database saturates and all requests wait. A backlog survives the sale and prolongs the incident. Scaling helped admission at the edge while widening demand at the choke point.

Model work from entrance to completion. Count the real scarce resources per request. Place bounds on admitted work and preserve a useful subset of service under overload. Measure recovery against business outcomes, including backlog drain and the state available after a restore.

## 3. Fundamentals

| Term | Meaning in an order system |
|---|---|
| Arrival rate | Requests or work units offered per unit time |
| Service rate | Work completions per unit time at a specified resources and traffic mix |
| Throughput | Measured completed work. Can fall under overload |
| In-flight work | Executing or waiting admitted work |
| Backpressure | A feedback signal that reduces offered work when downstream capacity is constrained |
| Load shedding | Deliberately refusing or deferring low-value work to preserve capacity |
| Availability | Fraction of requests or time meeting a defined service criterion |
| RTO | Target duration for restoring an agreed service level after a disruption |
| RPO | Target bound on acceptable loss of recent data or state after recovery |

Stateless processes store no exclusive persistent request state. They can keep reconstructible caches or connection pools. Shared durable storage, sessions, configuration and dependent quotas still constrain throughput. Externalize sessions or use a suitable client-held design where authorized. Assume instances can disappear between calls. Use local cleanup and durable progress for operations that span requests.

Little's law gives L = λW for steady state where the populations and rates refer to the same system. At 400 completed requests/s and 150 ms average residence time, expect 60 in flight. It does not predict the 99th percentile or justify sizing a queue to absorb an indefinite arrival surplus. At 1,000 arrivals/s and 800 completions/s, backlog grows by roughly 200 per second while that imbalance persists. Queues move the timing of work, consuming memory or storage and adding latency.

Availability can be measured over a window. A 99.9% time-based target over a 30-day month permits 43.2 minutes unavailable under that model. A request-based indicator can yield a different number when volume varies. Multiplying component availabilities assumes independence and that all must be working. Shared networks, storage and credentials create correlated failures.

## 4. Internal mechanics

### Scalable sale design

```text
customer -> regional load balancer -> stateless order API
                              |              |
                     admission and quotas    +--> short order + outbox commit
                                                -> bounded publish workers
-> accepted operation and status link                 |
                                          key-partitioned booking queue
                                            | workers with per-SKU limits
                                            +--> inventory and payment owners
```

Assume stock cannot be oversold, admitted orders have a durable status, and abandoned offers may expire before processing. A client sends `POST /orders` with a stable idempotency key. Return 202 only after durable acceptance and return explicit refusal when admission cannot guarantee the advertised processing window. `GET /orders/{id}` returns pending, confirmed or expired. Store tenant, operation ID, SKU, status, deadline and order revision in the owner. Workers claim inventory with an atomic condition and process provider calls under stable identities. Do not expire a command locally when a side effect is already uncertain. Reconcile the outcome.

Round robin spreads requests when costs are comparable. Least outstanding work can adapt to uneven cost but only sees the load its measurements capture. Consistent hashing provides cache affinity with less redistribution when members change. It also concentrates a hot key. Readiness should reflect the capacity to serve, with anti-flap behavior and drain. A rollout takes traffic off instances gradually while existing work finishes under a deadline.

### Demand, queues and scaling

Use bounded queues measured in bytes, records, age and downstream resource time. Set an admission policy from acceptable wait and durable capacity. Reject expired work, report overload with appropriate 429 or 503 and constrain retries. Backpressure can use receiver credits, bounded concurrency, paused fetch or utilization feedback. A producer that ignores the signal needs enforced admission. Reserve capacity by class and tenant for critical work, recovery and status.

A queue backlog observes past demand. Use both age and arrival/completion rates. Add worker replicas only if work is parallelizable and downstream can absorb it. Kubernetes HPA periodically recomputes replicas using observed metrics relative to targets. For a single comparable metric a simplified expression is ceiling(current replicas × current metric / desired metric). Tolerance, missing metrics, readiness and stabilization influence actual behavior. Scaling delay includes detection, scheduling, startup, readiness and warm-up. Admission and spare capacity cover that interval. Set scale-in policies to avoid repeated queue growth and redistributing in-flight work too aggressively.

A partition becomes hot when its work demand exceeds its serial or allocated capacity, even when the rest of the fleet is idle. Inspect per-key samples and per-partition age and throughput. If strict per-key ordering is required, optimize the ordered path, allocate rights ahead of time or change the workflow contract. Salting keys only works when work can be recombined safely. Increasing partition count may require a migration boundary to preserve the old order.

### Failure and recovery

Cover zone failure with enough healthy spare capacity and dependency quotas. Avoid routing all traffic instantly to a region that cannot handle it. Restore response capacity and the ability to resolve in-flight state separately. Restore data into isolated resources and verify point-in-time state and expected identities. Promote a safe writer, fence the old writer, then route measured traffic with guardrails. Reconcile commitments missing at the recovery point using accepted operation IDs and provider evidence.

For a primary data loss, RPO concerns what can be lost. RTO includes detection, decision, restore or promotion, validation and traffic acceptance. Include backlog recovery if normal service requires it. Asynchronous replication can reduce restore time while leaving a nonzero loss window. Backups protect against replicated corruption if an earlier verified recovery point remains usable. A drill should prove restore, application invariants and authority transfer under explicit clocks.

## 5. Implementation

### Minimal backlog check

```text
start=500, arrivals=700, service=600 -> 600 remain
next arrivals=700, service=1000 -> 300 remain
next arrivals=700, service=1100 -> 0 remain
```

The formula uses effective service and runnable work within a measurement interval. A real worker fleet experiences warm-up, retries, slow tasks and expiration. Track those explicitly before predicting recovery.

### Bounded queue for two partitions

The example runs with separate queues for a hot and an unrelated partition. Capacity is modeled as instantaneous completions per tick. Each tick drops expired jobs, finishes up to the capacity and preserves the relative order of survivors. The deadline at exactly the tick time is expired. In this model accepting a job is a local admission decision. A production accepted order requires a durable record and durable recovery.

### Runnable Java 25 example

Run the [complete program](../../examples/G12-scaling-and-reliability-engineering/QueueModel.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/G12-scaling-and-reliability-engineering/target examples/G12-scaling-and-reliability-engineering/QueueModel.java
java -ea -cp examples/G12-scaling-and-reliability-engineering/target QueueModel
```

Expected output is `bounded admission, expiry, isolation and backlog passed`. The assertions cover full queues, expiration behind live work, admission at the boundary, unrelated-partition progress and backlog drain. No threads, broker or autoscaler are started.

```java
import java.util.ArrayDeque;

public final class QueueModel {
    record Job(String id, long deadline) {}
    record Tick(int done, int expired, int waiting) {}

    static final class Partition {
        private final int limit;
        private final ArrayDeque<Job> waiting = new ArrayDeque<>();
        private long now;

        Partition(int limit) {
            if (limit < 1) throw new IllegalArgumentException("positive queue limit required");
            this.limit = limit;
        }

        boolean offer(String id, long deadline) {
            if (deadline <= now || waiting.size() == limit) return false;
            waiting.addLast(new Job(id, deadline));
            return true;
        }

        Tick drain(long time, int capacity) {
            if (time < now || capacity < 0) throw new IllegalArgumentException();
            now = time;
            int expired = 0;
            int done = 0;
            int jobs = waiting.size();
            for (int i = 0; i < jobs; i++) {
                Job job = waiting.removeFirst();
                if (job.deadline() <= now) expired++;
                else if (done < capacity) done++;
                else waiting.addLast(job);
            }
            return new Tick(done, expired, waiting.size());
        }
    }

    static long backlog(long queued, long arrivals, long capacity) {
        if (queued < 0 || arrivals < 0 || capacity < 0)
            throw new IllegalArgumentException("negative volume");
        long offered = Math.addExact(queued, arrivals);
        return offered > capacity ? offered - capacity : 0;
    }

    public static void main(String[] args) {
        if (!QueueModel.class.desiredAssertionStatus())
            throw new IllegalStateException("enable assertions with -ea");
        Partition hot = new Partition(3);
        Partition other = new Partition(3);
        assert hot.offer("A", 2);
        assert hot.offer("B", 10);
        assert hot.offer("C", 1);
        assert !hot.offer("D", 5);
        assert other.offer("E", 10);
        assert hot.drain(1, 0).equals(new Tick(0, 1, 2));
        assert other.drain(1, 1).equals(new Tick(1, 0, 0));
        assert hot.offer("D", 5);
        assert hot.drain(2, 1).equals(new Tick(1, 1, 1));
        assert !hot.offer("stale", 2);
        assert hot.drain(3, 1).equals(new Tick(1, 0, 0));
        assert backlog(500, 700, 600) == 600;
        assert backlog(600, 700, 1000) == 300;
        assert backlog(300, 700, 1100) == 0;
        try {
            hot.drain(2, 1);
            throw new AssertionError("accepted elapsed time regression");
        } catch (IllegalArgumentException expected) {
            assert hot.drain(3, 0).waiting() == 0;
        }
        System.out.println("bounded admission, expiry, isolation and backlog passed");
    }
}
```

## 6. Alternatives and trade-offs

| Decision | Strength | Cost |
|---|---|---|
| Scale vertically | Raises one instance's resource ceiling with few topology changes | Hardware ceiling, possible restart and large failure domain |
| Scale stateless replicas horizontally | Spreads CPU and failure exposure | Shared state and dependencies can dominate |
| Keep a bounded wait queue | Absorbs short bursts and smooths arrival jitter | Adds latency, requires cancellation and capacity limits |
| Refuse immediately | Protects processing capacity and tight deadlines | Leaves callers to retry or receive a degraded result |
| Regional active-passive | Simpler write authority and recovery topology | Promotion time, spare capacity and possible data loss |
| Regional active-active | Local capacity and potentially faster traffic recovery | Conflict rules, shared dependency risks and operational complexity |

Choose based on the resource and business invariant. Pre-scaling a known event can be valuable when warm-up is long. Autoscaling handles variation after signals arrive. Combine both with admission for unexpected spikes and with quotas for hard downstream limits.

## 7. Production considerations

Profile workload by operation class, cost and fan-out. Derive a tested sustainable throughput per instance at a latency objective. Include headroom for rolling restarts, loss of the largest planned failure domain and one-off maintenance work. Capacity plans need a stated load mix, growth assumption and safety margin. Validate with controlled load tests and synthetic data.

Measure edge arrivals, admission refusals, completion rate, oldest work, local queue wait, partition skew, pool waits, service time and saturation. Observe per-tenant fairness without adding unbounded dimensions. Backlog age and work volume can disagree when tasks differ in cost. A 10,000-event queue may contain ten minutes of work or ten seconds. Sample actual work categories.

Use health signals with distinct purposes. Readiness removes a pod from serving. Liveness may restart an unrecoverable process. Restarting every overloaded but functional instance can reduce capacity and amplify the incident. A slow start should have sufficient startup time. Drain carefully so worker membership, queue leases, HTTP keepalives and progress respect deployment deadlines.

Maintain recovery runbooks covering authority, DNS or route changes, replication state, dependency credentials, tolerable data loss, verification and return to steady state. Regular restore drills should use data volume representative of recovery needs. Record assumptions for bandwidth and replication lag. An unchanged RTO target can become unrealistic as data grows.

## 8. Interview questions and answers

1. **Why can increasing replicas make an incident worse?** Each may open more database connections or issue more retries. A shared bottleneck then spends more time on waits and contention. Bound fan-out based on the scarce dependency.
2. **Should a queue always grow during a burst?** It can absorb bounded work completing inside deadlines. Reject or trim work when wait exceeds usefulness or capacity.
3. **How do you distinguish utilization from saturation?** Utilization describes occupied resource share. Saturation shows queued or delayed demand. A short queue at high utilization and an increasing queue at that same utilization demand different actions.
4. **What scale signal fits a worker?** Backlog age, rate difference and actual per-worker capacity often reflect its work better than CPU by itself. Downstream saturation should gate growth.
5. **Is a stateless API free to retry after failover?** Only when the operation's effect is safe to repeat. Store durable identity and status outside an individual process.
6. **Why might a hot partition survive fleet expansion?** Its owner or strict key ordering imposes a narrower ceiling. Increase parallelism only where its invariant permits it.
7. **Can 99.99% SLO imply zero data loss?** Availability measures a service outcome over a window. RPO is an independent durability objective under recovery.
8. **How do you size spare capacity across three zones?** Plan the peak at the target service level on the two smallest surviving zones, with extra allowance for warm-up and shared dependencies.
9. **What distinguishes rate limiting and backpressure?** A rate limit enforces a chosen allowance. Backpressure communicates constrained capacity to reduce incoming work. A dynamic limit can act on the signal.
10. **How do you prove RTO?** Drill the whole sequence under representative load and data, timing from detection criteria through safe service restoration. Include unresolved transactions and dependencies in exit criteria.

## 9. Production scenarios

### New replicas stay idle and one queue keeps growing

Inspect assignments and per-key age. Measure work per partition and consumer processing rate. If one key is serial, tune its handler, isolate it, preallocate independent rights or redesign the partition key with a migration boundary. Extra workers only help partitions that can move.

### A new region is healthy until failover

Check its dependency quotas, replicas, binary/config versions and warming needs. Promote a bounded cohort and compare progress and error budget. If expected capacity is insufficient, preserve critical writes and status reads while shedding lower-priority requests. Keep authority checks in place through return to normal.

### Autoscaler repeatedly adds and removes pods

Compare scaling signal with cold start, lease redistribution and completion rate. A scale-out can initially raise lag while partitions rebalance. Increase scale-in stabilization or use a better demand signal and set minimum capacity based on tested startup time. Observe the next cycle under an equivalent workload before calling it resolved.

### Restored orders lack provider-confirmed payments

Identify the last safe application revision and compare provider operation IDs against accepted transactions. Resume under fenced write authority. Query uncertain payments using existing identities and place mismatches into reconciliation. A fresh charge could duplicate a payment already recorded by the provider.

## 10. Solved problems

### 1. Size for a zone loss

A stateless replica sustains 180 orders/s at the latency target. Reserve 25% of that rate for variability, yielding 135/s usable. Peak is 1,050/s. With three equal zones and one lost, two zones must each supply at least ceil(1,050 / (2 × 135)) = 4 replicas. Deploy twelve total for the equal distribution model. Losing one zone leaves eight replicas and 1,080/s usable. A rollout requiring one more unavailable replica lowers that to 945/s. Pause rollout under zone loss or provision enough for the combined failure.

This arithmetic assumes one replica's measured throughput applies to the expected workload and the database supports aggregate demand. Test the exact boundary and a skewed zone. For Z unequal zones, sum tested capacities and subtract the largest zone to bound one-zone loss. Time is O(Z).

### 2. Decide whether a queue can meet a deadline

During 90 seconds, arrivals are 700/s and service is 500/s. Backlog accumulates 18,000 jobs. At 900/s service and continued arrivals of 600/s after the burst, drain takes 60 seconds in the fluid model. A workload with a 20-second completion deadline cannot rely on that plan for all admissions. At the burst's tail the queued work alone represents at least 20 seconds at 900/s, before its own processing and other delays.

Place an admission cap using current estimated wait with a margin, decline or explicitly defer excess and prioritize recovery. When service equals arrivals, existing backlog does not drain. The model ignores expiration and overhead. Validate with per-class costs, arrival skew and saturation. The simple calculation takes constant time per interval. The Java fixture shows bounded queue behavior and aggregate recurrence across three intervals.

### 3. Compare RPO and RTO with an observed recovery

A disaster at 14:00 leaves a recoverable image correct through 13:57. Detection is 14:02, recovery is approved 14:07, data becomes valid 14:18, and traffic serves the specified operations at 14:24. Observed data gap is three minutes. Observed recovery to that service level is 24 minutes if the objective starts at disruption. Against targets RPO five minutes and RTO 20 minutes, the first passes and the second fails.

Identify the largest actionable interval and repeat. The 11-minute data recovery window might fall with a warm standby, while decision rehearsals address the five-minute approval interval. Test whether backlog and unresolved payments violate the agreed exit criteria. If the restored service accepts responses but cannot complete orders, the stated RTO endpoint needs correction.

## 11. Quick revision

- Estimate work after fan-out, retries and dependency limits.
- Keep queue sizes and residence time bounded.
- Diagnose skew before expanding a fleet.
- Plan admission for the time before new replicas are ready.
- Schedule capacity for deployment and failure at the same time.
- Measure data loss, restoration time and backlog recovery distinctly.

## 12. References

- [Kubernetes Horizontal Pod Autoscaling algorithm and behavior](https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/)
- [Google SRE on handling overload](https://sre.google/sre-book/handling-overload/)
- [Google SRE on addressing cascading failures](https://sre.google/sre-book/addressing-cascading-failures/)
- [AWS recovery strategies and recovery objectives](https://docs.aws.amazon.com/whitepapers/latest/disaster-recovery-workloads-on-aws/disaster-recovery-options-in-the-cloud.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G11 — Microservice testing and evolution](G11-microservice-testing-and-evolution.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G12 generated.** Next is [G13 — Advanced distributed architecture patterns](G13-advanced-distributed-architecture-patterns.md) (P2).

**Verification.** Strict Java 25 compilation and assertion-enabled execution passed the queue, expiry, monotonic time, partition isolation and backlog checks. The scan uses O(q) time per tick for q queued jobs and O(q) stored work. Kubernetes scaling, production capacity and disaster recovery timings are analytical examples.
