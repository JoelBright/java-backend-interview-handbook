# I06 — Modernization and technical leadership

## 1. Metadata and learning objectives

Volume I · System design · P1 · Java 25 LTS.

Review G01 boundaries, G11 compatibility and H04 releases. Plan legacy modernization with incremental cutovers, document decisions, prioritize technical debt and mentor reviewers. Prepare evidence-based interview stories without attributing fictional results to your own work.

## 2. Executive overview

A legacy order-support application is difficult to release, yet thousands of customer service transactions depend on it. A rewrite promises cleaner code and shifts years of behavior into one cutover. A modular replacement behind stable routes can reduce that exposure, provided the team knows how to measure compatibility and who owns writes during the transition.

Modernization is an outcome-oriented sequence of changes. State the problem in measurable terms, characterize behavior actually relied upon, deliver one slice, verify it, and bring stakeholders into the trade-off and go/no-go conditions.

## 3. Fundamentals

| Technique | Purpose | Suitable evidence |
|---|---|---|
| Characterization tests | Record current observable behavior | Sanitized fixtures for supported cases and known quirks |
| Strangler Fig migration | Replace one bounded capability at a time | Traffic and effect parity for each slice |
| Adapter or anti-corruption layer | Translate legacy representations into the new model | Contract mappings, failure behavior and ownership |
| Architecture decision record (ADR) | Remember decision, context and consequences | Alternatives, evidence, owner, date and review trigger |
| Technical debt register | Prioritize deferred improvements | Risk, recurring cost, impact and concrete next action |
| Quality gate | Evidence required before moving to a larger cohort | Contract, security, performance, operability and restore criteria |

Dependencies and behaviors are different inventory items. A Maven package tells which libraries exist. Traces, data flow, tests and stakeholder interviews tell which workflows depend on behavior. Do not freeze every accidental legacy bug into a permanent contract. Record which cases are intentional compatibility, which are defects and which need a product decision.

Separate a Java runtime upgrade from domain redesign when feasible. Inventory supported releases, agents, frameworks and native libraries. Compile and run tests on the intended release. Compare defaults, garbage collection, container behavior and diagnostics with representative load. Keep a verified rollback path appropriate to schema and binary compatibility. Avoid claiming the runtime upgrade alone validates data and behavior.

## 4. Internal mechanics

### Worked modernization design

Assume a legacy customer profile subdomain shares a database and synchronous routes with other functions. The target is a bounded replacement of account preferences. Existing clients need stable status, field semantics and permission behavior. Requirements include one write authority per customer, no lost accepted edits, bounded read parity delay and a reversible first cohort. A new standalone service is an option. A clean module in the existing deployable may suffice if the primary pain is testing or code ownership.

```text
client -> compatibility facade / route table
       -> legacy owner (default and unmigrated cohort)
       -> new owner after fenced customer transfer
                       |
                 backfill and tail from source
                       |
             parity checks + revision watermark
```

APIs preserve customer GET and PATCH contracts, including request identity, expected revision and authorized fields. A route maps cohort or account ID to owner and epoch. Old and new stores carry canonical preference revision and values. A validated adapter maps obsolete model fields and defaults. Route by stable account identity so one customer's read/write flows do not split randomly. Log migration differences with identifiers restricted to authorized teams and redact protected fields.

### Parallel validation, cutover and recovery

Extract characterization cases, including missing values, invalid inputs and authorization. Find write paths outside the primary API, such as batch updates and operator tools. Shadow read traffic into the new system under consent and privacy limits and suppress side effects. Compare normalized outputs and age by revision. For backfill take a consistent boundary, tail subsequent mutations and record gaps and conflicts.

At cutover pause or drain writes for the cohort, verify that target revision and business values match, then change ownership with a new epoch and fence old writes at the data boundary. A router update alone cannot prevent a delayed request to an old process. A fencing token is useful only if the protected store rejects stale epochs while authorizing the actual mutation. Increase exposure gradually and verify errors and integrity. Rollback after new writes must include reconciled reverse replication or another compatible authority transfer. If that is impossible, stop exposure and fix forward rather than routing writes to stale data.

### ADR and ownership

Example ADR records the accepted decision to migrate preferences by cohort with one owner per account. Context is frequent conflicting deployments and a shared table with external writers. Alternatives are a whole-system replacement, a modular refactor on the old datastore and incremental cohort transfer. The chosen plan requires a write-path inventory, versioned adapters, shadow reads, ownership fencing and rollback rehearsal. Its consequences include temporary duplicate infrastructure and maintenance of mapping rules. Revisit if parity cannot be measured or the adapter outlives its retirement milestone.

Name a product owner for semantics, an engineering owner for migration, an operations owner for on-call and a data owner for access and reconciliation. Use shared completion evidence. For example accept trial cutover only when compared revisions match for a representative cohort, expected defect and security gates pass, delay meets the agreed threshold and recovery is rehearsed. State independently what remains unknown. Do not use a percentage gate alone for data integrity.

### Code review, mentoring and prioritization

Review correctness, invariants, tests, data safety and operability before stylistic issues. Make blocking concerns explicit with a reproducible failure or requirement. Distinguish suggestions from needed changes. Keep changes small and tied to a migration phase. Pair on the first difficult review or recovery exercise, let the engineer drive the next one, and record the pattern in a short runbook. Mentoring improves independent ownership when the learner can explain the trade-off, run the check and recover a failure.

Prioritize debt by customer risk, operational toil, change frequency and opportunity cost. Compare a dependency upgrade that eliminates an unsupported platform with a speculative rewrite of a stable module. Negotiate incremental investment tied to observable outcomes and a review date. Share what changes for support, customer experience, security and budget. Manage uncertainty by making reversible decisions small and irreversible decisions legible.

## 5. Implementation

### Minimal ownership decision

```text
legacy owns cohort at epoch 1
freeze or fence writes, compare matching source revision and values
transfer to new at epoch 2 and reject old epoch
reverse only after legacy has current compatible state
```

In the toy store a synchronized gate owns the route. The reported quiescence and parity are caller-supplied facts, and the accepts query models the decision. A production implementation must validate those conditions with observable durable evidence and make the epoch check atomic with writes. It should use a durable coordination protocol and per-resource enforcement.

### Runnable Java 25 example

Run the [complete program](../../examples/I06-modernization-and-technical-leadership/MigrationGate.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/I06-modernization-and-technical-leadership/target examples/I06-modernization-and-technical-leadership/MigrationGate.java
java -ea -cp examples/I06-modernization-and-technical-leadership/target MigrationGate
```

Expect `parity, cutover, stale writer and rollback gates passed`. Assertions cover same-data lag, same-revision drift, missing quiescence, stale epoch, required rollback compatibility and successful rollback using current data. The lab simulates decision state in one process and does not route real writes.

```java
import java.util.Map;
import java.util.Objects;

public final class MigrationGate {
    enum Owner { LEGACY, NEW }
    record Snapshot(long revision, Map<String,String> values) {
        Snapshot {
            if (revision < 0) throw new IllegalArgumentException("invalid revision");
            values = Map.copyOf(values);
        }
    }
    record Route(long epoch, Owner owner) {}

    static final class Gate {
        private Route route = new Route(1, Owner.LEGACY);

        synchronized Route current() { return route; }

        synchronized boolean transfer(long expectedEpoch, Owner successor,
                Snapshot source, Snapshot target, boolean quiesced, boolean targetCompatible) {
            if (expectedEpoch != route.epoch() || successor == route.owner()
                    || !quiesced || !targetCompatible || !source.equals(target)) return false;
            route = new Route(Math.incrementExact(route.epoch()), Objects.requireNonNull(successor));
            return true;
        }

        synchronized boolean accepts(Owner writer, long epoch) {
            return writer == route.owner() && epoch == route.epoch();
        }
    }

    public static void main(String[] args) {
        if (!MigrationGate.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var authority = new Gate();
        var legacy = new Snapshot(10, Map.of("C","active"));
        var lagging = new Snapshot(9, Map.of("C","active"));
        var drift = new Snapshot(10, Map.of("C","disabled"));
        assert authority.accepts(Owner.LEGACY,1);
        assert !authority.transfer(1,Owner.NEW,legacy,lagging,true,true);
        assert !authority.transfer(1,Owner.NEW,legacy,drift,true,true);
        assert !authority.transfer(1,Owner.NEW,legacy,legacy,false,true);
        assert authority.transfer(1,Owner.NEW,legacy,legacy,true,true);
        assert !authority.accepts(Owner.LEGACY,1);
        assert authority.accepts(Owner.NEW,2);
        var updated = new Snapshot(11, Map.of("C","inactive"));
        assert !authority.transfer(2,Owner.LEGACY,updated,legacy,true,true);
        assert !authority.transfer(2,Owner.LEGACY,updated,updated,true,false);
        assert !authority.transfer(1,Owner.LEGACY,updated,updated,true,true);
        assert authority.transfer(2,Owner.LEGACY,updated,updated,true,true);
        assert authority.current().equals(new Route(3,Owner.LEGACY));
        assert !authority.accepts(Owner.LEGACY,1);
        System.out.println("parity, cutover, stale writer and rollback gates passed");
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Fit | Main cost |
|---|---|---|
| Modularize in place | Change coupling is primary pain and data ownership need not move | Existing deployable boundaries remain |
| Strangler by capability | Clear route or domain seam and ongoing service needed | Temporary coexistence and data/contract synchronization |
| Big cutover | Small bounded system with simple data and permitted downtime | Concentrated migration and rollback risk |
| Runtime and dependency uplift first | Unsupported platform is the main risk | Preserves domain and release issues for later work |
| Replace with managed product | Requirements fit an existing supported system | Integration, portability and contractual constraints |

Compare using stated goals, not fashion. If measurable change lead time improves after modular restructuring and test investment, extra deployment boundaries may offer little benefit. When independent ownership is necessary, estimate migration labor, coexistence cost, on-call ownership and training.

## 7. Production considerations

Use evidence to stage progress. Track defect escape, change lead time, change failure rate, release recovery, cohort parity and user outcomes over comparable periods. Keep baseline, window and definition. Do not attribute all change to modernization while product scope and load also changed. Give stakeholders leading and lagging measures. Track forward progress and retirement dates for dual systems.

Build CI gates from high-risk behavior. Include compatibility across old/new code, data migration, access control and expected performance. A shadow run must not create provider side effects or leak data into a less trusted environment. Capture runbooks for missing records, owner transfer failure, reverse sync and outage at cutover. Make workstream dependencies visible and avoid keeping multiple competing implementations unowned.

For review and mentorship, agree on the team's standard, teach by explaining the violated invariant, and leave reviewers able to distinguish acceptance from optional polish. During incidents use blame-aware language and precise evidence. A person noticing a failure deserves a clear safe escalation route. For stakeholder updates describe current evidence, unresolved risks, cost and concrete release decisions.

## 8. Interview questions and answers

1. **How do you start modernizing a legacy system?** Establish measurable pain and map behavior and dependencies. Choose a reversible vertical slice with a verified acceptance boundary.
2. **What makes Strangler Fig incremental?** Old and new capabilities coexist. A routing seam delegates each slice while the replaced path is retired once the new one is proven.
3. **How do you avoid dual writes?** Define one authority, use reliable change propagation, fence after staged transfer and verify both read and write paths. Temporary fan-out must have a durable consistency protocol.
4. **What is worth documenting in an ADR?** Context, considered options, decision and consequences, owner and when evidence should trigger reconsideration.
5. **How do you plan runtime upgrades separately?** Inventory compatibility, build and run on the target runtime, test high-risk behavior and make a reversible versioned deployment.
6. **What belongs in code review?** Correctness, compatibility, safety, test evidence and maintainability. Mark blocking failures separately from optional feedback.
7. **How do you balance paying debt and delivering features?** Rank risk and repeated cost, offer time-bounded work with measurable outcomes and tie the plan to customer and operational needs.
8. **How do you mentor a less experienced engineer through a migration?** Model one testable slice, pair on the risky decision, then give them ownership with review and rehearsal support.
9. **How can rollback differ from rerouting?** After new writes, the old store needs current data, compatible semantics and a new fenced authority. A traffic switch alone may lose acknowledged edits.
10. **What makes a project story credible?** Explain your exact role, constraints, decisions, outcomes with sources and what remains uncertain. Use a fictional example only as a fictional example.

## 9. Production scenarios

### Leadership asks for a full rewrite within one quarter

Clarify the business deadline and which capability must change by then. Compare a modular remediation and an incremental slice with a full rewrite, including behavior discovery and migration cost. Recommend a first measurable checkpoint and state what could invalidate the approach. Keep rollback and on-call coverage explicit in the schedule.

### Shadow comparisons disagree only for old accounts

Group differences by data shape and revision, then inspect representative cases with authorized masked fixtures. Distinguish lag from semantics. Decide whether to preserve supported behavior or authorize migration of a legacy quirk. Add characterization and target tests and repeat parity before moving that cohort.

### New owner has writes that old does not understand

Stop expanding the cohort. Evaluate whether the new behavior can be represented or safely replayed in legacy. Do not transfer authority while parity is false or mapping impossible. Keep current authority, disable risky behavior and stage a compatible forward repair if needed. Record the decision and tested recovery bounds.

### A review becomes contentious over style while migration risk grows

Recenter on a specific invariant and acceptance evidence. Separate house style from blocking behavior. Pair on a targeted test for the disputed transition, then record the decision and provide a reviewer checklist for future slices. Escalate a business semantics ambiguity to the owner with concrete examples.

## 10. Solved problems

### 1. Decide whether to transfer ownership

Input legacy revision 10 and target revision 9 with equal visible preferences. Hold. Equal values do not establish that the target includes the same committed prefix. Target revision 10 with different preferences also holds. With validated equality, drained writes and compatibility, advance authority from epoch 1 to 2 and reject stale requests. After new changes at revision 11, legacy must match that state and compatibility before receiving epoch 3.

The executable program checks these outcomes. Snapshot comparison is O(n) in the number of entries under normal map equality assumptions and O(n) copy storage for each snapshot. Production can use partitioned reconciliation, cryptographic digest evidence for appropriate canonical output and audited follow-up for mismatches.

### 2. Create an ADR and a reversible rollout gate

Problem is to support modern preferences without rewriting billing. Candidate options are modularize, incremental service migration or full rewrite. Workload and ownership justify an incremental migration only if adapters contain shared writes. Record that dependency as an entry gate. Pilot an identified account cohort, check exact parity at watermark for each account, rehearsal of reverse transfer and business request error thresholds with representative volume. Freeze ownership transfer if any integrity mismatch is unresolved.

Leave a rollback descriptor naming authoritative epoch, state boundary and operator. Test a missing bulk writer, replication delay and a target-only preference field. If old code cannot represent it, keep the new capability disabled until the return path is intentionally retired.

### 3. Prepare an evidence-based interview story

Use a situation, task, action and result structure. A fictional example could describe moving one preferences cohort behind a facade. The engineer owned map reconciliation and cutover tests. The team chose to compare values and source revisions and rejected a first cutover because a batch update path was absent. After adding it, transfer advanced with preserved parity on the tested cohort. This is a sample narrative, not a claim about your work or quantified production outcome.

For a real story gather a redacted decision record, test evidence and a metric definition and window if permitted. State which outcome you measured and which you inferred. If there was no reliable before/after measurement, describe verified behavior such as a successful rollback rehearsal and the unresolved cost. Include what you would choose differently given the evidence.

## 11. Quick revision

- Start with measurable pain and supported behavior.
- Create a seam, characterize behavior and migrate a small cohort.
- One write authority per scope and durable fenced transfer.
- Make rollback data-compatible or choose a controlled forward fix.
- Record decisions, owners, mentorship and measurable gates.
- Tell real project stories with precise role and evidence.

## 12. References

- [Martin Fowler on Strangler Fig applications](https://martinfowler.com/bliki/StranglerFigApplication.html)
- [Michael Nygard on documenting architecture decisions](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions)
- [Google engineering practices on code review](https://google.github.io/eng-practices/review/reviewer/standard.html)
- [Google SRE Workbook on canary releases](https://sre.google/workbook/canarying-releases/)
- [Java 25 migration guide](https://docs.oracle.com/en/java/javase/25/migrate/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I05 — Booking and reservation platform](I05-booking-and-reservation-platform.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I06 generated.** Next is [I07 — Multi-region and advanced architecture](I07-multi-region-and-advanced-architecture.md) (P2).

**Verification.** Strict Java 25 build and assertions passed for parity, missing quiescence, stale epochs, compatible cutover and reverse transfer. Data migration, organizational decisions and the project story are fictional designs or training examples.
