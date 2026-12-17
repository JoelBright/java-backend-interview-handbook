# D05 — LLD interview case studies

## 1. Metadata and learning objectives

**Volume D · Software design and low-level design · P0 · Java 25 LTS**

- **Background** · D01 covers contracts, D02 object assembly, D03 behavioral patterns and D04 consistency boundaries. Each case here states its own requirements and assumptions.
- **Environment** · JDK 25, standard library, UTF-8 source files, no preview features. Four independent Java programs and a shared verification harness. External services are simulated.
- **Goals** · Turn ambiguous requirements into explicit APIs, assign decisions to classes, identify the operation that settles a race and demonstrate failure recovery. Explain where a single-JVM guarantee ends.

[Interview method](#3-fundamentals) · [Design and sequence diagrams](#4-internal-mechanics) · [Payment processor](#51-paymentprocessorjava) · [Notification dispatcher](#52-notificationdispatcherjava) · [Order lifecycle](#53-orderlifecyclejava) · [Rate limiter](#54-ratelimiterjava) · [Interview answers](#8-interview-questions-and-answers) · [Verification](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

An order reaches checkout twice because a mobile client lost its connection. The payment provider accepted the first request, but the reply never arrived. A customer support agent tries to cancel the order while a warehouse worker starts packing it. Meanwhile, the client keeps polling and a receipt worker retries delivery.

An interviewer can turn this one story into four different design problems. Each has a different definition of success.

| Case | Invariant to protect | Evidence to collect |
|---|---|---|
| Payment processor | Only the claimant of a new payment key may initiate the external call | Provider invocation count and recorded outcome |
| Notification dispatcher | Only one worker may own an attempt for a delivery at a time | Transport calls, attempt count and final delivery state |
| Order lifecycle | Only one competing transition may consume a given order version | Accepted command, new state and recorded events |
| Rate limiter | Concurrent callers cannot spend the same token twice | Admitted requests against a controlled clock |

The key distinction is **what a repeated request means**. A payment retry should inspect the original attempt. A notification retry can be valid when the previous attempt definitely failed before acceptance. An order command may be stale. A repeated rate-limit check normally consumes another token if allowed.

The examples share a business setting but run independently. The order case allows cancellation of an already paid order only with a recorded refund obligation. The payment case models a single charge attempt. A real refund would have its own identity, authorization and recovery process.

## 3. Fundamentals

### 3.1 A practical interview sequence

Start with a small contract and introduce classes when a decision needs an owner. The following order works for all four prompts.

1. **Define scope.** Ask which operations are required, what a successful response establishes and which failures the caller can observe.
2. **Name the identity.** Decide which tenant, resource, request and version define one operation. Identify material fields that cannot change on a replay.
3. **Write the invariant.** Express it in a sentence that could become a test assertion.
4. **Choose the public API.** Include invalid input, conflicts, uncertain outcomes and ordinary negative answers. Separate trusted evidence from client input.
5. **Draw the calls.** Mark where state changes, where the system leaves the process and where a crash can interrupt the sequence.
6. **Explain concurrency.** Walk through two callers using the same starting state. Point to the atomic operation that decides which one wins.
7. **Demonstrate recovery and change.** Show one failure test, one competing request and one extension that can be added without weakening the invariant.

A good opening for the payment prompt is “I will assume one full payment per logical key, one currency per request and an external provider that can time out after accepting the charge. Do we also need partial capture, refunds or more than one provider?” Continue with the agreed scope. Avoid spending the whole interview listing future capabilities.

### 3.2 Identity and replay contracts

| Identifier | Example | What stays the same on retry? |
|---|---|---|
| Business object | Order O7 | The order keeps its identity as its version changes |
| Payment key | Tenant north, attempt P7 | Order, currency and minor-unit amount |
| Delivery key | Event E7, recipient U4, channel EMAIL | The delivery intent, including the intended template revision |
| Order command | O7, command C5 | Action and expected version |
| Limiter key | Tenant north, client A, route exports | The quota pool whose balance the request consumes |

A correlation ID helps trace requests. An idempotency key identifies one intended business operation. A trace may span several different operations. Conversely, an operation can be retried across multiple traces. Using one identifier for both purposes can make unrelated actions collide.

The sample payment key is scoped by tenant. A caller using a fresh key for the same order can create another payment attempt. If the product requires at most one successful charge per order, add an order-level constraint or payment-intent lifecycle. Key-based deduplication alone cannot infer that two different keys represent the same intent.

### 3.3 Place the atomic decision

A **linearization point** is the instant at which a concurrent operation can be treated as taking effect for the state it protects. Keep the claimed scope precise.

- In payment processing, putIfAbsent chooses the caller entitled to send. The provider decides separately whether the external charge succeeds.
- In delivery, moving from READY or RETRYABLE to SENDING under the job monitor reserves the attempt. The transport runs outside that monitor.
- In the order, version validation, the state change and the in-memory event append share one monitor. Readers use the same monitor.
- In rate limiting, replenishment and deduction happen in one synchronized operation on a bucket.

A thread-safe collection makes its own documented operations safe. It cannot make a separate lookup, business decision and write atomic as a sequence. For example, two threads can both observe that a key is missing before either calls put. Use a conditional operation or protect the entire decision.

### 3.4 Model evidence before choosing a retry

| Observation | What it establishes | Typical next action |
|---|---|---|
| Input rejected before invocation | The adapter was never called | Correct the request |
| Another caller owns the operation | Work may be in progress | Return pending status or retrieve the original result |
| Explicit decline | Provider rejected this attempt | Record the decision and follow the business policy |
| Confirmed temporary refusal before acceptance | No effect occurred under the provider contract | Retry within a bounded policy |
| Timeout after sending | Outcome is uncertain | Reconcile the original identity |
| Old order version | The decision used stale state | Reload and re-evaluate the user's intent |
| Quota exhausted | No permit was consumed by this denial | Wait for the indicated delay and request another permit |

The category “retryable” needs evidence. A transport exception name alone may be insufficient. The dispatcher below uses a specific NOT_ACCEPTED outcome to mean that another attempt is permitted. An ambiguous result has a different state and cannot re-enter the normal retry loop.

## 4. Internal mechanics

### 4.1 Payment processor

**Requirements.** Charge one positive minor-unit amount through a configured gateway. Return an existing status for an identical payment key and payload. Reject conflicting reuse. A missing reply leaves the attempt unresolved. Only trusted reconciliation can move an unresolved attempt to a confirmed final outcome.

```text
Inbound API ──► PaymentProcessor ──► Gateway ──► provider
                      │
                      └──► attempts[tenant, key] = request + status

Caller A       Processor            Attempt registry        Provider
   │               ├── claim ───────────►│                     │
   │               │◄─ inserted ─────────┤                     │
   │               ├── charge with original identity ──────────►│
Caller B           │                     │                     │
   ├─ same key ───►├── claim ───────────►│                     │
   │◄─ IN_FLIGHT ──┤◄─ existing ─────────┤                     │
                   │◄─ timeout ────────────────────────────────┤
                   └── record UNKNOWN
```

The registry owns local request identity. The gateway translates provider evidence. The processor coordinates both. A different provider can implement Gateway, provided it preserves the meaning of each result. If routing is dynamic, remember the chosen provider with the attempt so reconciliation does not accidentally query a different provider.

### 4.2 Notification dispatcher

**Requirements.** Route a delivery through a selected channel, accept only one active sender per delivery and cap total attempts. A channel acceptance means the provider has acknowledged the request. It does not imply receipt by the end user.

```text
Dispatcher ──► jobs[delivery ID] ──► synchronized claim
     │                                      │
     └──► channels[EMAIL or SMS] ◄──────────┘
                    │
               submit outside lock
                    │
        ┌───────────┼─────────────┐
     ACCEPTED   NOT_ACCEPTED    ambiguous
        │           │              │
       DONE    RETRYABLE or      UNKNOWN
                EXHAUSTED
```

The delivery ID binds one immutable message. Sending one event through two intentional channels requires two delivery identities. Switching channels after an uncertain send can duplicate the notification and may violate the recipient's preferences. The API below assumes the upstream caller has resolved authorization, destination and consent.

### 4.3 Order lifecycle

**Requirements.** Support payment confirmation, packing, shipping and cancellation. Reject stale commands and illegal transitions. A paid order cancelled before packing enters REFUND_PENDING. The refund must be confirmed before the order becomes CANCELLED.

| Current state | Action | Next state | Event |
|---|---|---|---|
| NEW | PAY | PAID | PAYMENT_RECORDED |
| NEW | CANCEL | CANCELLED | ORDER_CANCELLED |
| PAID | PACK | PACKING | PACKING_STARTED |
| PAID | CANCEL | REFUND_PENDING | REFUND_REQUESTED |
| PACKING | SHIP | SHIPPED | ORDER_SHIPPED |
| REFUND_PENDING | REFUND | CANCELLED | REFUND_CONFIRMED |

All other pairs are illegal. PAY and REFUND mean verified evidence has arrived. A customer cannot directly assert either fact in a public API. The sample omits returns after shipping and cancellation after packing begins.

```text
Warehouse: PACK(v1) ──┐
                       ├──► Order O7 ──► check replay ──► compare version
Support: CANCEL(v1) ───┘                                      │
                                      accept one transition at v2
                                      record event and receipt
                                      reject the other as stale
```

If cancellation wins, refund processing must use an independently replayable request. If packing wins, cancellation now requires a different business policy. Automatically retrying a stale CANCEL with a newer version could silently change the meaning of the operation.

### 4.4 Rate limiter

**Requirements.** A local token bucket starts full, permits a burst up to capacity B and replenishes one token every P nanoseconds at a continuous rate. Each successful check costs one token. A rejected check returns the earliest wait assuming no competing consumer. No sleeping inside the limiter.

Represent one token as P units of credit. Every elapsed nanosecond contributes one unit. The maximum credit is B × P. This representation retains fractional tokens with integer arithmetic.

```text
Client ──► bucket for one quota key ──► sample monotonic time
                                      ├─ refill up to capacity
                                      ├─ deduct P if available
                                      └─ otherwise return P − current credit
```

For B = 2 and P = 100, the timestamps below are in synthetic nanoseconds.

| Time | Credit after refill | Decision | Credit after check | Wait if denied |
|---:|---:|---|---:|---:|
| 0 | 200 | Allow | 100 | — |
| 0 | 100 | Allow | 0 | — |
| 25 | 25 | Deny | 25 | 75 |
| 75 | 75 | Deny | 75 | 25 |
| 100 | 100 | Allow | 0 | — |
| 1000 | 200 | Allow | 100 | — |

At time 75, the earlier 25 units are still available. Dropping the fractional remainder on each denied check can starve a caller that polls frequently. At time 1000, the bucket is capped. An idle client cannot accumulate unlimited burst credit.

## 5. Implementation

Save each listing in the same empty directory under its public class name. The first four programs run independently. Section 10 adds a fifth file that exercises all four together. Each main method uses explicit checks, so no assertion flags are necessary.

### 5.1 PaymentProcessor.java

**API.** charge accepts an immutable request. status reads the current outcome. reconcile accepts a matching request and definitive evidence from a trusted integration. The exercise allows reconciliation only after UNKNOWN. A live integration would also coordinate callbacks that arrive while the original sender is still waiting.

```java
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class PaymentProcessor {
    public record Key(String tenant, String id) {
        public Key {
            if (tenant.isBlank() || id.isBlank()) throw new IllegalArgumentException("key");
        }
    }

    public record Request(Key key, String order, String currency, long amountMinor) {
        public Request {
            Objects.requireNonNull(key);
            if (order.isBlank() || currency.isBlank() || amountMinor <= 0) {
                throw new IllegalArgumentException("payment");
            }
        }
    }

    public enum Status { IN_FLIGHT, SUCCEEDED, DECLINED, UNKNOWN }
    public enum Evidence { APPROVED, REFUSED }

    @FunctionalInterface
    public interface Gateway {
        Evidence charge(Request request) throws TimeoutException;
    }

    private static final class Attempt {
        final Request request;
        volatile Status status = Status.IN_FLIGHT;
        Attempt(Request request) { this.request = request; }
    }

    private final ConcurrentHashMap<Key, Attempt> attempts = new ConcurrentHashMap<>();
    private final Gateway gateway;

    public PaymentProcessor(Gateway gateway) {
        this.gateway = Objects.requireNonNull(gateway);
    }

    private static Status translate(Evidence evidence) {
        return switch (evidence) {
            case APPROVED -> Status.SUCCEEDED;
            case REFUSED -> Status.DECLINED;
        };
    }

    private static Attempt match(Attempt attempt, Request request) {
        if (attempt == null || !attempt.request.equals(request)) {
            throw new IllegalArgumentException("unknown or conflicting request");
        }
        return attempt;
    }

    public Status status(Request request) {
        return match(attempts.get(request.key()), request).status;
    }

    public Status charge(Request request) {
        var mine = new Attempt(request);
        var prior = attempts.putIfAbsent(request.key(), mine);
        if (prior != null) return match(prior, request).status;
        try {
            mine.status = translate(gateway.charge(request));
        } catch (TimeoutException timeout) {
            mine.status = Status.UNKNOWN;
        } catch (RuntimeException unexpected) {
            mine.status = Status.UNKNOWN;
            throw unexpected;
        }
        return mine.status;
    }

    public Status reconcile(Request request, Evidence evidence) {
        var attempt = match(attempts.get(request.key()), request);
        var confirmed = translate(evidence);
        synchronized (attempt) {
            if (attempt.status == confirmed) return confirmed;
            if (attempt.status != Status.UNKNOWN) {
                throw new IllegalStateException("incompatible evidence");
            }
            attempt.status = confirmed;
            return confirmed;
        }
    }

    public static void main(String[] args) {
        var calls = new AtomicInteger();
        var processor = new PaymentProcessor(request -> {
            calls.incrementAndGet();
            throw new TimeoutException();
        });
        var request = new Request(new Key("north", "P7"), "O7", "INR", 2500);
        if (processor.charge(request) != Status.UNKNOWN
                || processor.charge(request) != Status.UNKNOWN
                || processor.reconcile(request, Evidence.APPROVED) != Status.SUCCEEDED
                || processor.charge(request) != Status.SUCCEEDED
                || calls.get() != 1) throw new AssertionError();
        System.out.println("PaymentProcessor OK");
    }
}
```

**Walkthrough.** The first charge installs an IN_FLIGHT entry and sends once. A timeout sets UNKNOWN. The second charge reads UNKNOWN without sending. A trusted lookup supplies APPROVED, so the stored status becomes SUCCEEDED. Later replays return that status. The key remains bound to the original payload even when the outcome changes.

The registry insertion selects the sender. The volatile status publishes later changes. Reconciliation serializes competing evidence updates on the attempt object and cannot replace a different terminal outcome. The sender is the only writer while IN_FLIGHT. Once it publishes UNKNOWN, it performs no further status writes. The provider call runs outside a map computation and outside the reconciliation monitor.

Expected local lookup cost is O(1) with bounded keys and good dispersion. For p remembered attempts the map retains O(p) records. This is a process-local claim. A crashed process loses the registry and a permanently blocked provider may leave an entry IN_FLIGHT. See §7 for recovery.

### 5.2 NotificationDispatcher.java

**API.** dispatch accepts one immutable message. Calling it again can reserve another attempt only after a definite NOT_ACCEPTED result and while the budget remains. The caller schedules retries. No timer or background worker runs inside the dispatcher.

```java
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class NotificationDispatcher {
    public enum Channel { EMAIL, SMS }
    public enum Reply { ACCEPTED, NOT_ACCEPTED }
    public enum State { READY, SENDING, DONE, RETRYABLE, EXHAUSTED, UNKNOWN }

    public record Message(String deliveryId, String recipient, Channel channel, String body) {
        public Message {
            Objects.requireNonNull(channel);
            if (deliveryId.isBlank() || recipient.isBlank() || body.isBlank()) {
                throw new IllegalArgumentException("message");
            }
        }
    }

    @FunctionalInterface
    public interface Sender {
        Reply send(Message message) throws TimeoutException;
    }

    private static final class Job {
        final Message message;
        State state = State.READY;
        int attempts;
        Job(Message message) { this.message = message; }
    }

    private final Map<Channel, Sender> channels;
    private final int limit;
    private final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();

    public NotificationDispatcher(Map<Channel, Sender> channels, int limit) {
        this.channels = Map.copyOf(channels);
        if (limit < 1) throw new IllegalArgumentException("attempt budget");
        this.limit = limit;
    }

    public State dispatch(Message message) {
        Sender sender = channels.get(message.channel());
        if (sender == null) throw new IllegalArgumentException("unsupported channel");
        Job job = jobs.computeIfAbsent(message.deliveryId(), id -> new Job(message));
        synchronized (job) {
            if (!job.message.equals(message)) throw new IllegalArgumentException("ID conflict");
            if (job.state != State.READY && job.state != State.RETRYABLE) return job.state;
            job.attempts++;
            job.state = State.SENDING;
        }

        Reply reply;
        try {
            reply = Objects.requireNonNull(sender.send(message));
        } catch (TimeoutException timeout) {
            synchronized (job) { return job.state = State.UNKNOWN; }
        } catch (RuntimeException unexpected) {
            synchronized (job) { job.state = State.UNKNOWN; }
            throw unexpected;
        }

        synchronized (job) {
            if (reply == Reply.ACCEPTED) job.state = State.DONE;
            else if (job.attempts >= limit) job.state = State.EXHAUSTED;
            else job.state = State.RETRYABLE;
            return job.state;
        }
    }

    public static void main(String[] args) {
        var calls = new AtomicInteger();
        Sender email = message -> calls.incrementAndGet() == 1
                ? Reply.NOT_ACCEPTED : Reply.ACCEPTED;
        var dispatcher = new NotificationDispatcher(Map.of(Channel.EMAIL, email), 2);
        var message = new Message("E7-U4-email", "U4", Channel.EMAIL, "Receipt ready");
        if (dispatcher.dispatch(message) != State.RETRYABLE
                || dispatcher.dispatch(message) != State.DONE
                || dispatcher.dispatch(message) != State.DONE
                || calls.get() != 2) throw new AssertionError();
        System.out.println("NotificationDispatcher OK");
    }
}
```

**Walkthrough.** The first response explicitly permits retry. The second response is ACCEPTED and a third invocation simply reads DONE. While a sender is blocked, another caller sees SENDING. Synchronization covers the check and claim together, with a second short critical section to publish the outcome.

The attempt limit counts the first call. A budget of two permits one retry. UNKNOWN has no automatic exit in this sample. A production reconciliation worker would resolve it using authenticated provider evidence. Repeated calls to dispatch can retry immediately following NOT_ACCEPTED. If backoff is mandatory, persist nextEligibleAt and enforce it during the claim.

For d distinct deliveries the registry stores O(d) jobs plus their message contents. Hash lookup is expected O(1) for bounded keys. Comparing bodies can cost O(message length). In a large system, use stable references to immutable content with suitable retention and access controls. Avoid storing unlimited sensitive payloads in memory.

### 5.3 OrderLifecycle.java

**API.** Each object represents one order. apply accepts a command ID, expected version and action. Exact replays return the original receipt. A new command must use the current version. Only accepted commands enter the history.

```java
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

public class OrderLifecycle {
    public enum Stage { NEW, PAID, PACKING, SHIPPED, REFUND_PENDING, CANCELLED }
    public enum Action { PAY, PACK, SHIP, CANCEL, REFUND }
    public enum Fact { PAYMENT_RECORDED, PACKING_STARTED, ORDER_SHIPPED,
                       ORDER_CANCELLED, REFUND_REQUESTED, REFUND_CONFIRMED }

    public record Command(String id, long expectedVersion, Action action) {
        public Command {
            if (id.isBlank() || expectedVersion < 0) throw new IllegalArgumentException("command");
            Objects.requireNonNull(action);
        }
    }

    public record Receipt(Stage stage, long version) {}
    public record Event(String orderId, long version, Fact fact) {}
    private record Change(Stage next, Fact fact) {}
    private record Saved(Command command, Receipt receipt) {}

    private final String orderId;
    private final HashMap<String, Saved> history = new HashMap<>();
    private final ArrayList<Event> events = new ArrayList<>();
    private Receipt current = new Receipt(Stage.NEW, 0);

    public OrderLifecycle(String orderId) {
        if (orderId.isBlank()) throw new IllegalArgumentException("order");
        this.orderId = orderId;
    }

    private static Change change(Stage stage, Action action) {
        return switch (stage) {
            case NEW -> switch (action) {
                case PAY -> new Change(Stage.PAID, Fact.PAYMENT_RECORDED);
                case CANCEL -> new Change(Stage.CANCELLED, Fact.ORDER_CANCELLED);
                default -> throw new IllegalStateException("new order");
            };
            case PAID -> switch (action) {
                case PACK -> new Change(Stage.PACKING, Fact.PACKING_STARTED);
                case CANCEL -> new Change(Stage.REFUND_PENDING, Fact.REFUND_REQUESTED);
                default -> throw new IllegalStateException("paid order");
            };
            case PACKING -> {
                if (action != Action.SHIP) throw new IllegalStateException("packing");
                yield new Change(Stage.SHIPPED, Fact.ORDER_SHIPPED);
            }
            case REFUND_PENDING -> {
                if (action != Action.REFUND) throw new IllegalStateException("refund pending");
                yield new Change(Stage.CANCELLED, Fact.REFUND_CONFIRMED);
            }
            case SHIPPED, CANCELLED -> throw new IllegalStateException("terminal order");
        };
    }

    public synchronized Receipt apply(Command command) {
        Saved old = history.get(command.id());
        if (old != null) {
            if (!old.command().equals(command)) throw new IllegalArgumentException("ID conflict");
            return old.receipt();
        }
        if (command.expectedVersion() != current.version()) {
            throw new IllegalStateException("stale version");
        }
        Change change = change(current.stage(), command.action());
        var next = new Receipt(change.next(), Math.incrementExact(current.version()));
        events.add(new Event(orderId, next.version(), change.fact()));
        history.put(command.id(), new Saved(command, next));
        current = next;
        return next;
    }

    public synchronized Receipt current() { return current; }
    public synchronized List<Event> events() { return List.copyOf(events); }

    public static void main(String[] args) {
        var order = new OrderLifecycle("O7");
        var payment = new Command("pay", 0, Action.PAY);
        var paid = order.apply(payment);
        var pending = order.apply(new Command("stop", 1, Action.CANCEL));
        var done = order.apply(new Command("verified", 2, Action.REFUND));
        if (pending.stage() != Stage.REFUND_PENDING || done.stage() != Stage.CANCELLED
                || !order.apply(payment).equals(paid) || !order.current().equals(done)
                || order.events().size() != 3
                || order.events().get(1).fact() != Fact.REFUND_REQUESTED) {
            throw new AssertionError();
        }
        System.out.println("OrderLifecycle OK");
    }
}
```

**Walkthrough.** The original PAY returns PAID at version 1. Cancellation creates a refund obligation at version 2. Verified REFUND completes cancellation at version 3. Replaying PAY still returns its version-1 receipt and creates no event. The current order stays CANCELLED.

The order is the aggregate root. The example records facts and performs no external callbacks under the lock. A concurrent reader sees the state before or after a command through synchronized accessors. Two separate accessor calls can still observe different revisions if a write occurs between them. Expose one synchronized snapshot operation if a consumer needs a consistent pair of state and events.

For c accepted commands, retaining receipts and events costs O(c) space. The small acyclic model admits at most three accepted transitions per order. Expected lookup is O(1) for bounded keys. Taking an event snapshot is O(c). Extending the lifecycle with returns would require new transition and event rules, including how previously shipped orders are handled.

### 5.4 RateLimiter.java

**API.** Create one bucket per quota identity. Supply capacity, a positive refill period in nanoseconds and a monotonic time source. Call acquire to obtain either a permit or a wait estimate. Use System::nanoTime for elapsed time within a running JVM. Tests supply deterministic timestamps.

```java
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

public class RateLimiter {
    public record Decision(boolean allowed, long retryAfterNanos) {}

    private final long ceiling;
    private final long period;
    private final LongSupplier clock;
    private long credit;
    private long last;

    public RateLimiter(long capacity, long periodNanos, LongSupplier clock) {
        if (capacity <= 0 || periodNanos <= 0) throw new IllegalArgumentException("bucket");
        this.clock = Objects.requireNonNull(clock);
        period = periodNanos;
        ceiling = Math.multiplyExact(capacity, period);
        credit = ceiling;
        last = clock.getAsLong();
    }

    public synchronized Decision acquire() {
        long now = clock.getAsLong();
        long elapsed = now - last;
        if (elapsed < 0) throw new IllegalStateException("invalid elapsed time");
        last = now;
        long room = ceiling - credit;
        credit += Math.min(elapsed, room);
        if (credit < period) return new Decision(false, period - credit);
        credit -= period;
        return new Decision(true, 0);
    }

    public static void main(String[] args) {
        var now = new AtomicLong();
        var limiter = new RateLimiter(2, 100, now::get);
        if (!limiter.acquire().allowed() || !limiter.acquire().allowed()) {
            throw new AssertionError("initial burst");
        }
        now.set(25);
        if (!limiter.acquire().equals(new Decision(false, 75))) throw new AssertionError();
        now.set(75);
        if (!limiter.acquire().equals(new Decision(false, 25))) throw new AssertionError();
        now.set(100);
        if (!limiter.acquire().allowed()) throw new AssertionError("refill");
        now.set(1000);
        if (!limiter.acquire().allowed() || !limiter.acquire().allowed()
                || limiter.acquire().allowed()) throw new AssertionError("cap");
        System.out.println("RateLimiter OK");
    }
}
```

**Why the arithmetic holds.** Before each call, credit is between zero and ceiling. Adding at most ceiling − credit cannot overflow and cannot exceed the configured burst. The method deducts only when there is enough credit. A failed attempt retains its partial balance. Sampling the clock inside the synchronized section prevents a delayed caller from applying an older timestamp after a later caller.

System.nanoTime has an arbitrary origin. Subtraction measures elapsed time for intervals representable as a nonnegative signed long difference, including ordinary counter wraparound. The guard rejects a backward test clock or an unsupported elapsed interval. Do not persist these timestamps across JVM restarts or compare readings from different machines.

The constructor rejects a capacity-period product that overflows long. The representation supports rates expressible as one token per integral nanosecond period. For a contract such as exactly three tokens per second, rounding a period introduces drift. Use rational units with checked arithmetic when precision matters.

Each acquire uses O(1) time excluding lock waiting and O(1) state per bucket. The estimate is a lower bound under no competing consumption. Another caller may take the next permit. The synchronized method makes no fairness promise.

## 6. Alternatives and trade-offs

### 6.1 Select the concurrency boundary

| Option | Useful when | Cost or failure mode |
|---|---|---|
| One synchronized service | Very small local demos | Unrelated keys contend, and slow I/O can stall everyone |
| Per-key job or aggregate monitor | Independent keys in one JVM | Lock ownership and entry lifecycle must be coordinated |
| Optimistic versioned write | Independent application replicas with moderate contention | A conflict requires reloading and re-evaluating the intent |
| Pessimistic row lock | Contention is high and the transaction is short | Lock waits and deadlocks require monitoring and recovery |
| Partitioned command processing | Per-key serialization aligns with workload | Hot partitions, rebalancing and replay still require a consistency policy |

Removing a job from a map while its owner is sending can create a second monitor for the same key. A replacement job could issue another send. Define when an entry is terminal and when its replay guarantee expires before adding eviction.

### 6.2 Select the rate-limit algorithm

| Algorithm | Per-key working state | What it controls | Edge case |
|---|---|---|---|
| Fixed window counter | O(1) | Requests in a calendar bucket | Two bursts can straddle the reset boundary |
| Sliding log | O(number of retained timestamps) | Exact count over the preceding interval | Memory and expiry work grow with traffic |
| Weighted sliding counter | O(1) for two buckets | Approximate recent usage | Assumed distribution within the old bucket can be wrong |
| Token bucket | O(1) | Burst allowance plus sustained refill | Does not guarantee a strict count in every rolling window |
| Paced queue | O(backlog) | Smooth output at a configured pace | Queueing introduces wait, cancellation and overflow decisions |

A bucket of capacity 10 refilling one token every 100 ms can allow 10 calls at time zero and another 9 by 900 ms. That is legal for this token bucket. It would violate a requirement of at most 10 calls in every one-second rolling interval. Choose the contract before the algorithm.

### 6.3 Extension points and Java versions

For payments, replace Gateway when a provider changes. For notifications, register a Sender for an enabled channel and define its failure vocabulary. Adding an enum constant also requires recompiling and reviewing channel-specific consumers. For orders, keep the transition model explicit and test all new state/action pairs. For limits, separate quota policy, bucket lookup and time source when several endpoints share infrastructure.

The designs use constructor injection and ordinary Java synchronization. A Java 8 port can keep the functional interfaces, ConcurrentHashMap operations, checked arithmetic and monotonic clock. Replace records with immutable value classes, switch expressions with statements, var with explicit types and collection snapshots with defensive copies. The virtual-thread harness uses Java 21 or later APIs. Run it on Java 8 with a suitable executor and explicit shutdown. Verification here uses Java 25.

## 7. Production considerations

### 7.1 Translate the local APIs into service contracts

The following is an illustrative service boundary. Authentication, authorization, transport validation and persistence would sit around the Java examples.

| Operation | Request and response | Important distinction |
|---|---|---|
| POST /payments | Scoped idempotency key and immutable order, amount and currency | An unresolved attempt can return 202 with a status reference. Conflicting reuse can return 409 |
| GET /payments/{id} | Authorized lookup of the recorded attempt | Never treat the identifier alone as authorization |
| POST /deliveries | Stable delivery ID, channel and immutable content reference | Return acceptance only after the documented durability boundary |
| POST /orders/{id}/commands | Command ID, expected version and allowed action | Stale state and illegal action need distinguishable error reasons |
| Request through a quota filter | Authenticated quota identity and route policy | An exhausted quota can return HTTP 429 with Retry-After |

When expressing a positive wait in whole seconds, round upward. For positive nanos, `1 + (nanos - 1) / 1_000_000_000L` avoids the overflow hazard of adding a full second before dividing. At a one-nanosecond wait the result is one second. Retry-After is guidance. It does not reserve the next permit.

### 7.2 Persistence and recovery

| Record | Suggested identity | State needed for recovery |
|---|---|---|
| Payment attempt | Tenant and payment key | Request fingerprint, provider identity, status, provider reference, timestamps and version |
| Delivery job | Tenant and delivery ID | Payload reference, destination scope, channel, attempt count, next eligible time, claim metadata and outcome |
| Order | Tenant and order ID | Lifecycle stage, version and references to verified external effects |
| Command receipt | Order identity and command ID | Canonical command fields and original receipt |
| Outbox event | Stable event ID | Aggregate identity, version, type, payload revision and publication state |
| Shared quota bucket | Authorized quota identity and policy | Balance and timestamp from a single consistent time domain |

For a payment, commit an atomic claim before contacting the provider. Persist the original provider key. If a process fails after sending, treat the unfinished claim as potentially effective. Reconcile using the original provider's documented lookup or idempotency behavior. A lease expiring is evidence about worker ownership. It says nothing about whether the provider acted.

For an order, persist the versioned transition, original receipt and outbox event in one transaction. A relay can publish after commit. A crash after broker acceptance and before recording relay completion can cause duplicate events. A notification consumer needs a stable delivery identity and its own external-effect recovery policy.

For distributed quotas, four independent replicas each granting a full burst of ten could jointly grant forty. Use one authoritative atomic update per quota key, deliberately allocate disjoint sub-budgets, or document an approximate limit. Use a common time source for coordinated updates. Evicting a partially depleted bucket too early grants fresh burst capacity. A conservative idle expiry allows enough time for the balance to have refilled fully and coordinates removal with in-flight acquisitions.

### 7.3 Operations and security

- **Bound work.** Limit identifier and message sizes, active quota keys, queues, outbound concurrency and attempts. A unique-key flood can consume memory even when every individual key respects its limit.
- **Protect evidence.** Verify payment and refund confirmations against the intended tenant, order, amount, currency and provider attempt. Keep raw credentials and sensitive message content out of logs. Limit access to status endpoints.
- **Separate metrics.** Measure gateway sends, replay hits, conflict counts, unresolved age, delivery acceptance versus receipt, stale order commands, permit denials and bucket cardinality. Use bounded metric dimensions.
- **Plan failure policy.** If the shared limiter is unavailable, define whether a route rejects, serves from a conservative local budget or temporarily permits requests. A public read endpoint and an expensive external operation can justify different decisions.
- **Test integration boundaries.** Exercise concurrent database claims on separate connections, crash recovery, duplicate callbacks, delayed delivery and provider-specific status mapping. A successful in-memory race test cannot verify those behaviors.

## 8. Interview questions and answers

### 1. How do you begin an LLD interview without overdesigning?

I clarify one operation, the required success condition and the most damaging failure. I write the invariant and a small public API. Then I trace a successful call and a failure through the same classes. If a new requirement creates a separate responsibility, I introduce the boundary and explain what it protects.

### 2. Why use putIfAbsent for the payment claim?

A separate containsKey followed by put allows both callers to observe absence. Conditional insertion chooses one owner for that key in the shared map. Only the owner contacts the provider. The external call stays outside the map update so unrelated registry work does not depend on provider latency.

### 3. Is a timeout a retryable payment failure?

A timeout gives insufficient evidence about the remote result. I preserve the attempt identity, mark uncertainty and use the provider's supported reconciliation mechanism. I retry the external effect only under an explicit provider guarantee or after establishing that it did not happen.

### 4. Why distinguish DONE from delivered in the notification example?

The transport acknowledges submission. Actual receipt may arrive later through a callback or may remain unobservable. If the product promises delivery tracking, I add provider references and separate acceptance, delivery and failure states with authenticated callback processing.

### 5. Can a notification worker simply retry on every exception?

No. An exception before contacting the transport and a lost reply after acceptance have different consequences. I classify known failures at the adapter boundary, cap attempts and schedule retries only under the agreed policy. I avoid silently duplicating a message through a second channel.

### 6. Why check command history before the order version?

An accepted command advances the version. An identical retry necessarily carries an older expected version once that command succeeds. Checking history first lets me return its original receipt. I compare the entire canonical command before replaying to reject changed intent under the same ID.

### 7. Why model REFUND_PENDING instead of changing PAID directly to CANCELLED?

The customer may be entitled to a refund that has not completed. The pending state exposes an obligation to operations and prevents packing while reconciliation is underway. A verified refund completes cancellation. A failed refund may require repair or escalation.

### 8. Why use a monotonic clock for a local limiter?

The policy depends on elapsed time. A wall clock can jump when adjusted. I inject a time source so boundary tests advance time exactly and run without sleeps. I keep timestamps inside the clock domain that created them and use a shared authority for distributed enforcement.

### 9. How would you enforce both tenant and user limits?

First define whether a user-level denial should spend tenant capacity. If both must be charged together, coordinate the checks and deductions as one operation with a consistent lock order or an atomic shared-store implementation. Two independent acquire calls can consume one budget even when the second denies.

### 10. What is the difference between passing a race test and proving a concurrency guarantee?

A test exercises schedules chosen by one runtime. I still need to identify the protected state, the operation deciding ownership and every path that reads or writes it. Then I test an intentionally forced interleaving and check downstream effects, including calls that should never occur.

## 9. Production scenarios

### 1. A customer sees two debits despite idempotency keys. What do you check?

Compare business order identity, tenant, original key, provider reference and request fingerprints through protected audit records. Two different keys can both satisfy a per-key rule. Check whether retries changed providers, whether a claim expired and whether the provider received the same external key. Reconcile the actual effects before authorizing a corrective action.

### 2. A notification backlog grows after a provider incident. How do you recover?

Separate definite rejections, ambiguous submissions and jobs already accepted. Prioritize unresolved high-value messages, respect expiry and current consent, and pace retries against the recovering provider. Monitor oldest job age and acceptance rate. Replaying the entire queue can overload the provider and duplicate accepted messages.

### 3. Packing and cancellation both appear successful. What evidence matters?

Inspect the two expected versions, stored receipts and committed order events. Both actions claiming the same predecessor version suggests a missing conditional update or separate unsynchronized state owners. If the warehouse already acted, coordinate a physical stop or return process. Editing the database status alone cannot undo a shipment.

### 4. A rate limiter works in tests but allows larger bursts after autoscaling. Why?

Check whether each instance starts with a fresh full bucket and whether requests for the same tenant are spread across instances. Replay a fixed workload at several replica counts. If the contract is global, move the decision to a shared authority or partition the allowance deliberately. Verify what happens during restarts, ownership migration and shared-store outages.

## 10. Solved problems

The four implementations in §5 are the systems under test. The following exercises add independent checks for their most important invariants. Save the combined solution as CaseChecks.java alongside the other four files.

### 10.1 Payment — force a duplicate while the gateway is blocked

**Input.** One payment key, one original caller and 32 identical followers. Hold the gateway open using a latch. Also submit a changed amount under the same key.

**Expected.** Every follower observes IN_FLIGHT. The changed payload is rejected. Once released, the owner receives SUCCEEDED and replays observe that status. Exactly one provider call occurs.

**Approach.** Wait for the owner to enter the gateway before starting the followers. Release the provider in a finally block. A timeout on the test wait turns an accidental lock held across the remote call into a test failure instead of an indefinite hang in the expected path.

### 10.2 Notification — distinguish refusal, exhaustion and uncertainty

**Input.** Hold an initial send open and submit an identical duplicate. Separately, use a sender that always returns NOT_ACCEPTED with budget two and a sender that times out.

**Expected.** The overlapping caller observes SENDING. The refusing sender runs twice before exhaustion, and the ambiguous sender runs once even when dispatch is called again. Reusing a delivery ID with a different body must fail.

**Approach.** Record actual transport invocations and check states independently. A dispatcher returning DONE twice can still be wrong if it sent twice.

### 10.3 Order — test every pair and race two valid commands

**Input.** Build each of the six reachable stages from a fresh order. Try all five actions in each stage. Then release PACK and CANCEL concurrently against one paid order at version 1.

**Expected.** Six legal pairs produce the specified stage and event. The other 24 preserve state and event history. Exactly one contender advances the paid order to version 2. A replay of the winner returns its original receipt.

**Approach.** Use a separately written table of expected stage/event pairs. Create each starting state through its legal history without exposing a state setter. Compare both result and event, then test that a losing command cannot append a second event.

### 10.4 Limiter — verify refill arithmetic and simultaneous spending

**Input.** Vary capacity from 1 through 4 and period from 1 through 5. For each pair enumerate four successive time gaps chosen from 0, 1, 2, 5 and 12. Separately, start 128 callers against one full bucket of capacity seven with a frozen clock.

**Expected.** Each gap sequence agrees with a reference calculation that adds one credit per synthetic nanosecond. The fixed-time burst admits exactly seven callers. The reference uses 4 × 5 × 5⁴ = 12,500 sequences and 50,000 individual acquire comparisons.

**Approach.** The reference evolves time one tick at a time, independent of the optimized jump calculation. The harness also tests multiplication overflow, a backward clock and a signed timestamp wrap. All time arithmetic uses artificially small intervals where the reference loop is practical.

### CaseChecks.java — complete executable solution

```java
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class CaseChecks {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(10, TimeUnit.SECONDS), "latch timeout");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static void payments() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sends = new AtomicInteger();
        var processor = new PaymentProcessor(request -> {
            sends.incrementAndGet();
            entered.countDown();
            await(release);
            return PaymentProcessor.Evidence.APPROVED;
        });
        var key = new PaymentProcessor.Key("north", "P7");
        var request = new PaymentProcessor.Request(key, "O7", "INR", 2500);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var owner = pool.submit(() -> processor.charge(request));
            try {
                await(entered);
                var followers = new ArrayList<Future<PaymentProcessor.Status>>();
                for (int i = 0; i < 32; i++) {
                    followers.add(pool.submit(() -> processor.charge(request)));
                }
                for (var future : followers) {
                    check(future.get(5, TimeUnit.SECONDS) == PaymentProcessor.Status.IN_FLIGHT,
                            "overlapping payment");
                }
                rejects(IllegalArgumentException.class, () -> processor.charge(
                        new PaymentProcessor.Request(key, "O7", "INR", 2600)));
            } finally {
                release.countDown();
            }
            check(owner.get() == PaymentProcessor.Status.SUCCEEDED, "owner");
        }
        check(processor.charge(request) == PaymentProcessor.Status.SUCCEEDED
                && sends.get() == 1, "payment replay");
        rejects(IllegalStateException.class,
                () -> processor.reconcile(request, PaymentProcessor.Evidence.REFUSED));
        var declined = new PaymentProcessor(r -> PaymentProcessor.Evidence.REFUSED);
        check(declined.charge(request) == PaymentProcessor.Status.DECLINED, "decline");
        System.out.println("Payment | 32 followers, 1 provider call");
    }

    private static void notifications() throws Exception {
        var email = NotificationDispatcher.Channel.EMAIL;
        var message = new NotificationDispatcher.Message("M7", "U4", email, "receipt");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sends = new AtomicInteger();
        NotificationDispatcher.Sender slow = m -> {
            sends.incrementAndGet();
            entered.countDown();
            await(release);
            return NotificationDispatcher.Reply.ACCEPTED;
        };
        var dispatcher = new NotificationDispatcher(Map.of(email, slow), 2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var owner = pool.submit(() -> dispatcher.dispatch(message));
            try {
                await(entered);
                var duplicate = pool.submit(() -> dispatcher.dispatch(message));
                check(duplicate.get(5, TimeUnit.SECONDS) == NotificationDispatcher.State.SENDING,
                        "concurrent delivery");
            } finally {
                release.countDown();
            }
            check(owner.get() == NotificationDispatcher.State.DONE && sends.get() == 1, "send");
        }
        rejects(IllegalArgumentException.class, () -> dispatcher.dispatch(
                new NotificationDispatcher.Message("M7", "U4", email, "changed")));
        var refusals = new AtomicInteger();
        NotificationDispatcher.Sender refused = m -> {
            refusals.incrementAndGet();
            return NotificationDispatcher.Reply.NOT_ACCEPTED;
        };
        var bounded = new NotificationDispatcher(Map.of(email, refused), 2);
        check(bounded.dispatch(message) == NotificationDispatcher.State.RETRYABLE
                && bounded.dispatch(message) == NotificationDispatcher.State.EXHAUSTED
                && bounded.dispatch(message) == NotificationDispatcher.State.EXHAUSTED
                && refusals.get() == 2, "retry budget");
        var timeouts = new AtomicInteger();
        NotificationDispatcher.Sender uncertain = m -> {
            timeouts.incrementAndGet();
            throw new TimeoutException();
        };
        var lost = new NotificationDispatcher(Map.of(email, uncertain), 2);
        check(lost.dispatch(message) == NotificationDispatcher.State.UNKNOWN
                && lost.dispatch(message) == NotificationDispatcher.State.UNKNOWN
                && timeouts.get() == 1, "ambiguous delivery");
        System.out.println("Delivery | overlap, exhaustion and uncertainty OK");
    }

    private static OrderLifecycle at(OrderLifecycle.Stage stage) {
        var order = new OrderLifecycle("O7");
        String path = switch (stage) {
            case NEW -> "";
            case PAID -> "PAY";
            case PACKING -> "PAY PACK";
            case SHIPPED -> "PAY PACK SHIP";
            case REFUND_PENDING -> "PAY CANCEL";
            case CANCELLED -> "CANCEL";
        };
        if (!path.isEmpty()) {
            for (String step : path.split(" ")) {
                order.apply(new OrderLifecycle.Command(step, order.current().version(),
                        OrderLifecycle.Action.valueOf(step)));
            }
        }
        check(order.current().stage() == stage, "setup " + stage);
        return order;
    }

    private static void orders() throws Exception {
        var legal = Map.of(
                "NEW/PAY", "PAID/PAYMENT_RECORDED",
                "NEW/CANCEL", "CANCELLED/ORDER_CANCELLED",
                "PAID/PACK", "PACKING/PACKING_STARTED",
                "PAID/CANCEL", "REFUND_PENDING/REFUND_REQUESTED",
                "PACKING/SHIP", "SHIPPED/ORDER_SHIPPED",
                "REFUND_PENDING/REFUND", "CANCELLED/REFUND_CONFIRMED");
        int accepted = 0, rejected = 0;
        for (var stage : OrderLifecycle.Stage.values()) {
            for (var action : OrderLifecycle.Action.values()) {
                var order = at(stage);
                var before = order.current();
                var events = order.events();
                var command = new OrderLifecycle.Command("test", before.version(), action);
                String expected = legal.get(stage + "/" + action);
                if (expected == null) {
                    rejects(IllegalStateException.class, () -> order.apply(command));
                    check(before.equals(order.current()) && events.equals(order.events()),
                            "rejection mutated order");
                    rejected++;
                } else {
                    var result = order.apply(command);
                    var event = order.events().getLast();
                    check(expected.equals(result.stage() + "/" + event.fact())
                            && result.version() == before.version() + 1
                            && event.version() == result.version()
                            && result.equals(order.apply(command))
                            && order.events().size() == events.size() + 1, "transition");
                    accepted++;
                }
            }
        }
        check(accepted == 6 && rejected == 24, "transition coverage");
        var order = at(OrderLifecycle.Stage.PAID);
        var start = new CountDownLatch(1);
        var pack = new OrderLifecycle.Command("warehouse", 1, OrderLifecycle.Action.PACK);
        var cancel = new OrderLifecycle.Command("support", 1, OrderLifecycle.Action.CANCEL);
        int wins = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<Boolean>>();
            for (var command : new OrderLifecycle.Command[]{pack, cancel}) {
                futures.add(pool.submit(() -> {
                    await(start);
                    try {
                        order.apply(command);
                        return true;
                    } catch (IllegalStateException stale) {
                        if (!"stale version".equals(stale.getMessage())) throw stale;
                        return false;
                    }
                }));
            }
            start.countDown();
            for (var result : futures) if (result.get()) wins++;
        }
        var winner = order.current().stage() == OrderLifecycle.Stage.PACKING ? pack : cancel;
        check(wins == 1 && order.current().version() == 2
                && order.apply(winner).equals(order.current()) && order.events().size() == 2,
                "order race");
        rejects(IllegalArgumentException.class, () -> order.apply(
                new OrderLifecycle.Command(winner.id(), 1, OrderLifecycle.Action.SHIP)));
        System.out.println("Order | 6 legal, 24 rejected, 1 race winner");
    }

    private static void limits() throws Exception {
        int[] gaps = {0, 1, 2, 5, 12};
        int comparisons = 0;
        for (int capacity = 1; capacity <= 4; capacity++) {
            for (int period = 1; period <= 5; period++) {
                for (int code = 0; code < 625; code++) {
                    var time = new AtomicLong();
                    var limiter = new RateLimiter(capacity, period, time::get);
                    int digits = code;
                    int max = capacity * period, balance = max;
                    for (int step = 0; step < 4; step++) {
                        int gap = gaps[digits % gaps.length];
                        digits /= gaps.length;
                        for (int tick = 0; tick < gap; tick++) {
                            if (balance < max) balance++;
                        }
                        time.addAndGet(gap);
                        boolean allow = balance >= period;
                        long wait = allow ? 0 : period - balance;
                        if (allow) balance -= period;
                        var actual = limiter.acquire();
                        check(actual.allowed() == allow && actual.retryAfterNanos() == wait,
                                "limiter " + capacity + "/" + period + "/" + code + "/" + step);
                        comparisons++;
                    }
                }
            }
        }
        rejects(ArithmeticException.class, () -> new RateLimiter(Long.MAX_VALUE, 2, () -> 0));
        rejects(IllegalArgumentException.class, () -> new RateLimiter(1, 0, () -> 0));
        var clock = new AtomicLong(Long.MAX_VALUE - 1);
        var wrapped = new RateLimiter(1, 3, clock::get);
        check(wrapped.acquire().allowed(), "initial token");
        clock.addAndGet(3);
        check(wrapped.acquire().allowed(), "clock wrap");
        clock.decrementAndGet();
        rejects(IllegalStateException.class, wrapped::acquire);

        var frozen = new RateLimiter(7, 100, () -> 0L);
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<RateLimiter.Decision>>();
        int permits = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 128; i++) {
                results.add(pool.submit(() -> {
                    await(start);
                    return frozen.acquire();
                }));
            }
            start.countDown();
            for (var future : results) {
                var decision = future.get();
                if (decision.allowed()) permits++;
                else check(decision.retryAfterNanos() == 100, "frozen wait");
            }
        }
        check(permits == 7 && comparisons == 50_000, "permit count");
        System.out.println("Limiter | " + comparisons + " comparisons, 7 of 128 admitted");
    }

    public static void main(String[] args) throws Exception {
        payments();
        notifications();
        orders();
        limits();
    }
}
```

Compile and run all five programs together.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror PaymentProcessor.java NotificationDispatcher.java OrderLifecycle.java RateLimiter.java CaseChecks.java
java PaymentProcessor
java NotificationDispatcher
java OrderLifecycle
java RateLimiter
java CaseChecks
```

Expected output

```text
PaymentProcessor OK
NotificationDispatcher OK
OrderLifecycle OK
RateLimiter OK
Payment | 32 followers, 1 provider call
Delivery | overlap, exhaustion and uncertainty OK
Order | 6 legal, 24 rejected, 1 race winner
Limiter | 50000 comparisons, 7 of 128 admitted
```

The first two concurrency tests hold the original sender inside a scripted adapter while checking duplicate requests. The order and limiter tests permit contention without guaranteeing simultaneous execution. The deterministic arithmetic reference checks a bounded input domain. None of these checks substitutes for database isolation, crash recovery or multi-replica tests.

## 11. Quick revision

| Case | Lead with this contract | Follow-up that changes the design |
|---|---|---|
| Payment processor | One claimant per scoped key, explicit uncertainty and conflict handling | Prevent a second charge under a different key |
| Notification dispatcher | One active attempt per delivery and a bounded retry policy | Durable scheduling, consent changes and provider callbacks |
| Order lifecycle | Validate transition and version, retain the original receipt | Coordinate a refund or cancellation after fulfillment begins |
| Rate limiter | Define burst, sustained rate, quota identity and time domain | Enforce a global limit across replicas or an exact rolling window |

**Opening statement.** “I will identify the business key, define what success means and trace the operation twice under contention before deciding how many classes are necessary.”

**Failure argument.** “I distinguish a confirmed rejection from a missing reply. Retries depend on the evidence available and the identity the downstream system can recognize.”

**Verification argument.** “I check the number of external invocations, the state after rejection and the exact point at which a request becomes the owner. Then I explain which assumptions change when we introduce another JVM.”

## 12. References

- The Java 25 [ConcurrentHashMap API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html) documents conditional insertion and atomic computation. [Map](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Map.html) covers unmodifiable snapshots.
- [System.nanoTime](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/System.html) documents the time origin and elapsed-time calculation. [Executors](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html) and [CountDownLatch](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CountDownLatch.html) describe the concurrency tools in the harness.
- [RFC 6585, section 4](https://www.rfc-editor.org/rfc/rfc6585.html#section-4) specifies HTTP 429. [RFC 9110, Retry-After](https://www.rfc-editor.org/rfc/rfc9110.html#name-retry-after) defines the permitted header forms.
- AWS Prescriptive Guidance describes the [transactional outbox pattern](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html) and duplicate message considerations.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · D04 — Application architecture](D04-application-architecture.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**D05 completes generation of Volume D.** Next is **E01 — Spring IoC and dependency injection** (P0), opening Volume E on Spring Framework and Spring Boot. Use `NEXT` to generate E01 or `READ AND NEXT` to confirm D05 as read and generate E01.

**Verification.** The five listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. All five programs ran successfully. CaseChecks ran in five fresh JVMs. The examples use local state, simulated transports and controlled time. No live payment, notification, HTTP endpoint or distributed datastore was exercised.
