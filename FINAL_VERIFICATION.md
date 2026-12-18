# Java Backend Interview Handbook · Final technical verification

18 December 2026 · **APPROVED FOR V1.0.0 RELEASE**

All six corrections passed independent review and targeted execution. Each original failure was observable under the relevant conditions. No unresolved audit defect, new regression or mandatory evidence gap was found. The seven integration scenarios remain optional for the handbook's stated teaching scope. This verdict covers the reviewed content. Publication requires separate user approval.

## Scope and evidence

The clean starting checkout and GitHub main both pointed to `b17e697917d99d1150c63b79897176a314293dcc`. I reviewed the seven commits from audit baseline `137b90f` through that checkpoint. Six corrections touched six chapters and six lab files. The remaining file was REMEDIATION.md, the only change in the final checkpoint. The diff contained no unrelated work, credentials, local machine paths or build products. The audit, original backlog, plan, project instructions, README, LTS guidance and reading tracker were unchanged. This review adds only this report.

Fresh runs used Windows 11, Temurin 25.0.5.1+2, Maven 3.9.9 offline, Python 3.12.6, kubectl 1.36.1 and Kustomize 5.8.1. Java 25 remains the baseline. I extracted source from each Git revision into separate scratch directories. The database and broker tests used disposable local Testcontainers on Docker Desktop with no external datasource or active profile override. No live cluster, remote provider or shared database was exercised.

| Evidence | Result | How verified |
|---|---:|---|
| Chapters | 68/68 | Fresh structure, syllabus and navigation checks |
| Standalone Java | 169/169 across 39 chapters | Retained executions reconciled with the audit entry list, source, class files, logs and exit codes |
| Maven | 20/20 projects, 142/142 tests | Retained clean builds and XML reports, zero failures, errors or skips |
| H02 | 5/5 | Fresh offline suite including render |
| Lab listings | 145/145 | Fresh comparison against complete fenced blocks, normalizing line endings and terminal newlines |
| Local links | 1,015/1,015 | Fresh path and anchor checks at the reviewed checkpoint |
| Confirmed reads | 0 | Unchanged PROGRESS.md and matching volume totals |

I inspected the retained standalone and Maven runners. The standalone runner can continue after a failed compilation, so I checked all 169 distinct entries against the earlier audit and required every exit code to be zero. For Maven I matched 117 tracked project files to the build copies, checked each build success marker and Java 25 runtime, and reconciled XML test case counts with the summary. I05 adds one test to the original 141. G07 expands one test. The original audit's two supplemental probes are outside both totals. The two additional local links since the audit come from REMEDIATION.md.

The full execution totals above are historical. Fresh results below are subsets or independent probes and are excluded from those totals. The local build artifacts corroborate the records but are outside Git. Unchanged integration labs, benchmarks and the other 18 Maven projects were not rerun.

### Syllabus and publication checks

`python tools/audit_handbook.py` matched all IDs, titles, priorities and order across the plan, progress, index and chapter files. A through I contain 8, 7, 7, 5, 11, 5, 13, 5 and 7 chapters respectively. All have 13 ordered sections, paired fences, the LTS marker and expected navigation. I07 terminates the sequence.

The script checks that topic lists exist. I also screened all 68 topic lists against chapter prose and reviewed terminology differences, including C01 boundary cases, F03's four ACID properties, G01 service decomposition, I01 saturation and I06 decision records. The six edited chapters retain their required topics. The other 62 are unchanged from the audited material. This supports syllabus coverage without claiming a new line-by-line review of every historical example.

## Independent findings

For standalone programs I used `javac --release 25 -encoding UTF-8 -Xlint:all -Werror` and `java -ea`. For I05 and G07 I ran `mvn -B -ntp -o clean verify` on fresh copies of the published projects. For negative controls I separately reran the retained pre-fix probes after checking their differences against Git. No published test or source was edited.

### H04 · 73ae245 · VERIFIED AND ACCEPTED

Both versions of ReleaseGate passed their own main methods. I independently compared decisions with arbitrary-precision cross multiplication using the original five-basis-point inequality. Across 368 evaluated combinations the baseline disagreed 16 times and the correction agreed every time. These are loop iterations including repeated edge values, not a statistical sample.

To repeat, vary each request count over 1,000, 2,000, 999,999,937 and one billion. Use baseline bad counts 0, 1, floor(requests/2,000) and floor(requests/1,000). For the candidate also try one either side of the half-budget value. Exclude negative and over-budget candidates. Use fresh evidence, compatible rollback and no breach. At one billion requests the old calculation reverses both 0 versus one million directions. The new assertions catch both and admit exactly 500,000 versus zero.

After absolute checks each cross product is between zero and 10^15. Their signed difference multiplied by 2,000 fits within ±2 × 10^18. The other side is at most 10^18. The strict inequality and guard order are correct. Changing either input bound requires revisiting the proof. An emergency stop still requires choosing a compatible recovery action.

### I05 · 573496c · VERIFIED AND ACCEPTED

The old BookingTest probe added a lock-wait case using the original caller-time API. On PostgreSQL 17 it observed an ungranted lock blocked by the holder before expiry, waited for the database deadline and released the holder. The assertion expected false and received true. The corrected suite passed 3/3 including that contention path, exact equality, competing inserts, reclaim, stale callback rejection and replacement confirmation.

Booking now locks the row, obtains [database wall time](https://www.postgresql.org/docs/17/functions-datetime.html) in a separate statement and conditionally updates held state in the same transaction. Closing the result set leaves the [row lock](https://www.postgresql.org/docs/17/explicit-locking.html) in force until transaction end. Confirmation and expiry use complementary predicates. The clock sample defines eligibility. Commit may be later. The fixed clock is confined to boundary tests. The demonstration assumes a service-controlled deadline and clock.

The three-second setup window is sensitive to host load. The test explicitly fails if it never observes contention before expiry, preventing a spurious pass. Payment compensation, durable deduplication and uncertain commit recovery remain design concerns.

### G01 · 0b22af2 · VERIFIED AND ACCEPTED

The original ReservationCutover accepted initial stock 1, remaining stock 2 and an accepted request of −1. The revised constructor rejected it. Both published main methods ran successfully. I also enumerated 103,680 two-key snapshots using initial stock 0–3, final stock 0–4 and two receipts each with request −1 through 4, either outcome and recorded balance −1 through 4. An independent forward simulation tried both orders, required positive quantities, accepted exactly when stock sufficed and checked each resulting balance. The baseline admitted 12,970 impossible snapshots. The correction had zero false accepts or rejects.

Positive acceptances uniquely identify decreasing balances. Walking backward with a headroom check prevents overflow and accounts for every acceptance. Rejections must be possible at reachable balances. The published tests additionally cover blank keys, maximum capacity, replay conflicts and reverse cutover. The proof assumes no replenishment. Authenticating source identities and detecting substituted receipts still require external reconciliation.

### H02 · af22c4b · VERIFIED AND ACCEPTED

Independent deep copies of the original stack passed with zero CPU, a StatefulSet target or a different API group. The correction rejected each and retained the existing wrong-name check. Fresh mutations accepted 1m, 0.001, 0.1 and 500m and rejected 0m, 0.000, 0.0001, 501m, negative, boolean, null and NaN inputs. All five published tests passed, including rendering five namespaced resources.

The checker compares the full apps/v1 Deployment reference and enforces a positive request within the configured limit. It deliberately supports a subset of [CPU quantity syntax](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/). For example, it rejects the string 1e-3. The chapter accurately limits its claims to this fixture. API admission, metrics and controller behavior require a cluster.

### G07 · e8bb59c · VERIFIED AND ACCEPTED

The old one-record retry masked the hazard. The retained three-record probe differs from the expanded published test only in the retry commit and its comment. Running the no-argument commit against a disposable two-partition Kafka broker produced offset 4 when 3 was required. The corrected test passed 1/1. It verified both group positions, recovered A delivered and B paid on restart and independently replayed all six events.

The change belongs in OrderLogTest, where progress is committed. The collector can return a whole poll beyond its minimum. The retry processes only the first A record, so [explicitly committing its next offset](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html) preserves the unprocessed suffix and leaves B untouched. The first full commit follows checks of the entire initial batch. Restart restores committed positions. A continuing consumer must retain or seek back to pending work. Stable ownership, sequential processing and a single broker bound this result. External effects still need idempotency.

### A03 · 65b09ca · VERIFIED AND ACCEPTED

Extracting section 5.2 from the baseline reproduced four unused-resource warnings and strict compilation failure. The revised ResourceDemo compiled with the same flags and printed primary body, suppressed close B, suppressed close A. Both bodies exercise open handles. The successful body also verifies B as primary and A as suppressed. Reverse close order and failure ownership are preserved without lint suppression. I also compiled for release 8 with obsolete-option warnings excluded and ran that bytecode on Java 25. Native Java 8 was outside scope.

## Deferred integration review

All seven are **optional enhancements**. Each would test a broader operational guarantee than the published fixture claims.

| Scenario | Why it can remain deferred |
|---|---|
| G07 replication and concurrent reassignment | The corrected offset case uses stable ownership. ISR changes and partition transfer require separate failure tests. |
| G08 uncertain transaction result | The lab exercises a known abort. Lost replies and producer recovery are a distinct failure model. |
| G09 key overlap and TLS binding | Fixed-key authorization checks have no dependency on live rotation or mutual TLS. |
| G10 wire propagation and exporter failure | Local parentage and counts establish only in-process instrumentation. |
| H01 active drain and peer DNS | The smoke test covers idle stop. Saturated queues and routing need separate traffic tests. |
| H02 local cluster | The manifest contract and offline render make no live scaling or admission guarantee. |
| I07 delayed authority transfer and process loss | The model takes quorum and applied position as inputs. Storage fencing and convergence require a distributed exercise. |

I05's mandatory contention case now has direct evidence. I04's separate terminal race passed in the original audit. F05's transient environment timeouts and B07's variable event counts supply no evidence of an outstanding implementation defect. No optional scenario was implemented or counted as a new pass.

## Decision boundary

No new confirmed technical defect was identified. Approval applies to the Java 25 educational handbook and its documented lab boundaries. It conveys no production certification or authorization to tag or publish a release.
