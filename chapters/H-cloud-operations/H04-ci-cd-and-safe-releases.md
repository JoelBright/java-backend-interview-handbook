# H04 — CI/CD and safe releases

## 1. Metadata and learning objectives

Volume H · Cloud and operations · P1 · Java 25 LTS · Maven · GitHub Actions and Jenkins terminology.

Review G10 SLOs, G11 compatibility and H01/H02 packaging and deployment. Trace source to a verified artifact, choose release gates and rollout methods, understand flags and rollback, and plan a backwards-compatible schema transition.

## 2. Executive overview

A new order service image passes tests, ships to all replicas and begins producing events the previous version cannot decode. Rolling back the pods will not undo the messages. Safe releases require compatibility and bounded exposure across data, configuration and application code.

Build one artifact, identify it immutably and promote the same artifact through checks and progressively larger cohorts. Separate the ability to deploy code from enabling risky behavior. Record what evidence permits a release and what recovery actions remain safe.

## 3. Fundamentals

| Stage | Evidence | Failure action |
|---|---|---|
| CI feedback | Compile, unit, lint and targeted tests | Fix the change before merging |
| Artifact creation | Version, commit, dependency and provenance information | Reject untraceable or mutable artifacts |
| Integration gates | Real dependencies and compatibility matrix | Resolve required contract failures |
| Security quality gates | Dependency/image findings, policy and approved exceptions | Block or explicitly disposition applicable findings |
| Staging and rollout | Configuration, migration, readiness and user SLI observations | Hold, stop exposure or execute approved recovery |
| Production verification | Durable business outcomes and stable resource use | Escalate and verify recovery |

Continuous integration makes changes integrate frequently with repeatable checks. Continuous delivery keeps approved artifacts deployable. Continuous deployment automatically moves qualifying changes into production. Their automation boundaries are team and environment decisions. A pipeline should fail clearly when required evidence is missing.

An artifact digest identifies build output. Provenance ties it to the source and builder context. An SBOM lists constituents and supports triage when vulnerabilities or licensing obligations change. A scan result is one observation at a given time and scope. Inspect policy, database freshness and reachability context without treating a passing scan as a complete security guarantee.

## 4. Internal mechanics

### Build and approval flow

```text
reviewed commit -> clean verification -> image + digest + provenance
          |                                    |
  PR evidence and contracts            scan and artifact policy
                                                |
                                 stage same digest and configuration
                                                |
                             canary -> compare -> promote or stop
                                                |
                            deployment record and recovery checks
```

Assume a Java order API with stable HTTP and Kafka contracts, RDS-backed state and rolling overlap of old and new replicas. Store artifact digest, commit, migration version, flag configuration, cohort and timestamps in the deployment record. The status endpoint reports readiness and version through authorized observability. Operators verify a business operation and confirmed durable result, not only a health URL.

GitHub Actions uses workflows and jobs running on runners with scoped tokens. Keep secret-bearing jobs separate from untrusted pull request code. Pin third-party actions to reviewed immutable commits under your policy and give only required permissions. Protect deployment environments and serialize updates to shared targets using concurrency controls. Jenkins Pipeline defines stages in a reviewed Jenkinsfile with agents and credentials bindings. Keep controllers, plugins and agents patched, separate untrusted jobs and use scoped credentials. Avoid echoing or exposing secrets through logs, process arguments or test artifacts.

Build once per selected commit. Run Maven on Java 25 with reproducible compiler flags, desired integrations and explicit test discovery checks. Build the final container, run a smoke test against it, inspect scan reports and record its digest and platform. A successful rebuild in staging does not prove it is the same artifact. Promote by digest while managing environment configuration and migration state separately.

### Rollout strategies

A rolling deployment replaces a fraction of replicas at a time. Plan surge capacity, readiness and drain, with compatibility for concurrent versions. A non-progressing rollout should stop exposure and prompt mitigation. Blue/green keeps two environments and switches traffic. It simplifies traffic reversal when data and canaries remain compatible, but costs spare capacity and can leave state split across consumers. A canary routes a bounded cohort and evaluates it against compatible baseline traffic and explicit stop conditions.

Choose canary grouping to avoid confusing account mix or geography with a release effect. Compare completion ratio, latency, resource cost and integrity invariants. Instrument baseline and candidate identically. Check metric freshness, sample volume, warning lag and release dependencies. A slow side effect may occur after the observation window. Preserve manual stop authority. A flag can disable a route or new effect without un-deploying code. Flags need safe defaults, ownership, expiry, tests for both states and compatible persisted effects.

### Schema and messaging compatibility

Expand a schema while old code continues functioning. Deploy readers and writers that support both forms, backfill in bounded idempotent batches, verify invariants and run mixed-version tests. Contract only after old readers/writers and rollback needs are retired. Apply similar sequencing to event schemas, status enums and keys. Validate database constraints and locking under transaction mix. A schema rollback that drops accepted data is rarely an acceptable default.

During rollback consider external payments, consumed queue offsets and previously published facts. Reversing traffic does not rewind them. If code rollback is unsafe because writers changed durable data, halt the exposure, disable the affected feature and use a compatible forward fix or explicit business repair. Verify state and completion after remediation.

## 5. Implementation

### Minimal CI stage map

Illustrative GitHub Actions workflow fragment with setup and artifact build stages described separately. The runner image or provisioning step must provide JDK 25 and Maven, and containerized tests need an isolated local engine on that runner. Keep permissions scoped to the job.

```yaml
permissions:
  contents: read
jobs:
  verify:
    runs-on: ubuntu-latest
    steps:
      - name: Verify checked-out Java 25 project
        run: mvn -B -ntp clean verify
```

In a real workflow first check out the exact commit with an approved action and configure Java/Maven. The snippet omits those steps. A Jenkins equivalent uses a declarative stage with the configured Java 25 toolchain and a shell step `mvn -B -ntp clean verify`, followed by publication of test reports and verified image metadata. Both systems enforce required reports and dependency tests from project policy.

### Executable release decision

The example uses two measured windows with eligible request totals and bad outcomes. It holds for stale or insufficient evidence, unhealthy baseline or an incompatible rollback prerequisite. It stops the canary upon a release invariant breach or exceeding absolute or comparative tolerances after prerequisites. ROLLBACK in this model means stop exposure and choose the safe recovery action. It never executes a deployment or migration.

### Runnable Java 25 example

Run the [complete program](../../examples/H04-ci-cd-and-safe-releases/ReleaseGate.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/H04-ci-cd-and-safe-releases/target examples/H04-ci-cd-and-safe-releases/ReleaseGate.java
java -ea -cp examples/H04-ci-cd-and-safe-releases/target ReleaseGate
```

Expect `canary, minimum sample and release safety checks passed`. The fixture checks absolute and comparative thresholds, exact boundary acceptance, no sample, stale metrics, invalid counts and an invariant violation. Counts are bounded to ensure exact integer arithmetic. The thresholds are illustrative decisions, not a statistical test or production recommendation.

```java
public final class ReleaseGate {
    enum Decision { HOLD, ROLLBACK, PROMOTE }

    record Window(long requests, long bad) {
        Window {
            if (requests < 0 || requests > 1_000_000_000 || bad < 0 || bad > requests)
                throw new IllegalArgumentException("invalid counts");
        }

        boolean aboveBudget(int basisPoints) {
            return 10_000L * bad > basisPoints * requests;
        }
    }

    static Decision evaluate(Window baseline, Window canary, boolean invariantViolation,
                             boolean evidenceFresh, boolean databaseRollbackCompatible) {
        if (invariantViolation) return Decision.ROLLBACK;
        if (!evidenceFresh || !databaseRollbackCompatible
                || baseline.requests() < 1000 || canary.requests() < 1000)
            return Decision.HOLD;
        if (baseline.aboveBudget(10)) return Decision.HOLD;
        if (canary.aboveBudget(10)) return Decision.ROLLBACK;
        // After both absolute-budget tests, each bad count is at most 10^6.
        long delta = canary.bad() * baseline.requests() - baseline.bad() * canary.requests();
        boolean excess = 2_000L * delta > canary.requests() * baseline.requests();
        return excess ? Decision.ROLLBACK : Decision.PROMOTE;
    }

    public static void main(String[] args) {
        if (!ReleaseGate.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        Window baseline = new Window(20_000, 10);
        assert evaluate(baseline, new Window(0, 0), false, true, true) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 10), false, false, true) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 10), false, true, false) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 1), true, false, false) == Decision.ROLLBACK;
        assert evaluate(new Window(20_000, 25), new Window(20_000, 25), false, true, true)
            == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 21), false, true, true) == Decision.ROLLBACK;
        assert evaluate(baseline, new Window(20_000, 20), false, true, true) == Decision.PROMOTE;
        assert evaluate(new Window(20_000, 4), new Window(20_000, 18), false, true, true)
            == Decision.ROLLBACK;
        assert evaluate(new Window(1_000_000_000, 900_000), new Window(1_000_000_000, 0),
            false, true, true) == Decision.PROMOTE;
        Window clean = new Window(1_000_000_000, 0);
        Window edge = new Window(1_000_000_000, 1_000_000);
        assert evaluate(clean, edge, false, true, true) == Decision.ROLLBACK;
        assert evaluate(edge, clean, false, true, true) == Decision.PROMOTE;
        assert evaluate(clean, new Window(1_000_000_000, 500_000), false, true, true)
            == Decision.PROMOTE;
        try {
            new Window(4, 5);
            throw new AssertionError("invalid numerator accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("canary, minimum sample and release safety checks passed");
        }
    }
}
```

## 6. Alternatives and trade-offs

| Method | Advantage | Danger to plan for |
|---|---|---|
| Rolling | Incremental replacement on one fleet | Mixed versions, surge pressure and slow recovery if readiness is poor |
| Blue/green | Fast traffic switch with prewarmed target | Higher capacity and shared-state compatibility |
| Canary | Bounded blast radius and comparative evidence | Noisy low volume, uneven cohorts and delayed regression |
| Feature flag | Rapid behavior control independent of rollout | Stale flags and persistent side effects after disabling |
| Roll back code | Fast when data and config remain compatible | Does not undo durable writes or events |
| Forward repair | Preserves new accepted data and corrects incompatibility | Requires time and containment while repair is tested |

Combine methods. For example deploy rolling with an off-by-default flag, enable for a tenant cohort and compare metrics before expanding. Keep a compatible flag fallback across both builds. Record the required database condition and which workloads must pause if the recovery crosses an irreversible boundary.

## 7. Production considerations

Require evidence tied to the release digest and source. Protect package publication and deployment credentials with limited OIDC identity where supported and enforce environment-specific policy. Never run an untrusted fork with access to elevated environment credentials. Pin selected dependencies and validate the runtime image against policy. Use isolated runners for builds that need Docker authority, and discard workspace and credential state after use.

Establish bounded pipeline timeouts and cancellation semantics. If two releases compete, release locks and artifact promotion decisions under the actual deployment controller matter more than which job finishes first. Verify committed versions and status following retries. Put migration idempotency and checks inside managed deployment stages, with progress metadata, rather than hidden shell hooks.

Use representative checks for SLOs, data semantics, duplicate effects, startup latency and queue drain. Test both healthy and degraded verification paths. Select canary intervals that capture features with delayed feedback. Avoid overriding missing data with optimistic defaults. Keep a route to stop canary exposure quickly and verify old version traffic still meets contract.

## 8. Interview questions and answers

1. **Why build once and promote the same digest?** It ties production execution to the byte-level artifact tested earlier. Rebuilds can differ in dependencies, base images or toolchain even with the same source.
2. **What belongs in a quality gate?** Required compilation, repeatable tests, compatibility, reproducible artifact identity and applicable security policy. Define what each gate proves.
3. **How are GitHub Actions and Jenkins different here?** The workflow and runner integration differ. The engineering invariants around artifacts, credentials, reports and required approvals are shared.
4. **Is canary always safer than rolling?** Only when the cohort is representative and exposure can be measured and reversed. A write to shared state can affect users outside the cohort.
5. **Why compare to a baseline?** A region-wide fault can affect both versions. Relative checks help distinguish candidate deltas, while absolute SLO checks prevent promotion when both are unhealthy.
6. **What if canary has zero errors and ten requests?** Evidence is insufficient to support many risk claims. Wait for minimum volume or use other targeted test evidence.
7. **What does a scan gate prove?** It applies defined rules to discovered dependencies and image contents with the scanner's current data. Unknown vulnerabilities and runtime policy remain separate.
8. **Can a feature flag roll back data?** It can stop new behavior but durable effects already written may need reconciliation or repair.
9. **How can a migration be safe to roll back?** Use additive schema changes and compatible old/new access during the rollback window. Remove old fields only after evidence and the required release boundary.
10. **How do you verify recovery after an abort?** Confirm routing, old-version readiness, business outcomes and state integrity. Check the failed version no longer creates effects unless an approved recovery process requires it.

## 9. Production scenarios

### Candidate returns healthy but starts failing to enqueue

Check durable outbox counts and lag under the candidate versus baseline. Pause promotion and isolate current traffic. Triage the relay path, database writes and queue authorization. Keep accepted orders recoverable by resuming outbox publication after fixing the cause. A new replica's health response is insufficient evidence.

### A scan reports a newly disclosed dependency issue after promotion

Identify affected artifact digests and how the dependency is used. Apply the team's security response and record owner, impact and decision. Rebuild a patched version through the same verification and canary gates. If an exception is approved, keep it time-bounded and re-evaluate it against current evidence.

### Old readers fail after a migration closes the rollback window early

Contain the incompatible traffic and assess whether accepted data can still be represented. Reintroduce a compatible projection or use a forward fix. Do not drop new data to regain the old binary shape. Add a staged gate that includes old consumer and rollback compatibility until the planned retirement.

### Canary errors align with a regional outage

Compare baseline and candidate by zone, client population and dependency state. Hold promotion when both are unhealthy. Contain candidate-specific behavior if indicated and route away from the failed dependency only within tested capacity. Re-run the comparison after stable, sufficient evidence returns.

## 10. Solved problems

### 1. Evaluate a synthetic release decision

Input baseline 10 bad of 20,000 and candidate 20 bad of 20,000 yields baseline 5 basis points and candidate 10. The candidate is at the absolute allowance and exceeds baseline by exactly five. The fixture allows equality, so it promotes if evidence is fresh, ample and compatible. With 21 bad it stops exposure. If baseline rises to 25 bad it holds because both comparisons come from an unhealthy period.

The comparison cross-multiplies counts to avoid rounding. With counts at most 10^9 and both absolute checks passed, bad counts are at most 10^6. Each cross product lies in [0, 10^15], so their difference has magnitude at most 10^15. Scaling it by 10,000 could reach 10^19 and wrap a signed long in either direction. Reduce five basis points to 1/2,000 first. Now the left magnitude is at most 2 × 10^18 and the request product at most 10^18. Both fit. Strict greater-than admits equality. Missing metrics or incompatible rollback produce hold. A verified integrity breach stops exposure even if metrics are missing. The calculation takes constant time and memory. For a production decision check interval quality, statistical confidence and expected lag. The fixture does not set those policies.

### 2. Plan a safe price column rename

Input old code reads price_cents, new code wants subtotal_cents. Add the new nullable column. Establish whether meanings match before copying. While both versions exist, ensure the current source of truth is written consistently and the compatible reader can fall back where data is missing. Backfill small idempotent batches, validate totals and check lock time. Enable new reads after parity. Retain the old representation until rollback builds are retired. If subtotal excludes a fee that price included, use a new semantic representation and test both instead of translating blindly.

Test old code with the expanded schema, new code with incomplete backfill, racing writers and a rollback after new writes. Each backfill pass is O(n) rows absent skipped unchanged ranges, with memory bounded by batch size. Track how many rows are pending and how the final cleanup is verified.

### 3. Carry out a canary abort plan

Input candidate serves five percent, shows duplicate shipment requests and has written irreversible provider commands. First stop new candidate exposure or disable that association. Preserve IDs and investigate duplicate effect scope. Restore old code only if it can read and safely handle the current state. Reconcile actual courier results by original keys and issue a separately authorized cancellation if required. Verify no duplicate operations continue and confirm queue offsets and status remain consistent.

Test the abort playbook on an isolated deployment with synthetic records, including an old binary incompatible with the current schema and a feature flag unavailable. Expected output is bounded new exposure and explicit recovery ownership, with durable effects handled under their own rules.

## 11. Quick revision

- Promote the artifact digest and record the data/config state.
- Make each gate say what evidence it needs and what failure means.
- Keep old/new versions compatible throughout rollout and rollback.
- Use meaningful cohorts and compare good outcomes as well as resource use.
- Separate code rollback, traffic stop, flag changes and business remediation.
- Verify recovery against live durable state.

## 12. References

- [GitHub Actions secure use](https://docs.github.com/en/actions/security-for-github-actions/security-guides/security-hardening-for-github-actions)
- [Jenkins Pipeline documentation](https://www.jenkins.io/doc/book/pipeline/)
- [GitHub Actions deployment environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments)
- [Kubernetes Deployment behavior](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/)
- [Google SRE Workbook on canary releases](https://sre.google/workbook/canarying-releases/)
- [GitHub artifact provenance and attestation](https://docs.github.com/en/actions/how-tos/secure-your-work/use-artifact-attestations/use-artifact-attestations)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · H03 — AWS microservice architecture](H03-aws-microservice-architecture.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**H04 generated.** Next is [H05 — Production troubleshooting playbook](H05-production-troubleshooting-playbook.md) (P1).

**Verification.** At one billion requests per window, the regression run stopped exposure for 0 → 1,000,000 bad requests, promoted the reverse and admitted 0 → 500,000.  Strict Java 25 compilation and assertion checks passed for absolute and comparative release thresholds, stale evidence, minimum sample, rollback compatibility and invariant breach. Workflow fragments and deployment actions are illustrative. No hosted CI run or production release was started.
