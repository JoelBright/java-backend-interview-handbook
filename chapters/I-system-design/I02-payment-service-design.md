# I02 — Payment service design

## 1. Metadata and learning objectives

Volume I · System design · P0 · Java 25 service baseline · PostgreSQL 17 executable fixture.

Review G04 ambiguous writes, G06 outbox, G08 deduplication and I01 requirements. Design one durable business effect per payment operation, model state and accounting separately, authenticate webhooks and recover from lost responses using reconciliation. The exercise uses fictional amounts and no payment provider connection.

## 2. Executive overview

A checkout client times out after asking to pay. Its retry reaches a different instance. The provider may already have captured the payment. Later a webhook arrives twice. A design that treats timeout as failure lets the customer pay twice. A design that treats it as success can fulfill an unpaid order.

Persist an operation before dispatch and distinguish unknown provider outcome from terminal success or failure. Reuse the provider operation identity. Import provider evidence through verified, idempotent transitions. Write local ledger entries and outgoing facts atomically. Reconciliation resolves uncertainty that neither request-response nor webhooks can eliminate.

## 3. Fundamentals

| Concept | Decision |
|---|---|
| Authorization | Provider reserves or approves ability to charge under its payment method contract |
| Capture | Provider requests collection under an authorization or combined flow |
| Settlement | Funds movement reported later through provider/bank records |
| Void/refund | Separate business operation with original references and its own identity |
| Ledger | Append-only accounting facts for financial effects with balanced postings |
| Payment state | Operational status and permitted transitions for the customer request |
| Idempotency key | Scoped request identity bound to canonical effect inputs |

For the worked design assume one full capture in one currency, no partial capture and separate refunds. Use integer minor units and currency-specific rules, with checked arithmetic. A numeric SQL type may be appropriate for larger aggregates or different precision policies. Do not mix floating-point conversions. Stripe is a provider example in references. Verify actual provider lifecycle, idempotency retention and error behavior for the selected API.

A payment completion record is not an accounting settlement. A capture can create a receivable from the provider and a payable to the merchant. Provider payout and fees need separate entries to clear balances. A financial correction adds a reversal or adjusting journal entry. Do not rewrite a previous posting to make reports balance.

## 4. Internal mechanics

### Contracts and state

| API | Required inputs | Result |
|---|---|---|
| POST /payments | Authenticated merchant, request key, order ID, amount/currency validated from authoritative quote and provider payment-method reference | Stable payment ID and accepted state, 409 on conflicting use of key |
| GET /payments/{id} | Merchant/resource authorization | Durable state including pending or unknown with permitted customer action |
| POST /payments/{id}/refunds | Original capture, amount, authorization and distinct refund key | New operation ID with validated available refundable amount |
| POST /provider/events | Provider-specific signature over original bytes and required metadata | Acknowledge after durable acceptance according to provider contract |

Maintain `(merchant, operation_type, idempotency_key)` uniqueness, request digest, immutable accepted inputs and response identity. Bind the payment to a trusted order and currency. In a multi-attempt model an order can have several attempts while a confirmed capture claim protects the billable business identity. Provider refs are scoped by provider, environment and account. Store separate provider attempt state and references when authorization, capture and refund call different APIs.

```text
POST -> transaction: payment + capture intent -> 202
                        |
                 dispatcher -> provider, stable key
                        |              |
                response or timeout    +-> verified webhook
                        |                         |
                        +--> normalize trusted evidence
                                  |
     transaction: lock operation -> inbox -> state + ledger + outbox
                                  |
                      order completion and reconciliation
```

A timeout moves the operation to unresolved when dispatch may have occurred. Never issue a new capture key simply to get a quicker answer. A provider that reports action required, authorized, captured, declined or canceled needs explicit transition rules and ordering across events. A simpler diagram is pending -> authorized -> captured, with an unknown outcome requiring fetch or reconciliation. The provider response, a webhook and a reconciliation report may race. Feed them through one transition rule and stable business effect key.

### Verified webhook and ledger

Read the raw request body and verify the provider signature and timestamp using the official library and active endpoint secret. Enforce size and format limits. A proxy or serializer modifying bytes may break verification. Validate provider account, environment, event kind, reference and amount/currency before it advances state. A valid signed event may still repeat, arrive late or concern another account. Use event ID for inbox uniqueness and provider operation identity for effect uniqueness. Persist quickly, acknowledge as documented and process outside the request for heavier work. For ambiguous or contradictory messages fetch authoritative provider state under an authorized integration.

In the persistence transaction, lock or conditionally transition the local operation. Under an accepted capture insert one journal header and balanced postings, update state and create the event for downstream fulfillment. Ensure balance by transaction design and durable constraints. A general ledger with line items needs a balancing policy across rows at commit or a controlled posting procedure. The fixture represents a pair in one row, so the postings view is structurally balanced per capture. Real accounting covers currencies, fees, movements, settlement timing and reversals by a reviewed chart of accounts.

### Reconciliation and scaling

Reconcile aged unresolved operations against provider state and settlement records. Feed discrepancies into durable cases with correlation IDs, observed state, owner and next action. Compare identifiers, amount, currency, scoping and charges/refunds/payouts. Preserve immutable source extracts in a restricted store and checkpoint batch input. Detect unmatched provider captures, locally recorded captures missing externally, duplicate reports and partial receive. A replay of the same report must not duplicate journal effects.

Partition dispatcher work by provider and account quota, preserve per-payment operation sequencing and support bounded retries with jitter. Maintain dedicated queues for incoming evidence and external reconciliation so retry storms do not block state reads. Measure unknown-age percentiles, webhook-to-post latency, provider decline versus errors, duplicate rate, reconciliation differences and unmatched balances. Avoid exposing payment method details and raw sensitive payloads in logs or events. Retain only scoped tokenized references and required audit information.

## 5. Implementation

### Minimal transition contract

```text
accept merchant m, key k, immutable effect -> payment P plus capture intent
timeout after dispatch -> unresolved, continue using P's provider operation identity
verified capture -> local transaction posts balanced effect once
repeat provider evidence -> observe existing effect, publish no new completion
```

In Spring use separate transactional services or a transaction template for acceptance and evidence. Do not hold a connection or transaction while waiting for the external API. A listener must commit local effect before acknowledging the message. The exact provider status rules, authentication and dispatcher need integration tests beyond this database fixture.

### Disposable ledger exercise

The [SQL script](../../examples/I02-payment-service-design/lab.sql) models identical merchant key replay, contradictory amounts, provider event idempotency and one full capture. It assumes provider references are already linked and incoming capture evidence has been verified before calling the procedure. A production key would bind all relevant canonical inputs, and unique provider refs would include account scope. In the lab one journal row generates two opposite postings. IDs may have gaps due to sequence allocation and rollback. That is valid. Depend on stable equality, not contiguous identity allocation.

Expect `payment and ledger checks passed`. Producer rollback leaves no accepted order or intent. Capture rollback leaves the unknown state and no journal or inbox. After a replayed successful capture exactly one journal row, two balanced postings and three outbox entries remain. Null and mismatched amounts cannot satisfy the matching operation predicate. The exercise uses READ COMMITTED and explicit row locks against a dedicated container.

### Run the isolated PostgreSQL lab

From the repository root use Python 3.10 or later and a local Docker engine with the postgres:17-bookworm image already available.

```shell
python tools/run_postgres.py examples/I02-payment-service-design/lab.sql
```

The [local runner](../../tools/run_postgres.py) starts a disposable PostgreSQL process without a network or published ports. It uses a private Unix socket inside the container, passes the script to psql and stops on SQL errors. Its temporary trust configuration belongs only to this isolated container. It accepts trusted handbook scripts. No existing database URL, host data directory or application credentials are used. The image tag tracks the PostgreSQL 17 patch family. Record the printed version when comparing runs.

### Complete lab and checks

```sql
CREATE TABLE payment (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  merchant text NOT NULL, request_key text NOT NULL, provider_ref text UNIQUE,
  cents bigint NOT NULL CHECK (cents > 0),
  currency text NOT NULL CHECK (currency = 'USD'),
  status text NOT NULL CHECK (status IN ('pending','unknown','captured')),
  UNIQUE (merchant, request_key)
);
CREATE TABLE outbox (
  payment_id bigint NOT NULL REFERENCES payment,
  action text NOT NULL CHECK (action IN ('capture_requested','capture_recorded')),
  PRIMARY KEY (payment_id, action)
);
CREATE TABLE inbox (
  event_id text PRIMARY KEY, provider_ref text NOT NULL, cents bigint NOT NULL
);
CREATE TABLE journal (
  payment_id bigint PRIMARY KEY REFERENCES payment,
  cents bigint NOT NULL CHECK (cents > 0),
  debit_account text NOT NULL, credit_account text NOT NULL,
  CHECK (debit_account <> credit_account)
);
CREATE VIEW postings AS
SELECT payment_id, debit_account AS account, cents AS signed_cents FROM journal
UNION ALL
SELECT payment_id, credit_account, -cents FROM journal;

CREATE FUNCTION accept(m text, k text, amount bigint)
RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE p payment;
BEGIN
  INSERT INTO payment(merchant,request_key,cents,currency,status)
  VALUES (m,k,amount,'USD','pending')
  ON CONFLICT (merchant,request_key) DO NOTHING RETURNING * INTO p;
  IF FOUND THEN
    INSERT INTO outbox VALUES (p.id,'capture_requested');
  ELSE
    SELECT * INTO STRICT p FROM payment WHERE merchant=m AND request_key=k;
    IF p.cents IS DISTINCT FROM amount THEN
      RAISE EXCEPTION 'key reused with different amount' USING ERRCODE='22023';
    END IF;
  END IF;
  RETURN p.id;
END $$;

-- Called only after authentication and validation of a terminal provider fact.
CREATE FUNCTION apply_capture(e text, ref text, amount bigint)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE p payment;
BEGIN
  SELECT * INTO STRICT p FROM payment WHERE provider_ref=ref FOR UPDATE;
  IF p.cents IS DISTINCT FROM amount THEN
    RAISE EXCEPTION 'amount mismatch' USING ERRCODE='22023';
  END IF;
  INSERT INTO inbox VALUES (e,ref,amount) ON CONFLICT (event_id) DO NOTHING;
  IF NOT FOUND THEN
    IF NOT EXISTS (SELECT FROM inbox WHERE event_id=e AND provider_ref=ref AND cents=amount)
    THEN RAISE EXCEPTION 'conflicting event' USING ERRCODE='22023'; END IF;
    RETURN false;
  END IF;
  IF p.status='captured' THEN RETURN false; END IF;
  INSERT INTO journal VALUES (p.id,amount,'provider_receivable','merchant_payable');
  UPDATE payment SET status='captured' WHERE id=p.id;
  INSERT INTO outbox VALUES (p.id,'capture_recorded');
  RETURN true;
END $$;

CREATE FUNCTION check_result(ok boolean, label text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF ok IS DISTINCT FROM true THEN RAISE EXCEPTION 'failed %', label; END IF;
END $$;

BEGIN;
SELECT accept('shop','order-0',1200);
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM payment)
  AND NOT EXISTS (SELECT FROM outbox),'accept rollback');
SELECT accept('shop','order-1',1200);
SELECT check_result(accept('shop','order-1',1200) =
  (SELECT id FROM payment WHERE merchant='shop'),'stable response');
SELECT accept('another','order-1',1200);
SELECT check_result((SELECT count(*)=2 FROM payment),'merchant scoped');
DO $$
BEGIN
  BEGIN
    PERFORM accept('shop','order-1',1210);
    RAISE EXCEPTION 'accepted changed amount';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
END $$;
UPDATE payment SET provider_ref='provider-51',status='unknown' WHERE merchant='shop';
UPDATE payment SET provider_ref='provider-52' WHERE merchant='another';

BEGIN;
SELECT check_result(apply_capture('event-1','provider-51',1200),'capture before rollback');
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM journal)
  AND NOT EXISTS (SELECT FROM inbox)
  AND (SELECT status='unknown' FROM payment WHERE merchant='shop'),'capture rollback');
SELECT check_result(apply_capture('event-1','provider-51',1200),'capture committed');
SELECT check_result(NOT apply_capture('event-1','provider-51',1200),'delivery replay');
SELECT check_result(NOT apply_capture('event-2','provider-51',1200),'semantic replay');
DO $$
BEGIN
  BEGIN
    PERFORM apply_capture('event-1','provider-52',1200);
    RAISE EXCEPTION 'accepted conflicting provider event';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
  BEGIN
    PERFORM apply_capture('event-3','provider-51',999);
    RAISE EXCEPTION 'accepted wrong amount';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
END $$;
SELECT check_result((SELECT count(*)=1 FROM journal)
  AND (SELECT count(*)=2 AND sum(signed_cents)=0 FROM postings)
  AND (SELECT count(*)=2 FROM inbox)
  AND (SELECT count(*)=3 FROM outbox)
  AND (SELECT status='captured' FROM payment WHERE merchant='shop')
  AND (SELECT status='pending' FROM payment WHERE merchant='another'),'final invariant');
SELECT 'payment and ledger checks passed' AS result;
```

## 6. Alternatives and trade-offs

| Choice | Strength | Cost |
|---|---|---|
| Synchronous provider call followed by response | Immediate result when the provider is responsive | Ambiguous timeout and coupling to provider latency |
| Durable intent plus async resolution | Clear acceptance and recovery | Pending UI and worker operations |
| Provider webhook | Low-latency asynchronous evidence | Signature rotation, retries, order and duplicates |
| Poll or scheduled reconciliation | Resolves missing webhooks and verifies records | Provider quota and delayed resolution |
| One relational ledger | Atomic validated postings and state | Scale depends on partition and transaction design |
| Dedicated ledger service | Clear ownership and specialized accounting | Additional coordination and recovery between services |

Often pair webhooks with periodic reconciliation. A provider idempotency promise can expire. Long-lived uncertain operations should resolve using documented references or manual evidence without blind retries after that window. Never interpret a provider timeout as a business decline.

## 7. Production considerations

Enforce least privilege for capture, refund, webhook receiving and reconciliation separately. Use tokenized payment methods under the provider contract and avoid storing sensitive card data. Restrict production operations and authenticate high-risk admin actions with audit evidence. Validate request amount and currency from the order service or a durable quote. Persist correlation identifiers without exposing credentials in customer-facing statuses.

Retain payment identities through realistic client retries, broker replays, restoration and reconciliation. Quarantine conflicts visibly. Monitor recovery per provider and amount discrepancies by currency and ledger account. Keep a versioned runbook for unknown and duplicate-charge investigations. Alert on age, not just count. Test missing, duplicated and reordered evidence and provider throttling. A reprocessed reconciliation file must produce journal effects at most once for each business operation.

Check database locks under concurrency and keep accounting transactions short. Before introducing partial captures or refunds, enforce amount invariants atomically under contention, including pending reservations against refundable balance. Ensure complete auditability across attempts, capture, settlement and refunds. Restore ledger, inbox, outbox and payment references consistently and reconcile against external records before exposing a recovered status.

## 8. Interview questions and answers

1. **What does idempotency protect after a timeout?** The same request identity resolves to the original operation under a stable input binding. A new key can create a new financial effect.
2. **How do you handle a duplicate key with a different amount?** Reject the conflict and keep the original operation unchanged. Compare canonical effect inputs or an appropriate digest.
3. **Why is a timeout unknown?** The provider may have received and committed the request even if its response never reached the service.
4. **Is an authorized payment captured?** Authorization and capture represent distinct provider decisions for flows that separate them. Settlement occurs later.
5. **How do you validate a webhook?** Verify the provider-specific signature and timing over original bytes. Then authorize account/environment, validate business fields and deduplicate.
6. **Why store both inbox and ledger identity?** The same delivery can repeat, and a distinct event can report the same capture. Protect both boundaries.
7. **Can a broker transaction make payments exactly once?** It cannot change the external provider's operation contract. Use durable identity, state transitions and reconciliation at the effect boundary.
8. **What happens when a provider reports success but the ledger write fails?** Retain or redeliver evidence, query provider status if needed and retry the same local posting atomically.
9. **How do you correct a wrong posting?** Record a linked compensating journal with authorized provenance. Preserve the original history.
10. **Why maintain a reconciliation process if webhooks are reliable?** External reports can be delayed, missing, duplicated and eventually settle differently from an operational capture. Reconciliation establishes completeness and exposes mismatches.

## 9. Production scenarios

### A provider times out during a holiday spike

Throttle new load and preserve accepted operations. Keep timed-out requests pending and query by the provider operation reference. Reuse the original key where the provider permits. Measure age and unresolved amounts, and expose clear status to customers. Avoid assuming the authority can sustain a synchronized retry burst.

### Two verified events disagree on amount

Verify provider account, captured currency, fees, partial capture rules and the original quote. Quarantine both operational contradictions and preserve diagnostic evidence. Query the canonical provider object. Fix mappings or reconcile with an authorized adjustment. Never rewrite the accepted amount based only on event arrival order.

### The merchant reports a double capture

Find payment and provider IDs for both charges and determine whether they represent duplicate business effects, separate intended attempts or incomplete evidence. Confirm provider settlement status. Use the authorized refund workflow with a distinct stable key if a duplicate is verified and policy permits. Repair the operation binding and test reuse after client and worker restart.

### Rollback restores old code but capture events are ahead

Check schema and state compatibility before rolling back. Stop unsupported processing, isolate already recorded effects and deploy a compatible handler. Align provider evidence, local ledger and outgoing fulfillment state. A delayed replay should recognize previously posted journal effects.

## 10. Solved problems

### 1. Walk the capture crash windows

Accept merchant shop and key order-1 for 1,200 cents. The local acceptance commits before any external call. A lost API response yields the same payment ID on replay. After provider dispatch times out, mark unknown. An authenticated provider fact for provider-51 hits the local handler. If it rolls back after generating the journal, the inbox, status and outbox all roll back. The next attempt succeeds and creates one journal effect.

A repeat event-1 returns no new effect. Event-2 for the same provider capture also returns no effect. Event-1 with a different provider reference is a contradiction. Expected final state for shop is captured with one journal header. For another merchant using the same key, its separate pending payment is unaffected. The SQL fixture checks these transaction boundaries and states. Index lookups and insertions take O(log n) per indexed relation under a B-tree model, excluding lock wait and I/O.

### 2. Verify ledger balance without hiding settlement differences

For capture of USD 12.00 the fixture posts +1,200 to provider_receivable and −1,200 to merchant_payable under the agreed sign convention. Sum is zero in that currency. A different configured fee or payout becomes a separate balanced entry. One aggregate sum across currencies can falsely hide imbalance. Check each transaction and currency, and reconcile net provider movement to independent records.

Test two equal opposing amounts, an invalid zero value and a conflicting duplicate. For a general journal with k lines, checking currency totals takes O(k) work and O(c) currency totals. The fixture structurally emits two lines per one-currency capture and does not model payouts.

### 3. Reconcile after an evidence outage

Input is 1,000 locally accepted payments, 940 with posted capture, 40 terminal declines and 20 unknown. Fetch provider records by scoped references and compare amount/currency. Suppose 12 unknown are captured, five declined and three still unresolved. Route the 12 through normal idempotent capture posting, record the five valid state outcomes and keep three for further investigation. Final totals are 952 captured, 45 declined and three unknown. A reported capture missing locally outside that set should enter a case queue instead of creating a blind payment row.

Checkpoint file and row identity and verify duplicate import. Hash joins under bounded batch sizes take expected linear work with corresponding working memory, or use indexed queries for durable state. Test missing refs, duplicated line items and provider reports that disagree with historical currency.

## 11. Quick revision

- Preserve stable request, provider and business-effect identities.
- Treat ambiguous responses as unresolved until verified.
- Persist intent before dispatch and never hold long transactions across provider I/O.
- Verify webhook signatures and business scope, then deduplicate.
- Balance each accounting effect and correct through linked postings.
- Reconcile expected operations, provider outcomes and settlements.

## 12. References

- [Stripe idempotent requests](https://docs.stripe.com/api/idempotent_requests)
- [Stripe webhook signature and delivery guidance](https://docs.stripe.com/webhooks)
- [Stripe payment lifecycle example](https://docs.stripe.com/payments/paymentintents/lifecycle)
- [PostgreSQL 17 locking](https://www.postgresql.org/docs/17/explicit-locking.html)
- [PostgreSQL 17 constraints](https://www.postgresql.org/docs/17/ddl-constraints.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I01 — System design interview framework](I01-system-design-interview-framework.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I02 generated.** Next is [I03 — Notification platform design](I03-notification-platform-design.md) (P0).

**Verification.** Disposable PostgreSQL 17.10 completed all assertions and printed `payment and ledger checks passed`. It exercised acceptance rollback, merchant identity, capture rollback, duplicate and conflicting evidence, journal balance and outgoing event counts. HTTP signatures, provider requests, concurrent transactions and settlement ingestion are explained designs. No payment provider or external database was contacted.
