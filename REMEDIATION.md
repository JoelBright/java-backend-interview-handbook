# Technical remediation for Astra

Baseline [independent audit](TECHNICAL_AUDIT.md) at `137b90f`. Severity labels follow the audit. Only H04 was explicitly high priority. Each correction is identified by its unique Git subject below, with abbreviated hashes in the final register. Historical generation and reading records stay unchanged.

## Recovery

Process H04, I05, G01, H02, G07 and A03 in order. Entries without a result are OPEN. Check HEAD against origin/main before resuming. All standalone runs use Temurin 25.0.5.1+2, UTF-8, release 25, strict lint and assertions. Maven runs use 3.9.9 offline clean verify in fresh copies.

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

## Final regression · IN PROGRESS

Run the clean Maven projects and standalone programs, check the report totals, listings, syllabus, links, reading state and remote hashes.
