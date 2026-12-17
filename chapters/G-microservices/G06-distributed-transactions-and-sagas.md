# G06 — Distributed transactions and Sagas

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 handbook baseline · PostgreSQL 17 executable exercise · Spring Boot 3.5.x / Framework 6.2.x application mapping.

Prerequisites include local transactions, isolation, unique constraints, communication failures, G04 retry safety and G05 consistency histories.

Learn to draw the local commit boundaries of an order workflow, distinguish choreography and orchestration, decide when two-phase commit is appropriate, close the database/message dual-write gap, deduplicate consumers and recover from failed or reordered compensation.

## 2. Executive overview

An order has been saved. Inventory has reserved the final unit. Payment authorization fails. An HTTP rollback in the order service cannot reverse a commit already made by inventory. What does the customer see, who releases the unit and how do we know the release succeeded?

A Saga is a sequence of local transactions connected by durable progress and explicit recovery rules. A later failure may trigger compensating business actions. Each participant can expose intermediate state. The design must therefore prevent invalid use of that state and tolerate retries, delayed events and participant outages.

The key interview move is to draw a box around every fact that must change atomically. If two facts always need one indivisible update, reconsider the service boundary before adding a workflow engine. When independent ownership is justified, state the allowed intermediate outcomes and the party responsible for resolving them.

## 3. Fundamentals

### Three different guarantees

1. **Local atomicity.** The inventory claim, free count, incoming message identity and outgoing result either commit together or roll back together in inventory's database.
2. **Delivery and recovery.** A relay retries publication from durable intent. A consumer may receive the same command more than once. The broker has its own acknowledgement boundary.
3. **Business convergence.** Every accepted order should eventually reach an approved terminal state or a visible intervention queue under stated assumptions. This requires monitoring, retries, available participants and sometimes people.

A local Spring transaction spanning repository calls and an HTTP client does not enlist the remote HTTP server. Even if an exception rolls back the caller, the remote side may have completed. Publishing first can expose an event for a rolled-back order. Committing first and then publishing can lose the event in a crash. An after-commit callback alone still leaves a process failure window.

### Compensation has business semantics

Reserve stock, authorize payment, confirm the order and start fulfillment. Releasing a reservation reverses a hold. Voiding an authorization differs from refunding a settled payment. Shipping may require a return. Sending an apology cannot erase a notification. Put irreversible work after a carefully chosen decision boundary and make remaining work safely retryable or explicitly recoverable.

Compensations often run in reverse dependency order. Independent releases can run concurrently if the domain allows it. A compensator identifies the original claim and applies a valid state transition. Restoring an old inventory count would erase unrelated sales. A timeout is an unknown outcome, so query the participant or issue an idempotent cancellation that covers a late original request.

### Two-phase commit

A transaction manager coordinates participating resource managers. During prepare, each participant durably records enough state to honor a later decision and votes. A negative vote precludes global commit. With all required affirmative votes the coordinator can durably decide commit. During completion it instructs participants to honor the decision and retries missing acknowledgements.

A prepared participant that cannot determine the decision may remain in doubt and retain locks. Unilaterally aborting after a timeout risks disagreement with a committed peer. Recover through the transaction manager's decision log and participant recovery protocol. PostgreSQL exposes prepared transactions for an external manager. Long-lived prepared work can block maintenance as well as competing writers.

Two-phase commit coordinates atomic outcome among enlisted resources. It does not by itself specify isolation for arbitrary readers or enlist a third-party charge API. Consider it for a small set of supported resources with a mature recovery process and acceptable coupling. Holding locks through a minutes-long approval workflow is usually inappropriate.

## 4. Internal mechanics

### Order contract and state

Assume one lifetime per reservation ID, authenticated order ownership and at-least-once messaging. The API accepts `POST /orders` with an idempotency key, lines and quote reference. Atomically bind the caller and key to a request digest and order identity. Return 202 with a status location after committing acceptance. A replay returns the same operation identity. Reject conflicting payloads. `GET /orders/{id}` returns progress and any permitted next action. Cancellation is a conditional request subject to the fulfillment decision.

```text
Order transaction                 Inventory transaction
pending + Reserve outbox -------> inbox + held claim + Held outbox
awaiting_payment <--------------- Held
    |---- Authorize -----------> Payment operation + durable provider work
    |<--- Authorized or Declined / unknown -> reconciliation
    |
    +-- approved -> confirmed + Fulfill outbox
    +-- declined -> cancelling + Release outbox
                                   inbox + released claim + Released outbox
                   <------------- Released
        cancelled only when every required compensation is resolved
```

In this conceptual flow each arrow crosses a delivery boundary. In the lab the payment decline is supplied directly and pending covers the early phases. A production order stores order ID, workflow version, current step, expected aggregate revision, deadlines and participant operation IDs. Persist the step decision, incoming event record and next command together. Use a conditional update to prevent two workers advancing the same revision.

An envelope includes message ID, schema version, correlation or Saga ID, causation ID, aggregate identity and sequence, event type and payload. Distinguish the transport message ID from the business operation ID. A redelivery normally shares the first. A repaired producer may create a new message for the same reservation. Both require protection. For multi-tenant streams scope identifiers and authorization consistently.

### Choreography and orchestration

In choreography, OrderPlaced triggers inventory, InventoryHeld triggers payment and PaymentDeclined triggers release. Participants subscribe to facts they understand. This keeps a small flow independent of a central decision service. As branches multiply, reconstructing the wait condition and finding who owns a deadline become harder. Document the event graph and assign a responsible owner to every timeout.

In orchestration a durable controller receives results, persists decisions and issues commands to participants. It owns retries, timers, correlation and compensation sequencing. It can be embedded in the order service. Multiple instances can claim distinct workflow rows and use version checks or leases with fencing. Replication of the controller does not eliminate the need for a single authoritative transition per step. Avoid letting it directly update participant databases.

### Outbox relay and change data capture

Write event intent in the same transaction as the business mutation. A polling relay selects committed pending records, claims a bounded batch, publishes, waits for broker confirmation and marks progress. A crash after broker acceptance but before marking creates a duplicate. Marking first risks permanent loss. Expire abandoned claims safely. A delayed publisher can still emit an old event, so guard consumers.

Change data capture (CDC) can follow the database change log and route committed outbox inserts. Debezium's outbox router maps event metadata and payload to broker records. Store a stable event identity and choose an aggregate key deliberately. A connector restart can replay changes around an offset checkpoint. Track connector lag, log retention, snapshot behavior and permissions. Exposing raw business table changes couples consumers to storage migrations. An explicit outbox expresses a versioned business contract.

Preserve per-aggregate order where required. Concurrent polling with SKIP LOCKED can publish revision 8 while revision 7 is still claimed. A sequence allocated before commit is also a poor global commit watermark. Serialize per-key publication, detect gaps or design transitions that tolerate reordering. A keyed broker partition preserves its append order and cannot repair reversed input.

### Inbox and failure windows

| Failure point | Durable evidence | Recovery |
|---|---|---|
| Before producer commit | Neither mutation nor event | Repeat the original request under its key |
| After commit before send | Mutation and outbox | Relay resumes |
| After broker acceptance before relay checkpoint | Event may already be visible | Republish the same event ID |
| After inbox insert before local commit | Uncommitted claim and effect | Roll back together and redeliver |
| After local commit before broker acknowledgement | Durable inbox, effect and result | Suppress replay and acknowledge |
| After external capture before storing response | Provider may hold money | Resolve by provider operation key and reconciliation |

For a shared inbox use a unique key such as `(subscriber, producer, event_id)`. Insert it inside the effect transaction. Conflicting content for an existing identity is a contract violation. Commit before acknowledging consumption. A consumer calling an external system still has another dual-write problem. Persist the intended operation, then dispatch using the provider's independent idempotency protocol.

## 5. Implementation

### Minimal transaction outline

Illustrative pseudocode follows. On a duplicate, compare canonical content before returning. A failure in any local mutation must abort the transaction.

```text
begin local transaction
    claim message ID
    if new
        validate current business state
        apply transition if eligible
        persist any resulting event
commit
acknowledge delivery
```

With Spring, a listener can call a separate transactional service bean through its proxy. Configure the local database transaction manager and rollback policy, including checked exceptions where needed. Let the service return only after commit. Configure listener acknowledgement and error handling to redeliver on failure. A self-invoked transactional annotation or caught exception may defeat that design. Check the actual container's commit behavior with integration tests.

### One-unit reservation and cancellation

The [runnable SQL](../../examples/G06-distributed-transactions-and-sagas/lab.sql) models separate ownership using two schemas and independent transactions on one disposable server. No cross-schema foreign keys or combined producer/consumer transaction are required. A script supplies the messages and responses explicitly. The only product is P. Every order requests one unit. At committed boundaries `free + held claims = 1`. A release before reserve writes a terminal record to prevent a late hold. A declined claim cannot credit nonexistent units.

The function relies on PostgreSQL's default READ COMMITTED behavior, a row lock on the known inventory row and a subsequent command to inspect the claim. All claim writers must use the same serialization protocol. This deliberately trades throughput for an easily checked invariant. PL/pgSQL FOUND is checked immediately after the relevant statement. Bare null actions are rejected by NOT NULL. Unique identities resolve duplicate delivery without relying on arrival timestamps or tie-breaking. Other dialects require equivalent transaction, conflict and locking semantics.

Expect `saga checks passed`, one free unit, three released claims, nine accepted inbox identities, five stock results, two order commands and a cancelled order. Empty check_result outputs mean the assertions did not raise. The script includes explicit rollbacks and expected exceptions.

### Run the isolated PostgreSQL lab

From the repository root use Python 3.10 or later and a local Docker engine with the postgres:17-bookworm image already available.

```shell
python tools/run_postgres.py examples/G06-distributed-transactions-and-sagas/lab.sql
```

The [local runner](../../tools/run_postgres.py) starts a disposable PostgreSQL process without a network or published ports. It uses a private Unix socket inside the container, passes the script to psql and stops on SQL errors. Its temporary trust configuration belongs only to this isolated container. It accepts trusted handbook scripts. No existing database URL, host data directory or application credentials are used. The image tag tracks the PostgreSQL 17 patch family. Record the printed version when comparing runs.

### Complete lab and checks

```sql
CREATE SCHEMA ordering;
CREATE SCHEMA stock;
CREATE TABLE ordering.orders (
  id bigint PRIMARY KEY,
  state text NOT NULL CHECK (state IN ('pending','cancelling','cancelled'))
);
CREATE TABLE ordering.outbox (
  event_id bigint PRIMARY KEY,
  order_id bigint NOT NULL REFERENCES ordering.orders,
  action text NOT NULL CHECK (action IN ('reserve','release')),
  UNIQUE (order_id, action)
);
CREATE TABLE stock.inventory (
  sku text PRIMARY KEY,
  free integer NOT NULL CHECK (free >= 0)
);
INSERT INTO stock.inventory VALUES ('P', 1);
CREATE TABLE stock.inbox (
  event_id bigint PRIMARY KEY,
  order_id bigint NOT NULL,
  action text NOT NULL CHECK (action IN ('reserve','release'))
);
CREATE TABLE stock.claim (
  order_id bigint PRIMARY KEY,
  state text NOT NULL CHECK (state IN ('held','released','declined'))
);
CREATE TABLE stock.outbox (
  order_id bigint NOT NULL,
  outcome text NOT NULL CHECK (outcome IN ('held','released','declined')),
  PRIMARY KEY (order_id, outcome)
);

-- This command always concerns one unit of P, one lifetime per order.
CREATE FUNCTION stock.consume(e bigint, o bigint, a text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE
  prior text;
BEGIN
  INSERT INTO stock.inbox VALUES (e,o,a) ON CONFLICT (event_id) DO NOTHING;
  IF NOT FOUND THEN
    IF NOT EXISTS (SELECT FROM stock.inbox
                   WHERE event_id=e AND order_id=o AND action=a) THEN
      RAISE EXCEPTION 'event identity reused' USING ERRCODE='22023';
    END IF;
    RETURN 'duplicate';
  END IF;

  -- Serialize state decisions on our single SKU, including absent claims.
  PERFORM FROM stock.inventory WHERE sku='P' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'missing SKU'; END IF;
  SELECT state INTO prior FROM stock.claim WHERE order_id=o;
  IF a='reserve' THEN
    IF prior IS NOT NULL THEN RETURN 'ignored'; END IF;
    UPDATE stock.inventory SET free=free-1 WHERE sku='P' AND free>0;
    IF FOUND THEN
      INSERT INTO stock.claim VALUES (o,'held');
      INSERT INTO stock.outbox VALUES (o,'held');
      RETURN 'held';
    END IF;
    INSERT INTO stock.claim VALUES (o,'declined');
    INSERT INTO stock.outbox VALUES (o,'declined');
    RETURN 'declined';
  END IF;

  IF prior='released' THEN RETURN 'ignored'; END IF;
  IF prior='held' THEN
    UPDATE stock.inventory SET free=free+1 WHERE sku='P';
  END IF;
  INSERT INTO stock.claim VALUES (o,'released')
    ON CONFLICT (order_id) DO UPDATE SET state='released';
  INSERT INTO stock.outbox VALUES (o,'released');
  RETURN 'released';
END $$;

CREATE FUNCTION check_result(ok boolean, label text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF ok IS DISTINCT FROM true THEN RAISE EXCEPTION 'failed %', label; END IF;
END $$;

BEGIN;
INSERT INTO ordering.orders VALUES (10,'pending');
INSERT INTO ordering.outbox VALUES (101,10,'reserve');
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM ordering.orders)
  AND NOT EXISTS (SELECT FROM ordering.outbox),'producer rollback');

BEGIN;
INSERT INTO ordering.orders VALUES (10,'pending');
INSERT INTO ordering.outbox VALUES (101,10,'reserve');
COMMIT;

-- Simulate a relay delivering the committed event in a fresh transaction.
BEGIN;
SELECT check_result(stock.consume(101,10,'reserve')='held','first delivery');
ROLLBACK;
SELECT check_result((SELECT free=1 FROM stock.inventory)
  AND NOT EXISTS (SELECT FROM stock.claim)
  AND NOT EXISTS (SELECT FROM stock.inbox)
  AND NOT EXISTS (SELECT FROM stock.outbox),'consumer rollback');

SELECT check_result(stock.consume(101,10,'reserve')='held','redelivery');
SELECT check_result(stock.consume(101,10,'reserve')='duplicate','ack lost');
SELECT check_result(stock.consume(102,10,'reserve')='ignored','semantic replay');
SELECT check_result(stock.consume(103,11,'reserve')='declined','sold out');
SELECT check_result((SELECT free=0 FROM stock.inventory),'one debit');

DO $$
BEGIN
  BEGIN
    PERFORM stock.consume(101,99,'reserve');
    RAISE EXCEPTION 'conflict accepted';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
  BEGIN
    PERFORM stock.consume(200,10,NULL);
    RAISE EXCEPTION 'null accepted';
  EXCEPTION WHEN not_null_violation THEN NULL;
  END;
END $$;

-- Payment failed. Start compensation in a separate order transaction.
BEGIN;
WITH changed AS (
  UPDATE ordering.orders SET state='cancelling' WHERE id=10 AND state='pending'
  RETURNING id
)
INSERT INTO ordering.outbox SELECT 104,id,'release' FROM changed;
COMMIT;
WITH changed AS (
  UPDATE ordering.orders SET state='cancelling' WHERE id=10 AND state='pending'
  RETURNING id
)
INSERT INTO ordering.outbox SELECT 110,id,'release' FROM changed;
SELECT check_result(stock.consume(104,10,'release')='released','compensate');
SELECT check_result(stock.consume(104,10,'release')='duplicate','release replay');
SELECT check_result(stock.consume(105,10,'release')='ignored','second release');
SELECT check_result(stock.consume(106,10,'reserve')='ignored','late reserve');
SELECT check_result(stock.consume(107,12,'release')='released','release first');
SELECT check_result(stock.consume(108,12,'reserve')='ignored','out of order');
SELECT check_result(stock.consume(109,11,'release')='released','no phantom credit');

-- Model arrival of Released(10). A duplicate cannot advance state twice.
UPDATE ordering.orders SET state='cancelled' WHERE id=10 AND state='cancelling';
UPDATE ordering.orders SET state='cancelled' WHERE id=10 AND state='cancelling';
SELECT check_result((SELECT free=1 FROM stock.inventory)
  AND (SELECT count(*)=3 FROM stock.claim WHERE state='released')
  AND (SELECT count(*)=5 FROM stock.outbox)
  AND (SELECT count(*)=9 FROM stock.inbox)
  AND (SELECT count(*)=2 FROM ordering.outbox)
  AND (SELECT state='cancelled' FROM ordering.orders WHERE id=10),'final state');
SELECT 'saga checks passed' AS result;
```

## 6. Alternatives and trade-offs

| Approach | Strong fit | Operational liability |
|---|---|---|
| Single database transaction | One team and invariant, short operation | Shared schema and scaling boundary |
| Two-phase commit | Enlisted resource managers requiring atomic outcome | In-doubt transactions, locks and coordinated recovery |
| Choreographed Saga | Small stable event graph | Implicit dependencies, cycles and diffuse timeout ownership |
| Orchestrated Saga | Branches, long waits and compensation policies | Durable workflow storage and upgrade compatibility |
| Polling outbox | Simple operational footprint, no log access | Query load, claim expiry and ordering |
| CDC outbox | Existing managed connector expertise and high change rate | Log retention, schema and checkpoint operations |

For a single database with several modules, a local transaction may be the best solution even when future decomposition is possible. Introduce a boundary where independent lifecycle and ownership justify recovery costs. A durable workflow engine can manage timers and retries. Activities still need idempotent effects and a deployment strategy for workflows already in flight.

## 7. Production considerations

### Isolation and scaling

A Saga exposes intermediate states. Show pending orders explicitly. Prevent shipment before confirmation. Reserve scarce stock and attach an expiry that a durable worker can enforce. When expiry races confirmation, serialize the decision at the claim owner with a state/version condition. A late authorization after expiry may require a void. Two workflows independently checking an aggregate credit limit need an atomic credit reservation at its owner.

Partition by workflow ID for decisions and by resource ID for inventory updates. For multiple products, lock in consistent SKU order inside one inventory database or track distinct claim outcomes across shards. A single popular item remains a hotspot. Reduce lock duration, limit admission and consider disjoint stock allocations with explicit transfer rules. Keep network waits outside the local mutation transaction.

### Recovery and security

Record age by step, pending compensation count, oldest unpublished event, relay attempts, consumer lag, duplicate and identity-conflict rates, out-of-order events and unresolved external operations. A low error rate can hide a workflow that stopped making progress. Alert on age relative to a business deadline. Carry correlation IDs through traces and log only permitted metadata.

Classify failures. Retry transient failures with bounded jitter and preserve identity. Treat a terminal decline as a decision. Quarantine malformed records with access controls and a reviewed replay process. Persist retries or deadlines across restarts. Escalate exhausted compensation to an owned queue with original operation references, attempted remedies, audit trail and next action.

Authorize producers and consumers by topic and operation. Validate tenant scope and event shape. Avoid copying private payloads into every log, inbox and dead-letter queue. Retain deduplication keys for the maximum replay and restoration horizon or maintain permanent business constraints. Restore inbox, business state and outbox consistently. Test old-schema redelivery before narrowing compatibility.

## 8. Interview questions and answers

1. **Why is a Saga needed if every service uses ACID?** Each database guarantees its own transaction. The workflow can stop between commits. The Saga defines the acceptable intermediate states and how to resume or compensate.
2. **Does an outbox ensure exactly one publication?** It binds intent to the local mutation. Sending and recording relay progress still cross a boundary. A lost acknowledgement permits a repeat.
3. **Can I deduplicate in memory?** A bounded cache may reduce load, but restart, eviction and competing instances remove its authority. Use a durable constraint alongside the effect.
4. **Why keep both an inbox and a unique reservation?** The inbox recognizes message identity. The reservation recognizes business intent even when a producer emits a new ID. The lab tests both.
5. **Does orchestration create a single point of failure?** The workflow has one logical authority. Replicated workers with durable state can resume processing after a crash. The durability and availability of that state remain critical.
6. **Is a reverse action always possible?** No. A delivered parcel cannot be unshipped. Reorder steps, reserve before committing and define business remedies such as return or credit.
7. **When can two-phase commit block?** After a participant has voted yes it may lack the final decision during coordinator failure. It needs authoritative recovery information before releasing the prepared resources safely.
8. **Why avoid a global last-seen outbox ID?** Transaction A may allocate 5, B allocate and commit 6, and A commit afterward. Advancing past 6 can skip 5. Track outstanding rows or use a correct committed-log protocol.
9. **Can a Kafka transaction include the stock update automatically?** Kafka can coordinate supported Kafka writes and offsets. A normal independent SQL commit and a payment API remain separate. Use local atomic state, idempotency and recovery.
10. **How do we change a running workflow?** Persist its definition version, support old messages and handlers for the lifetime of existing instances or migrate with explicit state mapping. Rehearse replay around every changed decision.

## 9. Production scenarios

### Payment times out and inventory expires

Classify payment as unknown and query by the original operation reference. Have the inventory owner report whether the claim expired or was consumed. If authorization succeeded after expiry, void it or follow the capture/refund contract. Only acquire replacement stock under a new authorized attempt. Communicate pending resolution until both liabilities are settled.

### Release keeps failing

Confirm whether failures occur before inventory commit or after the reply was lost. Query the claim and existing outbox. Resume publication for a committed release, or retry the same release against a held claim. Repeatedly incrementing the counter outside this decision risks phantom stock. Escalate persistent failures with evidence and preserve the cancelling state.

### A connector outage grows database storage

Inspect connector health, checkpoint progress, replication slot retention and disk runway. Reduce nonessential write pressure and restore the consumer path. Removing a required slot can lose the resume position. If a new snapshot is unavoidable, plan the cutover, reconcile retained events and prepare for duplicates before resuming. Keep recovery of the business database ahead of replay throughput.

### Two outcomes arrive for the same payment step

Validate source, operation identity and provider sequence. Distinguish different events, such as authorized then voided, from genuinely conflicting outcomes. Apply only an allowed transition for the current step and revision. Quarantine a contradiction and query the provider's authoritative status. Arrival order alone cannot choose a financial outcome.

## 10. Solved problems

### 1. Reconstruct the crash schedule

Input is order 10 and one free unit. The producer rolls back its first attempt. It retries successfully with event 101. The inventory consumer processes 101 but rolls back, processes it again successfully and loses the acknowledgement. It sees 101 again, followed by 102 for the same logical reservation.

| Step | Free | Inbox rows | Held claims | Stock results |
|---|---:|---:|---:|---:|
| Producer rolls back or retries before delivery | 1 | 0 | 0 | 0 |
| Consumer rolls back | 1 | 0 | 0 | 0 |
| Consumer commits 101 | 0 | 1 | 1 | 1 |
| Redelivery of 101 | 0 | 1 | 1 | 1 |
| Semantic replay 102 | 0 | 2 | 1 | 1 |

The first transaction protects order and intent. The second protects inbox, claim, inventory and result. The primary key absorbs the repeated 101. The existing claim absorbs 102. A conflicting 101 for order 99 raises an error. If the inbox committed separately before the consumer rollback, the retry could silently lose the reservation.

The lab asserts these effects and tests null rejection. With B-tree indexes a fixed number of key lookups and insertions take O(log n) work per indexed relation in the usual model, excluding lock waits and I/O variability. Retained inbox storage grows with distinct deliveries.

### 2. Prove release cannot create stock

Input is a sequence of reserve and release commands, including release first. For a previously unseen order reserve creates a hold only after a successful conditional decrement, otherwise it records decline. Release checks prior state. Only held moves one unit back to free. Released is terminal even if no hold existed.

| Prior state | Reserve | Release |
|---|---|---|
| Absent | Hold if available, otherwise decline | Record released, free unchanged |
| Held | Ignore | Record released, free +1 |
| Declined | Ignore | Record released, free unchanged |
| Released | Ignore | Ignore |

Every accepted hold changes free by −1 and held by +1. Releasing a hold does the reverse. All other transitions preserve both counts. Starting at one unit, induction proves the invariant given atomic commits and serialized decisions. The conditional decrement prevents negative free stock. Test order 10 with repeated release, order 11 declined then released, and order 12 released before reserve. Final free is one.

The terminal record costs one row per order. If product requirements allow another attempt, introduce a new reservation generation and require releases to name it. Deleting terminal records early allows a delayed command to recreate a hold.

### 3. Repair a polling relay that skips commands

Two workers allocate outbox IDs 41 and 42 for unrelated orders. Transaction 42 commits first. A relay reads it, advances a cursor and misses 41. A second defect marks a row sent before the broker acknowledges. Repair both by recording pending status per row and durable claim ownership.

```text
transaction A
    claim up to B eligible pending or expired rows, assigning fresh claim tokens
    commit claims
for each claimed row
    send immutable message with stable identity and aggregate key
    if positively acknowledged
        transaction B marks sent only where row and claim token still match
    otherwise leave recoverable or reschedule under the matching token
```

Index pending eligibility and order the selection by next attempt time and a unique tie-breaker. Avoid claiming later revisions of the same aggregate ahead of unresolved predecessors if order matters. A worker paused past expiry cannot finalize a successor's claim. It can still publish a duplicate, requiring the consumer checks from problem 1.

Test 42 committing first, worker death before publication, lost acknowledgement, late claim completion and two workers competing for one row. Expected results are eventual eligibility of 41, no false sent status and one business effect per operation. This is a design walkthrough. The SQL fixture models the delivery boundaries manually. With a suitable index, fetching B eligible contiguous entries is roughly O(log n + B) plus skipped locked or ineligible rows. Memory is bounded by batch payload size.

## 11. Quick revision

- Draw each local transaction and every uncertain acknowledgement.
- Bind mutations to outgoing intent. Commit incoming identity with its effects.
- Distinguish transport replay, business replay and identity conflicts.
- Make compensation conditional, durable and independently retryable.
- Model cancellation before success and missing external responses.
- Assign timeout ownership. Measure the oldest unresolved workflow.
- Two-phase commit requires enlisted resources and recovery. A Saga permits visible intermediate state.

## 12. References

- [Saga pattern and coordination options](https://microservices.io/patterns/data/saga.html)
- [Transactional outbox pattern](https://microservices.io/patterns/data/transactional-outbox.html)
- [Debezium outbox event router documentation source](https://raw.githubusercontent.com/debezium/debezium/main/documentation/modules/ROOT/pages/transformations/outbox-event-router.adoc)
- [PostgreSQL 17 PREPARE TRANSACTION and recovery cautions](https://www.postgresql.org/docs/17/sql-prepare-transaction.html)
- [PostgreSQL 17 INSERT and ON CONFLICT](https://www.postgresql.org/docs/17/sql-insert.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G05 — Distributed data and consistency](G05-distributed-data-and-consistency.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G06 generated.** Next is [G07 — Event-driven architecture and Kafka](G07-event-driven-architecture-and-kafka.md) (P0).

**Verification.** The isolated runner on PostgreSQL 17.10 printed `saga checks passed`. After the initial pass the producer cancellation was guarded with UPDATE RETURNING and tested twice. The full rerun passed. One session exercised transaction boundaries, conflicts, rollbacks and delivery permutations. Concurrent writers, separate servers, a live relay, CDC, two-phase commit and the provider are design discussions.
