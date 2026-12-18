# Technical remediation for Astra

Baseline [independent audit](TECHNICAL_AUDIT.md) at `137b90f`. Severity labels follow the audit. Only H04 was explicitly high priority. Each correction is identified by its unique Git subject below, with abbreviated hashes in the final register. Historical generation and reading records stay unchanged.

## Recovery

All six entries passed in audit order. Each correction was pushed and its remote SHA checked before continuing. Verify the report checkpoint with git rev-parse HEAD and git ls-remote origin refs/heads/main. All standalone runs use Temurin 25.0.5.1+2, UTF-8, release 25, strict lint and assertions. Maven runs use 3.9.9 offline clean verify in fresh copies.

## Optional integration backlog

All seven remaining [scenarios](AUDIT_BACKLOG.md) are DEFERRED ENHANCEMENT. G07 multi-broker ISR and reassignment, G08 uncertain transaction recovery, G09 TLS binding and key rotation, G10 wire propagation and exporter loss, H01 in-flight drain and DNS, H02 live admission and scaling, and I07 multi-process failover each require a wider environment than the corresponding local contracts. G07 batch offsets and H02 offline mutations are required below. I05 real lock contention is required. I04's independent race passed in the audit and is separate from these seven.

## Corrections

### H04 · High priority · FIXED AND VALIDATED

`Fix H04 release arithmetic` updates ReleaseGate.java and the chapter proof and listing. The audit GateProbe printed PROMOTE then ROLLBACK and the new main assertion failed. Scaling the signed difference by 10,000 overflowed. Reducing the ratio to 1/2,000 keeps both operands in range under the existing guards. Strict javac and java -ea passed both billion-request directions and five-point equality. Stopping exposure still grants no authority to deploy an incompatible binary.

### I05 · Time-of-decision limitation · FIXED AND VALIDATED

`Fix I05 eligibility after lock waits` updates Booking.java, BookingTest.java and both chapter listings. A caller timestamp remained eligible across a row lock. After a cleanup-service startup timeout and an inconclusive activity snapshot, lockWaitCrossesExpiry used live ungranted locks and observed true instead of false. Confirmation and expiry now sample database time under the row lock in one transaction. Only boundary tests inject fixed clocks. Java 25 clean verify passed 3/3 on disposable PostgreSQL 17 including refusal after waiting, expiry, reclaim, stale retry and replacement confirmation. The cutoff is decision time. Provider compensation and uncertain commit reconciliation remain external.

### G01 · Snapshot boundary · FIXED AND VALIDATED

`Validate G01 snapshot history` changes ReservationCutover.java and the worked cutover proof and listing. The negative receipt probe in main failed with missing IllegalArgumentException because a signed sum allowed inflated stock. Reuse Command validation, bound inventory and reconstruct the strictly decreasing acceptance chain with reachable rejections. Strict compilation and assertions passed malformed cases, maximum capacity, original replay and reverse transfer. A feasible history cannot authenticate the source or detect an equally sized identity substitution.

### H02 · Offline validation boundary · FIXED AND VALIDATED

`Check H02 scaling inputs` updates verify.py and the chapter listing, CPU syntax and verification. Presence-only CPU and name-only target checks missed zero and StatefulSet. New test_cpu_quantity and test_scale_target_identity exposed 11 failing subcases before correction. Compare the full Deployment reference and check positive millicores against the limit. All five tests passed including offline rendering of five objects. The fixture supports a documented quantity subset. Live admission and scaling remain untested.

### G07 · Reuse hazard · FIXED AND VALIDATED

`Commit only processed G07 retry offsets` corrects OrderLogTest.java and the chapter walkthrough and listing. OrderLog.collect returns whole polls. The original single-record fixture masked the error. With three pending records, groupProgressAndIndependentReplay expected offset 3 and saw 4 because commitSync() advanced all positions. Commit only the first completed A offset plus one. Java 25 clean verify passed 1/1 with both committed positions checked, two pending records recovered and six replayed independently. One disposable broker, stable ownership, sequential processing.

### A03 · Strict-build warning · FIXED AND VALIDATED

`Exercise both A03 resources under strict lint` updates the embedded ResourceDemo.java in section 5.2. Unused handles produced four [try] warnings and failed javac --release 25 -Xlint:all -Werror. Both bodies now check open state. The successful body also checks the suppressed message. The same strict command passed and java -ea printed body, close B, close A in order. All seven chapter programs passed. ResourceDemo also compiled for release 8 without native Java 8 execution.

## Other observations

No additional confirmed implementation failures appear in the audit. I04 InventoryTest's supplemental release versus fulfillment race passed independently. Retaining a permanent race case is a DEFERRED ENHANCEMENT. F05 search.py recovered unchanged after startup and PUT timeouts. Configurable waits and phase diagnostics are a DEFERRED ENHANCEMENT. Inspect the index before replaying an uncertain write. B07 CheckoutStall event counts are observations only. The audit preserves the original evidence for these cases.

## Astra verification report · 18 December 2026 · FIXED AND VALIDATED

The regression target is `65b09ca`. The report checkpoint changes only this file. Compare with `137b90f` using `git diff --stat 137b90f` and inspect each correction with `git show <hash>`.

| H04 | I05 | G01 | H02 | G07 | A03 |
|---|---|---|---|---|---|
| `73ae245` | `573496c` | `0b22af2` | `af22c4b` | `e8bb59c` | `65b09ca` |

| Check | Audit | Final | Evidence |
|---|---:|---:|---|
| Standalone Java executions | 169 | 169 | Same 39 chapters and entry points, all exited successfully |
| Maven projects | 20 | 20 | All clean builds successful |
| Maven tests | 141 | 142 | I05 added one contention test. G07 extended its existing test. Zero failures, errors or skips |
| H02 offline tests | 3 | 5 | Two new mutation tests, all five passed |
| Matched lab files | 145 | 145 | Edits in place, A03 remains embedded |
| Local links | 1,013 | 1,015 | Two new tracker links to audit and backlog |

### Reproduction and scope

- Extract the runnable A–D listings per chapter, compile together within each chapter and run the standalone examples in G–I. Use `javac -encoding UTF-8 --release 25 -Xlint:all,-preview -Werror` and `java -ea`. Only B06 StructuredQuote needs separate compilation and execution with `--enable-preview`. Use one carrier for MonitorProbe, input 32 for AllocationReplay and the profile recording for CheckoutStall. The final sweep used `-XX:TieredStopAtLevel=1` to reduce JVM warmup. No timing conclusions follow.
- With local Docker and cached dependencies, run `mvn -B -ntp -o clean verify` in a fresh tracked copy of each lab with a POM. Compare XML totals per project with the audit. In chapter order E01–E11 passed 12, 12, 10, 17, 9, 11, 17, 9, 6, 11, 4. G02, G04 and G07–G11 passed 4, 7, 1, 1, 2, 1, 3. I04 and I05 passed 2 and 3. The two audit-only IndependentTest probes were outside the 141. The retained E05 focused report had only two methods. All nine ran here.
- Run H02 verify.py with kubectl on PATH. Run `python tools/audit_handbook.py` at the root. All 68 chapters matched syllabus IDs, titles, priority and order, with 13 sections, navigation, LTS markers, paths and anchors intact. Volume counts A–I are 8, 7, 7, 5, 11, 5, 13, 5 and 7. Reviewed the six changed chapters against their required topics. The other 62 were unchanged.
- PROGRESS.md remains byte-identical with zero confirmed reads. The original audit, backlog, plan, index and version records remain intact. Unaffected non-Java infrastructure exercises and separate benchmark runs retain historical evidence. No live cluster or provider behavior is claimed.
