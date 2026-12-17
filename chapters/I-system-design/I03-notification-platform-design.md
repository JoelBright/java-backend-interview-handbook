# I03 — Notification platform design

## 1. Metadata and learning objectives

Volume I · System design · P0 · Java 25 LTS · Kafka 3.9 concepts.

Review G07 ingestion and partitioning, G08 reliable consumers and G12 overload. Design a multitenant transactional notification platform supporting email, SMS and push. Explain when a submission is durable, how dispatch and retries are paced, and which delivery states can be established from provider evidence.

## 2. Executive overview

A marketplace sends order receipts, shipment notices and password-reset notifications. A single tenant creates a large burst of shipment notices. If every channel shares one connection pool and retry queue, that tenant can block time-sensitive messages everywhere. If the provider times out after accepting one request, a new provider ID could send the message twice.

Separate ingestion from channel dispatch, partition capacity by urgency and tenant, and record compatible delivery states. Acceptance, provider submission, handset or mailbox delivery and user reading are distinct claims.

## 3. Fundamentals

Assume transactional messages only. Require tenant-authenticated producers, template governance, recipient consent where applicable, strict purpose-based data access, independent channels and bounded acceptance-to-dispatch time per class. Design for repeated source records and asynchronous provider callbacks. Some channels provide weak or delayed downstream receipt evidence. Never label provider acceptance as confirmed user delivery.

| Boundary | Stable identity | Decision |
|---|---|---|
| Producer request | Tenant, notification key and payload binding | API acceptance and repeat response |
| Kafka ingress | Source event ID, tenant and schema | Consumer deduplication and validation |
| Delivery job | Tenant, notification, channel and recipient | Unique dispatch intent and attempt policy |
| Provider operation | Durable provider job ID and request key when available | Recover ambiguous send and callback scope |
| Callback | Provider/account/event identity | Conditional status progression and duplicate suppression |

A notification can have several jobs, each with a distinct channel or recipient policy. Store one normalized request with template version and variables, and separate keys for jobs. Avoid putting email, phone numbers or private text into partition keys or logs. Store recipient references and resolve them in authorized dispatch context. Apply suppression and preference policy again where required before dispatch. A queued message can become unauthorized after a consent or configuration change.

## 4. Internal mechanics

### Endpoints and event flow

```text
order/auth service -> events or POST /notifications -> request + outbox
                                          |
                                   validated Kafka ingress
                                          |
                              consumer txn: inbox + jobs
                                          |
           +------------------------------+----------------------------+
           |                              |                            |
        email lane                      SMS lane                    push lane
           |                              |                            |
        quota + adapter                quota + adapter              quota + adapter
           |                              |                            |
     provider accepted -> callbacks -> normalized durable status and metrics
                              |
                    delayed retry or quarantine
```

The API accepts tenant-authenticated `POST /notifications` with idempotency key, class, template version or approved template name and protected recipient references. Return 202 with a durable request ID. `GET /notifications/{id}` returns request and per-channel status to an authorized tenant. Event-based producers write an outbox in their owner service or publish under a proven acceptance contract. A Kafka adapter validates envelope, size, schema, tenant and intended notification purpose. Invalid data goes to controlled quarantine with its identity. A local job transaction claims the source identity and writes normalized jobs together. Commit progress afterward.

Store `(tenant, request_id, event_id, input_digest, class, template_revision, expires_at)` and a delivery row with channel, recipient reference, state, attempts, due time, provider reference and last observed outcome. A unique job key prevents duplicate effects when source repair emits a different event ID. Define state transitions, including queued -> submitting -> submitted, retryable or dead. Provider callbacks can update submitted to delivered or bounced where reliable evidence exists. Some provider events can arrive late or conflict. Verify signatures, scope, identity and permitted transitions. Keep attempts as audit records and avoid regressing state from arrival order.

### Partitioning, rate limits and dispatch

Use a key such as tenant and recipient category or notification where per-recipient sequence matters. Routing by single tenant concentrates large tenants. Partition for sufficient parallelism while enforcing provider and tenant limits separately. A shared broker partition can mix classes. Separate lanes with reserved capacity for urgent transactional messages and a weighted scheduler for fairness. Configure provider, channel, tenant and recipient budgets. A per-process limiter alone multiplies with replica count. Use managed shared budgets or allocated shares with a defined overshoot tolerance. Rate and concurrent connections protect different resources.

At 10 million requests/day average about 116 requests/s. At five times this peak and 1.5 jobs per request the workload reaches about 870 jobs/s. A 60-second provider stall can queue about 52,200 jobs at that rate if admission continues. Set deadlines and admission rules so expired notices are not sent later. Size from real channel mix and quotas, including provider attempts. A password-reset notice should expire before its underlying token and ideally not leak its contents to diagnostic systems.

Dispatch only after acquiring quota and claim ownership. Record stable job/provider identity before call where possible. If a provider rejects temporarily, use durable retry scheduling with exponential backoff, jitter and a bounded attempt/age limit. A permanent invalid address can be suppressed for that channel according to policy. A lost response is uncertain. Use documented idempotency keys or status lookup, and choose explicit duplicate-versus-loss policy where the provider has neither. An automatic switch between providers after an ambiguous success can duplicate notifications.

### Retry lanes, DLQ and privacy

A retry topic or scheduled queue prevents delay from blocking unrelated work and has different ordering than the main log. If strict ordering is required, park newer jobs by recipient/campaign or support version-aware supersession. Preserve initial identity, expiry, attempts and normalized failure category. Redrive a quarantined job with bounded capacity and a controlled approval path. Recheck suppression, consent, deadlines and original side effects. Keep enough evidence for repair without copying sensitive rendered text to broader audiences.

Use per-tenant isolation for tracking APIs and operational views. Channel-specific metrics should distinguish accepted, delivered, expired, suppressed, retried and queued age. Monitor provider error rates, throttling, callbacks, bounces and complaint signals. Treat provider acceptance as the best visible state only where no later evidence exists. Plan redaction and retention by channel and tenant policy.

## 5. Implementation

### Minimal delivery action

```text
claim durable job identity -> check policy and deadline -> acquire quota
dispatch with stable provider identity
confirmed acceptance -> submitted
transient refusal -> schedule retry under the same job identity
permanent failure or expired budget -> controlled terminal state
```

A Spring listener can call a transactional job-creation service before acknowledging Kafka. Separate dispatch from job recording. Use a transactional update, durable attempt record or equivalent idempotent claim for real providers. The Java example has no persistence or external calls, so an adapter outcome is scripted. It models one attempt per tenant per tick and at most two total attempts. It treats success as submitted, not delivered. Its deterministic retry time illustrates scheduling and does not model production jitter.

### Runnable Java 25 example

Run the [complete program](../../examples/I03-notification-platform-design/NotificationQueue.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/I03-notification-platform-design/target examples/I03-notification-platform-design/NotificationQueue.java
java -ea -cp examples/I03-notification-platform-design/target NotificationQueue
```

Expect `tenant quotas, dedupe and terminal delivery states passed`. The assertions verify tenant-local key reuse, priority within insertion order, per-tick quotas, temporary exhaustion, permanent failure and identity conflict. Production queues use indexed eligibility rather than scanning all retained jobs, and must handle adapter exceptions and ambiguous outcomes.

```java
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public final class NotificationQueue {
    enum Channel { EMAIL, SMS, PUSH }
    enum State { QUEUED, RETRY, SUBMITTED, DEAD }
    enum Result { ACCEPTED, TEMPORARY, PERMANENT }
    record Request(String tenant, String key, Channel channel, String recipientRef) {
        Request {
            if (tenant.isBlank() || key.isBlank() || channel == null || recipientRef.isBlank())
                throw new IllegalArgumentException("invalid request");
        }
    }
    record Key(String tenant, String id) {}
    record Job(Request request, State state, int attempts, long due) {}

    static final class Dispatcher {
        private final Map<Key,Job> jobs = new LinkedHashMap<>();
        private final Map<String,Integer> spent = new HashMap<>();
        private long tick = -1;

        void ingest(Request request) {
            var key = new Key(request.tenant(), request.key());
            Job existing = jobs.get(key);
            if (existing != null && !existing.request().equals(request))
                throw new IllegalArgumentException("conflicting identity");
            jobs.putIfAbsent(key, new Job(request, State.QUEUED, 0, 0));
        }

        void dispatch(long time, java.util.function.Function<Request,Result> adapter) {
            if (time < 0 || time < tick) throw new IllegalArgumentException("invalid tick");
            if (time != tick) {
                spent.clear();
                tick = time;
            }
            for (var entry : jobs.entrySet()) {
                var job = entry.getValue();
                var request = job.request();
                if (job.due() > time || job.state() == State.DEAD || job.state() == State.SUBMITTED)
                    continue;
                if (spent.getOrDefault(request.tenant(), 0) == 1) continue;
                long nextTick = Math.incrementExact(time);
                spent.put(request.tenant(), 1);
                int attempts = job.attempts() + 1;
                State next = switch (adapter.apply(request)) {
                    case ACCEPTED -> State.SUBMITTED;
                    case TEMPORARY -> attempts < 2 ? State.RETRY : State.DEAD;
                    case PERMANENT -> State.DEAD;
                };
                entry.setValue(new Job(request, next, attempts, nextTick));
            }
        }

        Job status(String tenant, String key) { return jobs.get(new Key(tenant,key)); }
    }

    public static void main(String[] args) {
        if (!NotificationQueue.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var d = new Dispatcher();
        var east = new Request("east","receipt",Channel.EMAIL,"account-1");
        var west = new Request("west","receipt",Channel.PUSH,"account-2");
        var eastNext = new Request("east","shipment",Channel.SMS,"account-1");
        d.ingest(east);
        d.ingest(east);
        d.ingest(eastNext);
        d.ingest(west);
        d.dispatch(0, r -> r.equals(east) ? Result.TEMPORARY : Result.ACCEPTED);
        assert d.status("east","receipt").state() == State.RETRY;
        assert d.status("east","shipment").state() == State.QUEUED;
        assert d.status("west","receipt").state() == State.SUBMITTED;
        d.dispatch(0, r -> { throw new AssertionError("ran without budget"); });
        d.dispatch(1, r -> Result.TEMPORARY);
        assert d.status("east","receipt").state() == State.DEAD;
        d.dispatch(2, r -> Result.PERMANENT);
        assert d.status("east","shipment").state() == State.DEAD;
        assert d.status("east","shipment").attempts() == 1;
        assert d.status("wrong","receipt") == null;
        try {
            d.ingest(new Request("east","receipt",Channel.EMAIL,"different"));
            throw new AssertionError("conflict accepted");
        } catch (IllegalArgumentException expected) {
            assert d.status("east","receipt").attempts() == 2;
        }
        System.out.println("tenant quotas, dedupe and terminal delivery states passed");
    }
}
```

## 6. Alternatives and trade-offs

| Choice | Strength | Cost |
|---|---|---|
| Synchronous send from originating service | Simple for a small noncritical case | Couples caller to provider and obscures durable retry semantics |
| Central notification ingestion | Consistent validation, templates and delivery status | Shared service needs tenant and priority isolation |
| Per-channel workers | Adapters and capacity tuned to provider contracts | More routes, dashboards and recovery procedures |
| Provider-specific fallback | Diversity of capacity or route | Consent, formatting, identity and ambiguous results differ |
| Delayed persistent jobs | Easy per-job status and flexible scheduling | Hot eligibility indexes and lease management |
| Kafka retry topics | Durable throughput and independently paced listeners | Delay and per-key ordering require explicit implementation |

Direct notifications from an owner service can be appropriate for a small system with one channel and clearly bounded responsibility. Introduce a platform when independent teams need coordinated templates, isolation and multiple channels. Do not send all channels for every event unless explicitly required by product and consent policy.

## 7. Production considerations

Choose short TTLs for reset and verification messages. Use encrypted storage and avoid rendering secrets earlier than required. Keep the sending adapter restricted to approved provider credentials and message classes. Enforce per-tenant recipient budgets and abuse alerts. Audit template changes and distinguish transactional from promotional consent policy.

Keep retry and DLQ controls visible to responders. Monitor queued age by tenant and class without exposing personally identifiable data or unbounded metric series. Reserve capacity for critical notices during a shipment burst. Test a provider unit outage, throttle responses and callbacks that are duplicated or late. Record what triggered any fallback route.

Measure effective provider outcomes separately from local progress. A submitted but bounced email is not delivered. For push tokens removed by the provider, update token validity under a scoped policy. Reconcile missing callbacks periodically where outcomes matter. Maintain ownership of redrive and recovery state when providers, templates or preferences change during the retention horizon.

## 8. Interview questions and answers

1. **Why return 202?** The contract acknowledges durable intake or job creation. Later provider submission and delivery are separately queryable statuses.
2. **What key deduplicates notifications?** Use both source event identity and the business delivery identity scoped by tenant, channel and recipient. A repaired source can change event ID.
3. **Can a queue guarantee one SMS?** No guarantee crosses an external provider boundary without an applicable effect contract. Use idempotency or reconciliation where supported.
4. **How do tenant limits complement channel limits?** Tenant limits protect fairness. Provider and channel limits protect common throughput and concurrency constraints.
5. **Should retries use the same queue?** Short bounded waits can preserve order. Delayed lanes avoid blocking unrelated work and require explicit ordering or supersession policy.
6. **What does submitted mean?** The provider accepted the request according to its response. Delivery, bounce and read access have their own evidence.
7. **Where does validation happen?** At trusted intake, normalized Kafka consumption and again at dispatch for rules that can change, such as suppression, quotas and expiry.
8. **What belongs in a DLQ?** Recoverable identity and diagnostics with minimal sensitive data and restricted access. Provide owner, policy and inspected redrive.
9. **How do you avoid a tenant bursting after scale-out?** Central allowance or allocated shares enforce a fleet-wide quota. Independent per-instance counters grow aggregate capacity with replicas.
10. **How do you choose a partition key?** Choose based on required ordering and expected skew. Separate global quota accounting from key-based serialization.

## 9. Production scenarios

### A large tenant delays reset emails

Compare queue age and resource use by urgency and lane. Give resets reserved admission and dispatch capacity, enforce tenant budgets and suppress expired attempts. Preserve enough capacity for remaining channels. Verify resets reach submitted status before their usefulness deadline and that shipment work drains afterward.

### The SMS provider times out before returning a reference

Consult its documented idempotency and query capabilities using the existing request identity. Keep the status unknown if evidence is insufficient. A fallback provider can duplicate the message if the primary accepted it. Choose the planned behavior based on class and consent rules rather than firing both automatically.

### A redrive sends retired template content

Pause redrive and inspect template version, effective policy and expiry. Rebuild the intended output only after confirming the message may still be sent. Preserve the original identity and diagnostic reason. Some old requests should be closed without sending. Add checks to the redrive path.

### Provider callbacks report bounce after a local success

Interpret local success as submission. Validate callback authenticity and scope, update delivery status using provider evidence and decide on suppression or retry policy. Beware unrelated or duplicate callbacks. Ensure public status distinguishes delivery and failure without exposing provider payloads.

## 10. Solved problems

### 1. Size tenant capacity and catch-up time

At peak 870 jobs/s, provider capacity is 750/s. If this persists for 30 seconds, backlog grows by 3,600 jobs. After peak, incoming rate falls to 550/s and capacity returns to 750/s, leaving 200/s for catch-up, about 18 seconds without retries. If the provider permits only 650/s, catch-up takes about 36 seconds. Allocate critical traffic a reserved share and drop expired work rather than making users wait for old notices.

The calculation is constant arithmetic with stable rates. Verify mixed channel quotas independently, zero residual capacity and spike timing. If the bottleneck is one tenant's ordering group, fleet capacity can be present while that group's age keeps rising.

### 2. Reproduce duplicate, transient and permanent decisions

Use the Java schedule. East ingests receipt twice and one shipment; west ingests its own receipt with the same key. At tick zero, east receipt is temporary and consumes east's permit. West receipt submits on its separate permit. Re-running tick zero dispatches no additional work. At tick one east receipt gets its second temporary outcome and becomes dead. At tick two east shipment gets a permanent rejection and becomes dead after one attempt. A changed east receipt payload raises a conflict.

For n retained jobs the illustrative loop costs O(n) per tick, with average O(1) hash operations per job and O(n) storage. A production indexed eligibility query can select a bounded number of due jobs with stable claims and amortized work driven by eligible jobs rather than all historical ones. Add provider reference and ambiguous response cases before using it to control delivery.

### 3. Decide whether to replay a failed notification

Given a reset message accepted at 10:00 with token expiry 10:05, discovered in quarantine at 10:08, do not dispatch the old link. Close it as expired and let the authorized user initiate a new reset with a new token and identity. For a shipment notice still within expiry, inspect submitted evidence and current preferences, then redrive under the original job identity from the repaired adapter.

Check an already submitted message, missing provider evidence, changed consent and an expired template. Expected outcomes are suppression, reconciliation, authorized bounded replay or closure. Record the reason and preserve operator traceability.

## 11. Quick revision

- Separate durable intake, provider acceptance and final delivery.
- Scope identity by tenant, channel and intended effect.
- Reserve capacity by priority and protect global provider limits.
- Plan retries, DLQ and replay around ordering and expiry.
- Recheck suppression and preferences before sending.
- Report callback and unknown states according to actual evidence.

## 12. References

- [Kafka 3.9 design](https://kafka.apache.org/39/design/design/)
- [Producer configuration](https://kafka.apache.org/39/configuration/producer-configs/)
- [Consumer configuration](https://kafka.apache.org/39/configuration/consumer-configs/)
- [KafkaConsumer API](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)
- [Amazon SES sending activity and events](https://docs.aws.amazon.com/ses/latest/dg/monitor-sending-activity.html)
- [Amazon SES delivery concepts and sender reputation](https://docs.aws.amazon.com/ses/latest/dg/send-email-concepts-deliverability.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I02 — Payment service design](I02-payment-service-design.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I03 generated.** Next is [I04 — E-commerce order and inventory system](I04-e-commerce-order-and-inventory-system.md) (P1).

**Verification.** Strict Java 25 build and assertions passed for separate tenant budgets, scoped key dedupe, retries, terminal failure and conflict rejection. The system design uses Kafka concepts previously verified in G07–G08. This lab simulates channel results and sends no messages.
