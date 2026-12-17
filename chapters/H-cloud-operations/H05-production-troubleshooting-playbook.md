# H05 — Production troubleshooting playbook

## 1. Metadata and learning objectives

Volume H · Cloud and operations · P1 · Java 25 LTS · Kafka 3.9 and PostgreSQL 17 operational terminology.

Review G04 admission and retries, G10 telemetry, G12 capacity and H02 Kubernetes. Triage high latency, database pool exhaustion, memory pressure, Kafka lag, retries and failed deployments. Capture evidence before mitigation and verify the underlying business outcome after recovery.

## 2. Executive overview

Order completion falls after a rollout. CPU remains low. The pool fills, Kafka lag grows and retries triple. Each symptom can be real even if most are secondary consequences. Find the earliest constrained boundary and the feedback that propagates it. Stop the feedback, recover useful traffic and preserve enough evidence for a cause analysis.

An incident owner coordinates timeline and decisions. Responders use bounded and reversible interventions. A hypothesis should predict a measurement that distinguishes it from competing causes.

## 3. Fundamentals

| Observation | Candidate explanations | Evidence to separate them |
|---|---|---|
| High tail latency | Queue wait, slow downstream, GC, lock contention | Edge vs app time, spans, wait categories, allocation and GC |
| DB pool exhaustion | Slow query, idle transaction, leak, retry-heavy caller | Pool lease age, waiters, DB wait events, traces |
| Memory pressure | Retained heap, allocation spike, native buffers, queue growth | Post-GC occupancy, cgroup use, thread/direct buffer metrics |
| Kafka lag | Higher ingress, slow consumer, crash or hot partition | Per-partition rates, event age, assignment, commit and rebalance |
| Retry storm | Timeout misconfiguration, overload or multi-layer repeats | Attempts/logical requests, reason and layer, previous change |
| Failed deploy | Bad image, config, schema, readiness or insufficient surge | Revisions, conditions, previous logs, compatibility and capacity |

Treat telemetry timestamps, missing samples, counters and resets explicitly. Always compare the same time interval, region, version and operation. Use a control cohort or baseline with similar traffic. Avoid taking a support action solely from aggregate CPU or one trace.

## 4. Internal mechanics

### Triage path

```text
user impact -> edge good rate + latency + traffic
               -> affected cohort and first bad time
               -> traces + queues + lease/CPU/memory evidence
               -> plausible mechanism and bounded intervention
               -> durable outcome + backlog + dependencies recover
```

Stop major simultaneous changes. Define severity, scope and owner, capture onset and recent deploys, and compare before/after. Preserve workload revisions, relevant logs and metric intervals before restarting. Escalate when blast radius expands or evidence involves a safety or integrity risk. Mitigation can precede root cause when the intervention is safe and the user impact urgent.

### Database and memory

Check pool active, idle, waiters, lease and acquire duration. Use database-side activity and wait categories to distinguish query CPU, locks and idle transactions. In PostgreSQL, `pg_stat_activity` and `pg_locks` show session and lock details under authorized permissions. Be careful with raw queries and sensitive values. Look for transactions holding leases across downstream network calls. Increasing pool size can worsen DB saturation. Reduce work, close leaked sessions safely under the operational runbook or roll back a bad release before changing shared limits.

Compare memory after full collection with allocation rate, process resident memory and cgroup usage. A growing post-GC floor suggests retained heap. A flat heap with rising cgroup usage suggests native memory, page cache or other processes. Sample first. Java thread and JFR observation can impose overhead, and heap dumps can contain sensitive data and exhaust disk. Use authorized diagnostic windows and access-controlled storage. For a local disposable JVM, examples are `jcmd PID Thread.print` and `jcmd PID JFR.start name=sample settings=profile duration=30s filename=sample.jfr`. Native memory tracking needs the appropriate JVM configuration at startup for useful `VM.native_memory` output. Avoid collecting a heap dump by default during memory exhaustion.

### Broker and retry feedback

Use per-partition consumer lag and oldest event age, compare input and completions, inspect assignment and max poll intervals and sample handler durations. Compare a blocked partition's logs for poison data or external wait. Some commits advance while business work remains incomplete. Verify durable effects before treating lag as recovery. If rebalance frequency increases, correlate deployments, member departures and long poll handling.

Retries multiply offers. Examine original and physical attempt rates at gateway, client and broker, and look for short timeout or fallback changes. Disable or narrow a layer under approved recovery controls, preserve idempotent recovery, and measure whether dependency completion improves. A breaker opening can be a protective result. Opening alone does not explain which dependency behavior started the episode.

### Deployment diagnosis and post-incident review

Compare a stable revision and the latest candidate with matched workload. Check release digest, effective configuration, permissions and migration state. Inspect target readiness, previous logs and image pulls. Roll back only where current data and events remain compatible. Consider disabling an affected flag or routing away from a small cohort. Verify the new deployment state and previously accepted orders after recovery.

Build a timeline of evidence, symptoms, interventions and outcomes. Separate immediate trigger, causal mechanism, contributing conditions and missing safeguards. A causal claim should explain how a release or load change creates the physical bottleneck, and predict what should change after mitigation. Assign actions with evidence-driven acceptance conditions and a responsible owner. Preserve uncertainty rather than forcing one root cause.

## 5. Implementation

### Minimal evidence record

```text
interval 14:10 to 14:11 UTC, order API, selected region
500 logical requests, 1,100 physical attempts, 24/24 leases, 17 waiters
700 broker arrivals, 400 effect completions, 900 MiB of 1,000 MiB used
stable 4 bad / 400 requests, candidate 15 bad / 100 requests
```

Evidence suggests simultaneous retry pressure, lease contention, growing work and a candidate regression. The figures do not establish which event initiated the incident. Retrieve release timeline, dependency spans and wait evidence, then test a reversible hypothesis.

### Executable evidence interpretation

The local fixture flags threshold conditions on a consistent synthetic snapshot and tests recovery, insufficient samples and invalid counts. The lag comparison assumes matching eligible work counts and no discarded or quarantined records in that interval. Real broker offsets and completion metrics can disagree due to retries, duplicates and retention.

### Runnable Java 25 example

Run the [complete program](../../examples/H05-production-troubleshooting-playbook/IncidentWindow.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/H05-production-troubleshooting-playbook/target examples/H05-production-troubleshooting-playbook/IncidentWindow.java
java -ea -cp examples/H05-production-troubleshooting-playbook/target IncidentWindow
```

Expect `multi-signal, recovery and sparse evidence checks passed`. Empty signal output for missing data is unknown and should be reported separately in a monitoring tool. The simulation uses no live process access or telemetry system and makes no automated remediation decisions.

```java
import java.util.EnumSet;

public final class IncidentWindow {
    enum Signal { POOL_CONTENTION, RETRY_PRESSURE, BACKLOG_GROWTH, MEMORY_HEADROOM_LOW,
                  RELEASE_COHORT_REGRESSION }

    // All rates and counts refer to the same sampling interval.
    record Window(int requests, int attempts, int poolCapacity, int poolLeased, int poolWaiters,
                  int brokerProduced, int brokerCompleted, long currentMemory, long memoryLimit,
                  int stableRequests, int stableBad, int newRequests, int newBad) {
        Window {
            for (long n : new long[]{requests, attempts, poolCapacity, poolLeased, poolWaiters,
                    brokerProduced, brokerCompleted, currentMemory, memoryLimit, stableRequests,
                    stableBad, newRequests, newBad})
                if (n < 0) throw new IllegalArgumentException("negative observation");
            if (poolLeased > poolCapacity || stableBad > stableRequests || newBad > newRequests)
                throw new IllegalArgumentException("inconsistent observation");
        }
    }

    static EnumSet<Signal> signals(Window w) {
        EnumSet<Signal> result = EnumSet.noneOf(Signal.class);
        if (w.poolCapacity() > 0 && w.poolLeased() == w.poolCapacity() && w.poolWaiters() > 0)
            result.add(Signal.POOL_CONTENTION);
        if (w.requests() >= 100 && 2L * w.attempts() > 3L * w.requests())
            result.add(Signal.RETRY_PRESSURE);
        if (w.brokerProduced() > w.brokerCompleted())
            result.add(Signal.BACKLOG_GROWTH);
        if (w.memoryLimit() > 0 && w.currentMemory() >= w.memoryLimit() - w.memoryLimit() / 10)
            result.add(Signal.MEMORY_HEADROOM_LOW);
        if (w.stableRequests() >= 100 && w.newRequests() >= 100
                && (long) w.newBad() * w.stableRequests()
                   > 2L * w.stableBad() * w.newRequests())
            result.add(Signal.RELEASE_COHORT_REGRESSION);
        return result;
    }

    public static void main(String[] args) {
        if (!IncidentWindow.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var incident = new Window(500, 1100, 24, 24, 17, 700, 400, 900, 1000,
            400, 4, 100, 15);
        assert signals(incident).equals(EnumSet.allOf(Signal.class));
        var recovery = new Window(500, 510, 24, 18, 0, 700, 900, 680, 1000, 400, 4, 100, 1);
        assert signals(recovery).isEmpty();
        var missing = new Window(0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0);
        assert signals(missing).isEmpty();
        var smallCohort = new Window(100, 150, 24, 23, 1, 20, 20, 899, 1000,
            100, 0, 9, 9);
        assert signals(smallCohort).isEmpty();
        try {
            new Window(0, 0, 1, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            throw new AssertionError("inconsistent pool accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("multi-signal, recovery and sparse evidence checks passed");
        }
    }
}
```

## 6. Alternatives and trade-offs

| Intervention | When it helps | Risk |
|---|---|---|
| Disable a retry layer | Attempts drive overload and another recovery path exists | May temporarily reduce success for isolated transient errors |
| Shed low-priority work | Useful throughput falls as saturation grows | Requires deliberate client-facing refusal and fairness |
| Roll back a release | Evidence supports candidate regression and data is compatible | Rollback may reintroduce earlier behavior or conflict with migrations |
| Add capacity | The diagnosed bottleneck can scale | Can amplify demand on shared dependencies |
| Pause a consumer | Poison data or bad release endangers effects | Queue ages and retention runway worsen |
| Collect a diagnostic recording | Multiple hypotheses remain and overhead is bounded | Adds load and may capture sensitive material |

Choose the smallest intervention with an observable success test and a known recovery path. Capture evidence before changing variants. If the first mitigation fails, record that observation and reconsider the mechanism.

## 7. Production considerations

Keep runbooks for roles, dashboards, alert thresholds, deployment rollback and data ownership. Maintain safe access to logs and diagnostic tools before incidents. Check version and scope before issuing commands and avoid collecting secrets or entire payloads. Keep telemetry timestamps comparable and tag deployed revision, region and dependency. Measure queue age and user results after the alert subsides.

Avoid broad diagnostic loops on saturated systems. Rate-limit profiling and queries, cap diagnostic output and stop when the evidence answers the question. Prefer isolated reproduction with the same version, data shape and failure conditions. A synthetic load test is useful when it checks the mechanism and recovery, not just that latency rose.

Write remediation verification into the postmortem. For example, a pool fix should show reduced lease hold time, bounded waiters and restored good order rate under the prior workload. Confirm pending operations before ending incident response. Follow up at a defined date to ensure safeguards were adopted and remain effective.

## 8. Interview questions and answers

1. **What do you check first when latency spikes?** Establish user impact, affected operations, cohorts and onset. Compare resource and dependency evidence against the request path.
2. **Why might DB CPU be low while the pool is full?** Sessions may wait on locks, hold transactions idle or be leased during remote calls. Measure wait categories and lease age.
3. **How do you differentiate a heap leak from allocation churn?** Compare post-GC occupancy over time and allocation/GC rates under comparable traffic. Validate retained object evidence under controlled conditions.
4. **What makes Kafka lag a warning rather than a diagnosis?** Both higher arrivals and lower processing can increase it. Skew, commits and effect completion determine the actual blocked path.
5. **How can retries hide the original fault?** Later saturation can dominate errors. Compare first-attempt outcomes, timeout reasons and the release history.
6. **When would you roll back?** After establishing reasonable evidence about a candidate and checking external state compatibility. Verify recovery after reversing traffic or code.
7. **Should every incident begin with a heap dump?** Its overhead and sensitive content make it a targeted diagnostic. Start with existing memory, GC and process data.
8. **How do you know the queue recovered?** Measure age, accepted work, actual committed effects and pending retries. Zero reported lag alone may reflect skipped records.
9. **What makes a good postmortem action?** It addresses an observed mechanism or detection gap, has an owner and can be validated with a specific test or metric.
10. **What do you report when data is missing?** State the missing observation, impact on confidence and next evidence. Unknown is distinct from a healthy measurement.

## 9. Production scenarios

### API tail latency increases after a search release

Split by route and release. Compare attempt count, call durations and response payload sizes. If traces show large payload parsing in candidate instances, cap or roll back the material change. Verify GC and edge tail recover. If the server path stays short, look at ingress waits and client behavior.

### Database pool grows and locks persist

Confirm that waiting and held sessions refer to the same database. Find blocker ownership, query age and transaction history under authorized tools. Coordinate terminating an approved blocker if safe. Reduce incoming work while it rolls back, then verify pool waits and protected writes. Test the changed transaction boundary locally.

### Kafka lag grows on one partition

Compare ingress to successful effects, check the key distribution and assignment history and inspect one failing record under controlled access. A poison record needs durable quarantine and an ordering decision. A hot key needs constrained remediation or repartitioning under a contract. Adding replicas might leave the same partition overloaded.

### Memory kills occur during a rollback

Compare active image, resource limits, time-overlap and code cache or native-memory behavior. A smaller restored JVM limit or extra simultaneous replicas may explain the timing. Keep only valid, healthy capacity online, repair resource settings and rehearse the rollback with representative memory pressure.

## 10. Solved problems

### 1. Compute the likely retry feedback

Given 500 logical requests/min and 1,100 attempts/min, amplification is 2.2. A dependency that can safely handle 700/min sees 400 excess attempts if all reach it. Turning off the redundant layer can bring demand nearer 500/min, but the observed rate depends on admission and retries remaining elsewhere. Compare first-attempt success, throughput and recovery data. The fixture flags more than 1.5 attempts per logical request after 100 requests. Exactly 1.5 does not flag. Test low volume and zero denominator separately. The calculation is constant time.

### 2. Use cohort evidence without overclaiming cause

Stable has 4 bad of 400 (1%) and new has 15 bad of 100 (15%). Both meet the example minimum sample and the newer observed ratio exceeds twice stable. Candidate-specific regression is worth containment and investigation. Check comparable traffic, region and dependency exposure. A cohort of nine bad out of nine lacks the model's chosen evidence minimum and still merits separate integrity checks if known bad effects are verified. Integer comparisons use cross multiplication to avoid rounding. This deterministic gate is not a confidence interval.

### 3. Verify recovery after a lag incident

Before mitigation, 700 arrivals and 400 durable completions per minute grow backlog by about 300/min under the matching-work assumption. After restricting retries, arrivals remain 700 and completions reach 900. A 12,000-job backlog takes roughly 60 minutes at 200/min net drain if rates hold and all jobs remain eligible. Measure oldest age and confirm priority traffic remains useful. If old records expired, establish how customer state is communicated. When queue depth drops abruptly without comparable completions, inspect redrive, retention or dropped events. Calculate using consistent counts and verify at least one durable business outcome.

## 11. Quick revision

- Start with impact, time and cohort.
- Compare request evidence with the physical resource that can constrain it.
- Separate observations, hypotheses, actions and confirmed effects.
- Preserve critical state before making a change.
- Verify recovery at the edge, dependencies, queues and durable outcomes.
- Assign improvements with testable success criteria.

## 12. References

- [Google SRE troubleshooting methodology](https://sre.google/sre-book/effective-troubleshooting/)
- [Google SRE incident response](https://sre.google/workbook/incident-response/)
- [Java 25 jcmd diagnostic command reference](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jcmd.html)
- [Apache Kafka 3.9 monitoring](https://kafka.apache.org/39/operations/monitoring/)
- [PostgreSQL 17 cumulative statistics and activity](https://www.postgresql.org/docs/17/monitoring-stats.html)
- [Kubernetes troubleshooting applications](https://kubernetes.io/docs/tasks/debug/debug-application/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · H04 — CI/CD and safe releases](H04-ci-cd-and-safe-releases.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**H05 generated.** Next is [I01 — System design interview framework](../I-system-design/I01-system-design-interview-framework.md) (P0).

**Verification.** Strict Java 25 build and assertions passed with combined symptom, recovery, sparse data and invalid observation fixtures. No live database, Kafka cluster, JVM process or cloud environment was observed or modified. Commands and production timings are illustrative.
