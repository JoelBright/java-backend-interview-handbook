# D03 — Behavioral patterns

## 1. Metadata and learning objectives

**Volume D · Software design and low-level design · P0 · Java 25 LTS**

- **Background** · D01 covers behavioral contracts and D02 explains object construction and delegation. This chapter focuses on who decides what happens next.
- **Environment** · JDK 25, UTF-8 source, standard library only, no preview flags. Six runnable Java listings share a directory. All payment evidence and notification transports are simulated.
- **Goals** · Choose between Strategy, Observer, Template Method, Chain of Responsibility, State and Command. Trace a failed notification without repeating a payment. Verify ordering, legal state transitions, replay handling and listener failures.

[Pattern guide](#3-fundamentals) · [Execution traces](#4-internal-mechanics) · [Implementation](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A checkout worker receives confirmation that payment P7 was captured. It records the change, updates a dashboard and attempts to send a receipt. The notification provider fails. The customer refreshes the page.

**Which operation should run again?** Start by identifying what has already happened. The capture is confirmed. Dashboard processing completed. Receipt delivery needs investigation. Repeating the entire checkout workflow could duplicate external effects. A retry should target the outstanding work and preserve its identity.

The six behavioral patterns answer different questions about this incident.

| Pattern | Decision | Example |
|---|---|---|
| Strategy | Which interchangeable algorithm should run? | Choose the email or SMS transport for one receipt |
| Template Method | Which steps remain fixed across variations? | Validate, format, then submit a notification |
| Chain of Responsibility | Which handler can stop or resolve the request? | Reject an invalid attempt before reaching a risk check |
| State | What is legal given the current lifecycle stage? | A captured payment cannot start another capture |
| Command | Which requested action needs an identity and a result? | Record a capture confirmation with a command ID |
| Observer | Who should react to an established fact? | Dashboard and receipt handlers react to PaymentCaptured |

These decisions can coexist. They do not require six class hierarchies. The code below uses a functional interface, an abstract class, a list of rules, an enum with behavior, an immutable command record and a subscriber list. Each choice follows the behavior it must express.

## 3. Fundamentals

### 3.1 Strategy — vary one decision through composition

A context delegates a defined operation to a selected strategy. A caller or configuration chooses the strategy. The context relies on its contract and can use a different implementation without changing the rest of the workflow.

Suppose an email provider accepts a message for later delivery, while an SMS provider returns a tracking ID. Both can implement a transport contract whose success means “accepted for processing.” Neither response establishes that the recipient read the message. An implementation that returns success after silently discarding a request breaks the shared contract.

A Java functional interface works well when the algorithm has one operation. Use a named class when the implementation has substantial configuration, needs lifecycle management or must expose several related operations. If the strategy closes over mutable state, its thread safety depends on that captured state.

**Selection and execution are separate.** Channel selection may depend on a verified preference and consent. Delivery uses the selected transport. Automatically switching from email to SMS after a timeout changes both the channel and the possible number of messages. Treat that as a separate policy decision.

### 3.2 Template Method — fix the sequence, expose selected steps

A base class implements a workflow and calls overridable operations for the steps that vary. A final template method can prevent subclasses from replacing the public sequence. A required step is abstract. An optional hook can have a default implementation.

```text
submit(receipt)                 fixed by the base class
    validate receipt
    render(receipt)             supplied by a subclass
    validate rendered output
    transport.send(message)     supplied by composition
```

The subclass controls formatting. The transport can vary independently. This avoids creating separate classes for every combination of receipt format and channel. A final public method fixes the call order, but it cannot ensure a subclass hook has no hidden effects. Specify that rendering is pure and test the observable behavior.

Avoid calling overridable hooks from a constructor. Java dispatch can reach a subclass method before subclass initialization has finished. When most steps need independent runtime selection, a coordinator with injected functions may be easier to change than a deep inheritance hierarchy.

### 3.3 Chain of Responsibility — make stopping rules explicit

A request passes through ordered handlers. Each handler either handles it or passes it onward. In a first-match router, the first matching handler supplies the answer. In a validation chain, a failure or review decision can stop the chain while an eligible request continues.

| Handler | Continue when | Stop when |
|---|---|---|
| Input validation | Amount is positive | Invalid amount |
| Account check | Account is enabled | Account blocked |
| Risk policy | Amount is within the automatic threshold | Manual review required |

What happens when nobody makes a terminal decision? That is part of the API. The example in §5.2 rejects an empty chain at construction and explicitly allows a request only after all configured rules pass. If rules are mandatory, the assembly code must ensure those specific rules are present. A nonempty list alone cannot prove completeness.

A decorator usually wraps a delegate and may add behavior before and after it. A chain emphasizes ordered decisions about whether processing should continue. Both can be implemented with delegation. The meaningful distinction is the responsibility of each layer and the meaning of stopping.

### 3.4 State — bind behavior to an object's history

In the State pattern, a context delegates behavior to an object representing its current lifecycle stage. The same request may produce a different result as that stage changes. A Java enum with constant-specific implementations is a compact option for a closed set of states.

Consider a payment whose authorization is already confirmed. Capture is a separate step. This chapter models a single full capture with no partial payments or refunds.

| Current state | Input | Next state | Meaning |
|---|---|---|---|
| AUTHORIZED | START | CAPTURING | A capture attempt is now outstanding |
| AUTHORIZED | CANCEL | CANCELLED | Cancel locally before starting capture |
| CAPTURING | CONFIRM | CAPTURED | Trusted evidence confirms capture |
| CAPTURING | DECLINE | DECLINED | Trusted evidence confirms failure |
| CAPTURING | TIMEOUT | UNKNOWN | The outcome could not be established |
| UNKNOWN | CONFIRM | CAPTURED | Reconciliation found a successful capture |
| UNKNOWN | DECLINE | DECLINED | Reconciliation found a definitive failure |

Every other pair is rejected without changing state. CAPTURED, CANCELLED and DECLINED are terminal for this model. Real cancellation can require an authorization reversal. Here CANCEL records only a local decision to abandon the unstarted capture. A refund would be a new business action with its own lifecycle.

Strategy and State both use delegation. The selection rule distinguishes them. For a receipt, the caller selects a delivery policy. For a payment, the history constrains which behavior is legal next. Exposing a public setter for arbitrary states would let callers bypass those rules.

### 3.5 Command — make a request an object

A command captures an intention and enough data to execute it later. The sender creates it, an invoker submits it and a handler interprets it against a receiver. A local command may implement Runnable. A command crossing a process boundary usually needs a serializable data contract, a version and a handler selected at the receiving end.

| Field | Purpose |
|---|---|
| Command ID | Recognize a retry of the same request |
| Payment ID | Select the affected business object |
| Action | Specify the requested transition |
| Expected version | Reject a stale decision made from an older snapshot |
| Authenticated caller context | Establish authority to perform the action in a real service |

A command can be rejected. An event records a fact that has already occurred. For example, RecordCaptureConfirmation asks the application to apply evidence. PaymentCaptured announces the accepted transition. One command can produce zero, one or several events depending on the business operation.

A command object alone supplies no durable queue, retry guarantee or undo operation. Reversing a local edit can sometimes restore an earlier value. Reversing a completed external payment typically requires a compensating action that can fail independently.

### 3.6 Observer — distribute a fact to interested listeners

A publisher announces an event to subscribed observers without hardcoding each consumer's work. Define the delivery model explicitly.

- **Execution** · Does publication call listeners synchronously or enqueue work?
- **Ordering** · Is registration order visible? Can observers execute concurrently?
- **Failure** · Does one exception stop delivery, or does the publisher record it and continue?
- **Membership** · What happens when a listener subscribes or unsubscribes during publication?
- **Recovery** · Can a missed event be replayed after a crash? Who owns delivery state?

The Java example uses typed listeners and CopyOnWriteArrayList. A traversal sees a snapshot of the listener array. Writes copy the backing array, so this fits frequent publication with relatively infrequent registration. Listener objects can still have mutable state. Snapshot iteration provides no automatic synchronization of their internal work.

Java's older Observable class and Observer interface are deprecated. The design pattern remains useful. A small typed interface lets the application state exactly what is delivered and how failures are reported.

## 4. Internal mechanics

### 4.1 Separate three identities

The following trace uses one payment, two accepted commands and one downstream notification. Each identifier answers a different question.

```text
Payment        P7                 Which business object changed?
Command        C2                 Have we processed this request?
Event          (P7, version 2)    Which committed transition occurred?
Delivery       (P7, 2, receipt)   Which observer still needs to finish?
```

The event key here assumes at most one captured event per payment version. If a transition emits multiple events, include an event type, sequence or independently assigned event ID. A receipt delivered through two intentional channels needs separate delivery identities when the workflow requires both.

### 4.2 Trace a timeout and recovery

```text
Caller          Payment handler           Provider or reconciler       Observers
  │                    │                            │                     │
  ├─ START v0 ────────►│ CAPTURING v1               │                     │
  │                    ├─ external request ────────►│                     │
  │                    │◄─ no confirmed reply ──────┤                     │
  ├─ TIMEOUT v1 ──────►│ UNKNOWN v2                 │                     │
  ├─ START v2 ────────►│ rejected, still UNKNOWN    │                     │
  │                    │◄─ verified capture ────────┤                     │
  ├─ CONFIRM v2 ──────►│ CAPTURED v3                │                     │
  │                    ├─ PaymentCaptured(P7,3) ──────────────────────────►│
  │                    │                            │          dashboard OK
  │                    │                            │          receipt failed
```

This conceptual sequence includes external work that the Java state machine does not perform. The provider call and lookup require an integration-specific protocol. A timeout is evidence of uncertainty. The next step is to determine what happened to the original attempt. A new START is illegal in UNKNOWN.

### 4.3 Replay before checking the version

Suppose C1 requested START at version 0. It succeeded and advanced the payment to version 1. A reply was lost, so C1 arrives again with its original expected version 0.

| Check order | Result |
|---|---|
| Compare expected version first | The retry is incorrectly reported as stale |
| Look up the command ID, compare the original payload, then check the version for new commands | The exact retry receives its original result |

Reusing C1 with a different action or expected version is a conflict. Returning the original result without comparing the payload would conceal a caller error. An exact retry can also arrive after the payment has advanced again. Its response describes the original operation. A separate query gives the current payment state.

### 4.4 Define what is atomic

Updating a payment, remembering a command and creating an event are three related writes. A single synchronized method can serialize cooperative callers using one in-memory object. It cannot survive process loss or coordinate separate replicas.

For a durable implementation, store the transition, command result and outbox event in one local database transaction. A separate relay publishes the event. A crash after publication and before marking the outbox row complete can cause redelivery. Each observer must handle replays according to its own effect. A transaction containing an outbox row cannot make a remote email provider part of that transaction.

### 4.5 Count work at the right layer

For h validation handlers, a request invokes at most h checks if each runs once. For s synchronous observers, publication attempts up to s callbacks, and wall time includes the sum of their durations. Enqueuing callbacks moves work to another execution context and introduces queueing, admission and shutdown decisions. It does not remove the work.

For a payment with c remembered commands, lookup can be expected O(1) with a well-distributed hash map and bounded-cost identifiers. Retained command history costs O(c). Expiring old keys changes the replay guarantee. Define the retention window before selecting an eviction policy.

## 5. Implementation

Save the complete Java blocks in one directory under their public class names. The two examples here run independently.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror ReceiptDelivery.java PaymentChecks.java
java ReceiptDelivery
java PaymentChecks
```

### 5.1 ReceiptDelivery.java — combine Strategy and Template Method

**Requirement.** Preserve the sequence of input validation, rendering, output validation and submission. Allow different receipt layouts and different transports. Return the transport's acceptance reference. A blank rendering must never reach the transport.

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ReceiptDelivery {
    public record Receipt(String paymentId, long amountMinor) {
        public Receipt {
            if (Objects.requireNonNull(paymentId).isBlank() || amountMinor <= 0) {
                throw new IllegalArgumentException("receipt");
            }
        }
    }

    @FunctionalInterface
    public interface Transport {
        String send(String message);
    }

    public abstract static class Delivery {
        private final Transport transport;

        protected Delivery(Transport transport) {
            this.transport = Objects.requireNonNull(transport);
        }

        protected abstract String render(Receipt receipt);

        public final String submit(Receipt receipt) {
            String message = Objects.requireNonNull(render(Objects.requireNonNull(receipt)));
            if (message.isBlank()) throw new IllegalArgumentException("empty message");
            String reference = Objects.requireNonNull(transport.send(message));
            if (reference.isBlank()) throw new IllegalStateException("missing reference");
            return reference;
        }
    }

    public static final class Compact extends Delivery {
        public Compact(Transport transport) { super(transport); }

        @Override protected String render(Receipt receipt) {
            return "Captured " + receipt.paymentId();
        }
    }

    public static final class Detailed extends Delivery {
        public Detailed(Transport transport) { super(transport); }

        @Override protected String render(Receipt receipt) {
            return "Captured " + receipt.paymentId() + " amount=" + receipt.amountMinor();
        }
    }

    public static void main(String[] args) {
        var sent = new ArrayList<String>();
        Transport email = text -> { sent.add("email " + text); return "E1"; };
        Transport sms = text -> { sent.add("sms " + text); return "S1"; };
        var receipt = new Receipt("P7", 2500);
        if (!new Compact(sms).submit(receipt).equals("S1")
                || !new Detailed(email).submit(receipt).equals("E1")
                || !sent.equals(List.of("sms Captured P7", "email Captured P7 amount=2500"))) {
            throw new AssertionError();
        }
        var invalid = new Delivery(sms) {
            @Override protected String render(Receipt ignored) { return " "; }
        };
        try {
            invalid.submit(receipt);
            throw new AssertionError("blank message submitted");
        } catch (IllegalArgumentException expected) {
            if (sent.size() != 2) throw new AssertionError("transport reached");
        }
        System.out.println("ReceiptDelivery OK");
    }
}
```

Expected output is `ReceiptDelivery OK`. Compact and Detailed override a single rendering step. Either can use either transport. Adding a third transport leaves the layout subclasses untouched. The recording transports are single-threaded test doubles.

A rendering failure happens before submission. A missing reference is discovered **after** send has run. The provider may already have accepted the message. The distinction matters when the caller chooses a recovery action. The example validates the returned reference but supplies no real provider lookup or inbox delivery guarantee.

### 5.2 PaymentChecks.java — make rule order observable

**Requirement.** Apply input, account and risk checks in that order. Fail fast on the first terminal decision. A blocked account must never reach the risk rule. Review is a separate outcome from rejection. This exercise operates before any external payment request.

```java
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

public class PaymentChecks {
    public record Request(long amountMinor, boolean enabled) {}
    public enum Decision { CONTINUE, INVALID, BLOCKED, REVIEW, ALLOW }

    @FunctionalInterface
    public interface Rule {
        Decision check(Request request);
    }

    public static final class Chain {
        private final List<Rule> rules;

        public Chain(List<Rule> rules) {
            this.rules = List.copyOf(rules);
            if (this.rules.isEmpty()) throw new IllegalArgumentException("empty chain");
        }

        public Decision evaluate(Request request) {
            Objects.requireNonNull(request);
            for (Rule rule : rules) {
                Decision decision = Objects.requireNonNull(rule.check(request));
                if (decision == Decision.ALLOW) {
                    throw new IllegalStateException("only the chain can allow");
                }
                if (decision != Decision.CONTINUE) return decision;
            }
            return Decision.ALLOW;
        }
    }

    public static void main(String[] args) {
        var riskCalls = new AtomicInteger();
        Rule positive = r -> r.amountMinor() > 0 ? Decision.CONTINUE : Decision.INVALID;
        Rule account = r -> r.enabled() ? Decision.CONTINUE : Decision.BLOCKED;
        Rule risk = r -> {
            riskCalls.incrementAndGet();
            return r.amountMinor() > 5000 ? Decision.REVIEW : Decision.CONTINUE;
        };
        var chain = new Chain(List.of(positive, account, risk));
        if (chain.evaluate(new Request(0, false)) != Decision.INVALID
                || chain.evaluate(new Request(6000, false)) != Decision.BLOCKED
                || chain.evaluate(new Request(5000, true)) != Decision.ALLOW
                || chain.evaluate(new Request(5001, true)) != Decision.REVIEW
                || riskCalls.get() != 2) throw new AssertionError();
        System.out.println("4 requests, 2 risk checks");
    }
}
```

Expected output is `4 requests, 2 risk checks`. The first request violates two conditions. The declared precedence returns INVALID. The second request would cross the review threshold if evaluated, but the account check stops it first. Only the chain grants ALLOW after all checks pass. A rule exception propagates to the caller instead of silently granting permission.

The chain snapshots the rule list. The rules themselves can still carry state. In a larger API, separate RuleResult and FinalDecision types could prevent a handler from returning ALLOW at compile time. A form that needs all validation messages would use an accumulating pipeline, with care around sensitive or expensive checks.

## 6. Alternatives and trade-offs

| Decision | Simpler choice | When the pattern pays for itself |
|---|---|---|
| Algorithm selection | A small switch for a closed set | Strategy supports independently configured algorithms with one stable contract |
| Workflow variation | One method with an injected function | Template Method protects a shared sequence across closely related subclasses |
| Validation | Guard clauses in one cohesive method | An ordered chain supports independently tested and selected rules |
| Lifecycle | A transition table or exhaustive switch | State localizes distinct behavior and legal operations for each stage |
| Delayed work | Direct call or Runnable | Command carries an identity, payload and execution result across a boundary |
| Side effects after a change | Directly call one required collaborator | Observer lets several independent consumers react to the same fact |

A direct call is valuable when success requires an immediate answer from a specific collaborator. Hiding that mandatory decision behind observer order creates a fragile workflow. If a receipt must follow a successful fraud check, place the check explicitly in the workflow. Do not depend on a fraud observer being registered before the receipt observer.

**Java 8 and 21.** Functional interfaces, enum-specific methods, synchronized methods and CopyOnWriteArrayList are available on Java 8. A Java 8 port needs immutable value classes in place of records, traditional switches, explicit types, older collection factories and defensive copies. The virtual-thread verification in §10.4 uses a Java 21 or later executor API. A fixed thread pool with explicit shutdown can exercise the same replay contract on Java 8. Verification here targets Java 25.

## 7. Production considerations

### 7.1 A durable version of the payment workflow

Assume a single authoritative datastore for the following local writes. Include the authenticated tenant in each key for a multi-tenant service.

| Record | Key and essential data | Rule |
|---|---|---|
| Payment | Payment ID, state, version, amount, currency and provider reference | Check expected version and current state before changing it |
| Command receipt | Payment ID and command ID, canonical request fields, stored result | Same request returns the original result. Conflicting reuse fails |
| Outbox entry | Event ID, aggregate version, event type and payload schema version | Write alongside the accepted transition |
| Delivery record | Event ID and consumer identity, status, attempt count and provider reference | Track recovery independently for each consumer |

Claim the command identity atomically. Check the payment version under appropriate locking or a conditional update and handle a zero-row update as a conflict. Persist the new state, replay result and event together. A competing transaction that loses an identity race must read the committed result or retry its transaction under the database's isolation rules. An application check followed by an unguarded insert leaves a race.

The external capture itself needs a separate protocol. Use a stable provider attempt key when supported. Never hold a local database lock across an unbounded remote call. A worker can fail after the provider acts but before local confirmation. Reconcile the original attempt using provider evidence. Confirm that a callback is authentic, belongs to the expected attempt and agrees on amount and currency before applying it.

### 7.2 Separate delivery failure from business failure

A receipt worker can crash after the provider accepts a message but before marking it complete. Marking completion first creates the opposite risk of losing a message. A delivery record alone cannot eliminate this external gap. Use supported downstream deduplication, lookup or an explicit policy for ambiguous delivery. Keep completed consumers out of targeted retries.

Use bounded retries for documented transient failures, backoff and a deadline. Route permanent errors to review with enough safe context to repair them. Preserve the original delivery identity. Define how long commands and events can be replayed and retain records accordingly.

### 7.3 Control concurrency and operations

- **Ordering.** Partition work by payment ID when order matters. Check versions on receipt because transport order alone cannot establish business validity. Detect gaps before applying later events.
- **Backpressure.** Bound pending callbacks and outbound concurrency. Offloading a slow observer to an executor needs an overload policy, shutdown behavior and a way to recover rejected work.
- **Security.** Enforce authorization independently of caller-supplied flags. Validate command schemas and allowed actions. Keep credentials, recipient addresses and raw provider payloads out of general logs.
- **Observability.** Separate command attempts, accepted transitions, replay hits, payload conflicts, unresolved payments, oldest outbox age and delivery failures by channel. Trace one protected correlation ID through the workflow without using arbitrary IDs as metric labels.
- **Deployment.** Roll out new event fields compatibly. Define how older consumers treat unknown schema versions. A new state or terminal action can affect stored history, reconciliation jobs and dashboards as well as the current handler.

## 8. Interview questions and answers

### 1. How do Strategy and State differ when both use interfaces?

I ask who selects the behavior. A caller can choose an eligible receipt transport based on configuration. A payment's history determines whether capture can start. The latter must protect transitions so the caller cannot simply choose the most convenient state.

### 2. When would you replace Template Method with composition?

When independent steps vary across several dimensions, subclass combinations can multiply. I would keep the sequence in a coordinator and inject the variable steps. A template remains useful when the order is stable and closely related subclasses each supply one narrow hook.

### 3. Can a lambda implement Strategy or Command?

Yes. The syntax does not determine the pattern. A function that selects a delivery route is a strategy. A captured request submitted for later execution can act as a command. For durable commands I prefer explicit data and a versioned handler so the request can be validated and replayed.

### 4. Is an Observer automatically asynchronous?

No. A publisher can invoke listeners directly on the calling thread. That makes the sequence easy to trace, but a slow listener delays the publisher. An asynchronous boundary changes timing, error propagation, ordering and resource ownership. It requires an explicit delivery contract.

### 5. Why distinguish a command from an event?

A command asks an owner to make a decision and may be rejected. An event reports a fact. Several consumers may react independently. If a listener must approve the action before it happens, I model that approval as part of the command workflow.

### 6. How does a validation chain differ from a list of observers?

A validation handler's decision determines whether later handlers may run. Observers react to a fact that is already established. In the example, an account block prevents a risk check, while a dashboard failure should not prevent a receipt attempt.

### 7. What happens if a subscriber removes itself during publication?

With the snapshot iterator used here, membership for the current pass is fixed when iteration begins. The removal affects subsequent passes. If the business requires immediate revocation, a snapshot of references alone is insufficient. Check the current permission before the protected effect.

### 8. Does synchronizing the command handler make it idempotent?

Synchronization serializes calls that share the same monitor. Idempotent replay additionally requires identifying the operation, comparing the payload and retaining the outcome. A process restart or another replica bypasses an in-memory history, so a durable service needs shared coordination.

### 9. Can a command be undone automatically?

Only if its effects have a defined inverse and the current state still permits it. An editor might restore a previous value. A captured payment may require a refund with an audit record, its own eligibility checks and independent failure handling. Replaying the old state transition backward would conceal the external effect.

### 10. How do you prove a behavioral design is working?

I assert the final result, the calls that occurred, the calls that must never occur and the state visible after failure. I replay the same command, reuse its ID with changed data, race callers, supply invalid transitions and force a listener failure. An output-only test can miss a duplicated side effect.

## 9. Production scenarios

### 1. Payment is captured but the receipt timed out. What do you retry?

Check the authoritative payment record and the original delivery reference. Leave the capture unchanged. If the receipt provider can establish acceptance, record that result. Otherwise follow the documented delivery retry policy using the same delivery key, or route an ambiguous result to review. Avoid replaying successful observers just to reach the failed one.

### 2. A callback confirms a payment after a timeout. Should the handler reject it as late?

Verify its source, attempt identity, amount and currency. UNKNOWN permits a verified confirmation. If a definitive result already exists, compare the evidence with the stored outcome. An exact duplicate can be acknowledged. Contradictory evidence needs reconciliation rather than a silent state overwrite.

### 3. A marketing observer makes checkout slow. How do you isolate it?

Measure per-listener time and determine whether marketing is required for checkout completion. If independent, publish a durable event and process it on a bounded worker pool. Define backlog alerts, cancellation and replay behavior. Check communication consent when executing the marketing action. A delayed callback may run after preferences change.

### 4. A new risk rule is expensive and sometimes unavailable. Where should it go?

Place cheap deterministic rejections before the remote rule when business precedence permits. Set a timeout and give unavailable risk evaluation a deliberate outcome such as manual review. Confirm the policy with its owner. Test that blocked accounts never call the external service and that an exception cannot accidentally fall through to ALLOW.

## 10. Solved problems

The following four files build on one another. Save them with the two earlier listings. The state machine receives simulated evidence. The command handler changes only local state. The event publisher delivers in memory, and the final harness verifies the boundaries between those responsibilities.

### 10.1 PaymentState.java — implement the lifecycle without a public state setter

**Problem.** Implement the seven transitions from §3.4. All other state and action pairs must fail. For START, TIMEOUT, CONFIRM the result should be CAPTURED. A second START from UNKNOWN must be rejected.

A direct solution uses a switch on the current state containing another switch on the action. This version places allowed operations on the enum constants. A shared default rejects every unlisted action, including all actions on terminal states.

```java
import java.util.Objects;

public class PaymentState {
    public enum Action { START, CANCEL, CONFIRM, DECLINE, TIMEOUT }

    public enum Stage {
        AUTHORIZED {
            @Override Stage apply(Action action) {
                return switch (action) {
                    case START -> CAPTURING;
                    case CANCEL -> CANCELLED;
                    default -> super.apply(action);
                };
            }
        },
        CAPTURING {
            @Override Stage apply(Action action) {
                return action == Action.TIMEOUT ? UNKNOWN : evidence(action);
            }
        },
        UNKNOWN {
            @Override Stage apply(Action action) { return evidence(action); }
        },
        CAPTURED, DECLINED, CANCELLED;

        Stage apply(Action action) {
            throw new IllegalStateException("illegal transition");
        }

        static Stage evidence(Action action) {
            return switch (action) {
                case CONFIRM -> CAPTURED;
                case DECLINE -> DECLINED;
                default -> throw new IllegalStateException("expected evidence");
            };
        }

        public final Stage next(Action action) {
            return apply(Objects.requireNonNull(action));
        }
    }

    public static void main(String[] args) {
        Stage stage = Stage.AUTHORIZED.next(Action.START).next(Action.TIMEOUT);
        if (stage != Stage.UNKNOWN || stage.next(Action.CONFIRM) != Stage.CAPTURED
                || stage.next(Action.DECLINE) != Stage.DECLINED) throw new AssertionError();
        try {
            stage.next(Action.START);
            throw new AssertionError("second capture allowed");
        } catch (IllegalStateException expected) {
            System.out.println("PaymentState OK");
        }
    }
}
```

**Walkthrough.** START creates an outstanding attempt. TIMEOUT leaves it unresolved. Both CAPTURING and UNKNOWN accept the same two definitive evidence actions, so that decision is shared. The enum constants hold no payment-specific mutable data. Each payment stores its own reference to the current constant. Calling next computes the transition without mutating the input stage.

Each transition takes constant time and space in this fixed model. A larger workflow with many orthogonal conditions may benefit from separate state machines or a data-driven transition table. Adding a state per combination of payment, fraud, shipment and delivery status can make the model unmanageable.

### 10.2 PaymentCommands.java — replay a command without repeating the transition

**Problem.** Start one payment in AUTHORIZED at version 0. Accept only commands for that payment and the expected version. Remember accepted commands, replay identical requests and reject conflicting reuse. Emit a captured fact only for the first successful transition to CAPTURED.

**Contract.** The stored receipt contains the original business result. The handling result separately carries a newly created event, if any. Replaying a command returns its receipt without a new event. Rejected commands are not remembered in this exercise. Invalid data, conflicting identity, stale versions and illegal transitions leave state unchanged under ordinary application errors.

```java
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;

public class PaymentCommands {
    public record Command(String id, String paymentId, long expectedVersion,
                          PaymentState.Action action) {
        public Command {
            if (Objects.requireNonNull(id).isBlank()
                    || Objects.requireNonNull(paymentId).isBlank() || expectedVersion < 0) {
                throw new IllegalArgumentException("command");
            }
            Objects.requireNonNull(action);
        }
    }

    public record Receipt(PaymentState.Stage stage, long version) {}
    public record Captured(String paymentId, long version) {}
    public record Handled(Receipt receipt, boolean replay, Optional<Captured> event) {}
    private record Entry(Command command, Receipt receipt) {}

    private final String paymentId;
    private final HashMap<String, Entry> history = new HashMap<>();
    private Receipt current = new Receipt(PaymentState.Stage.AUTHORIZED, 0);

    public PaymentCommands(String paymentId) {
        if (Objects.requireNonNull(paymentId).isBlank()) {
            throw new IllegalArgumentException("payment ID");
        }
        this.paymentId = paymentId;
    }

    public synchronized Receipt current() { return current; }

    public synchronized Handled handle(Command command) {
        if (!paymentId.equals(command.paymentId())) {
            throw new IllegalArgumentException("wrong payment");
        }
        Entry old = history.get(command.id());
        if (old != null) {
            if (!old.command().equals(command)) {
                throw new IllegalArgumentException("command ID conflict");
            }
            return new Handled(old.receipt(), true, Optional.empty());
        }
        if (command.expectedVersion() != current.version()) {
            throw new IllegalStateException("stale version");
        }
        var next = current.stage().next(command.action());
        var receipt = new Receipt(next, Math.incrementExact(current.version()));
        Optional<Captured> event = next == PaymentState.Stage.CAPTURED
                ? Optional.of(new Captured(paymentId, receipt.version())) : Optional.empty();
        history.put(command.id(), new Entry(command, receipt));
        current = receipt;
        return new Handled(receipt, false, event);
    }

    public static void main(String[] args) {
        var handler = new PaymentCommands("P7");
        var start = new Command("C1", "P7", 0, PaymentState.Action.START);
        var confirm = new Command("C2", "P7", 1, PaymentState.Action.CONFIRM);
        var first = handler.handle(start);
        var captured = handler.handle(confirm);
        var replay = handler.handle(start);
        if (!replay.replay() || !replay.receipt().equals(first.receipt())
                || replay.event().isPresent() || handler.handle(confirm).event().isPresent()
                || !captured.event().orElseThrow().equals(new Captured("P7", 2))
                || !handler.current().equals(captured.receipt())) throw new AssertionError();
        System.out.println("PaymentCommands OK");
    }
}
```

C1 advances to CAPTURING at version 1. C2 advances to CAPTURED at version 2 and returns the event. Replaying C1 returns the version-1 receipt while current remains at version 2. A handler that looked only at the current state could not reconstruct the original answer.

The synchronized method serializes access to one handler. No observer or remote call executes while this monitor is held. Expected lookup time is O(1) for bounded-cost keys with good dispersion. The history retains O(c) accepted commands. This specific acyclic lifecycle admits at most three accepted transitions per payment.

**Important gap.** The event is returned to the caller. A crash before publication can lose it. Replaying the command intentionally produces no fresh event, so replay alone cannot close this gap. Use the durable outbox design from §7 when delivery must survive a crash.

### 10.3 CaptureObservers.java — isolate a failed receipt listener

**Problem.** Run registered observers synchronously in registration order. If one throws a RuntimeException, record its name and continue to later listeners. Return the failures so the caller can target recovery. Reject duplicate names. Registration changes during a publication apply to later publications.

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class CaptureObservers {
    private record Subscription(String name, Consumer<PaymentCommands.Captured> action) {}
    public record Failure(String name, RuntimeException cause) {}

    private final CopyOnWriteArrayList<Subscription> listeners = new CopyOnWriteArrayList<>();

    public synchronized void subscribe(String name, Consumer<PaymentCommands.Captured> action) {
        if (Objects.requireNonNull(name).isBlank()
                || listeners.stream().anyMatch(s -> s.name().equals(name))) {
            throw new IllegalArgumentException("listener name");
        }
        listeners.add(new Subscription(name, Objects.requireNonNull(action)));
    }

    public synchronized void unsubscribe(String name) {
        listeners.removeIf(s -> s.name().equals(name));
    }

    public List<Failure> publish(PaymentCommands.Captured event) {
        Objects.requireNonNull(event);
        var failures = new ArrayList<Failure>();
        for (var listener : listeners) {
            try {
                listener.action().accept(event);
            } catch (RuntimeException ex) {
                failures.add(new Failure(listener.name(), ex));
            }
        }
        return List.copyOf(failures);
    }

    public static void main(String[] args) {
        var bus = new CaptureObservers();
        var trace = new ArrayList<String>();
        bus.subscribe("first", event -> {
            trace.add("first");
            bus.unsubscribe("last");
        });
        bus.subscribe("last", event -> trace.add("last"));
        var event = new PaymentCommands.Captured("P7", 2);
        bus.publish(event);
        bus.publish(event);
        if (!trace.equals(List.of("first", "last", "first"))) throw new AssertionError();
        System.out.println("CaptureObservers OK");
    }
}
```

The iterator for the first publication includes both subscriptions. Removing last during the first callback leaves that iterator unchanged. The second publication sees only first. This test deliberately republishes the event to show membership behavior. The publisher itself performs no deduplication.

Subscription changes are synchronized to make the name check and add one operation relative to other membership changes. Publication invokes callbacks without holding that lock. Concurrent publishers can invoke the same listener simultaneously. The recording list in this test assumes one publisher. A production listener must meet the chosen concurrency contract.

For s subscribers and f failed callbacks, traversal overhead is O(s) plus listener work. The result stores O(f) failure records. Registration and removal can cost O(s) each. The example catches runtime exceptions to isolate the callbacks. It allows serious JVM errors to propagate. Do not expose raw exceptions in external API responses.


### 10.4 WorkflowCheck.java — verify transitions, concurrent replays and targeted recovery

**Problem.** Demonstrate three independent properties.

1. Every combination of the six stages and five actions agrees with the requirements table, including the 23 forbidden pairs.
2. When 128 callers submit the same confirmation to one payment handler, exactly one receives a fresh event. Conflicting and stale commands leave the accepted result unchanged.
3. A receipt listener fails before sending. A later dashboard observer still runs. Retry only the failed delivery and leave the captured payment untouched.

The reference table below specifies the rules independently of the enum methods. The concurrency test releases virtual-thread tasks through a latch. The recovery test uses a simulated failure known to occur before submission, so the test can retry without ambiguity.

```java
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class WorkflowCheck {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void rejects(Class<? extends RuntimeException> expected, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (expected.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("expected " + expected.getSimpleName());
    }

    private static void transitions() {
        // Columns follow START, CANCEL, CONFIRM, DECLINE, TIMEOUT.
        // Rows follow AUTHORIZED, CAPTURING, UNKNOWN, CAPTURED, DECLINED, CANCELLED.
        String[][] table = {
            {"CAPTURING", "CANCELLED", null, null, null},
            {null, null, "CAPTURED", "DECLINED", "UNKNOWN"},
            {null, null, "CAPTURED", "DECLINED", null},
            {null, null, null, null, null},
            {null, null, null, null, null},
            {null, null, null, null, null}
        };
        int legal = 0, forbidden = 0;
        for (var stage : PaymentState.Stage.values()) {
            for (var action : PaymentState.Action.values()) {
                String expected = table[stage.ordinal()][action.ordinal()];
                if (expected == null) {
                    rejects(IllegalStateException.class, () -> stage.next(action));
                    forbidden++;
                } else {
                    check(stage.next(action).name().equals(expected), stage + "/" + action);
                    legal++;
                }
            }
        }
        check(legal == 7 && forbidden == 23, "transition coverage");
        System.out.println(legal + " legal, " + forbidden + " forbidden");
    }

    private static PaymentCommands.Captured race(PaymentCommands handler) throws Exception {
        handler.handle(new PaymentCommands.Command("C1", "P7", 0, PaymentState.Action.START));
        var confirm = new PaymentCommands.Command("C2", "P7", 1, PaymentState.Action.CONFIRM);
        var release = new CountDownLatch(1);
        var futures = new ArrayList<Future<PaymentCommands.Handled>>();
        PaymentCommands.Captured event = null;
        int replays = 0;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                for (int i = 0; i < 128; i++) {
                    futures.add(executor.submit(() -> {
                        release.await();
                        return handler.handle(confirm);
                    }));
                }
            } finally {
                release.countDown();
            }
            for (var future : futures) {
                var result = future.get();
                check(result.receipt().version() == 2
                        && result.receipt().stage() == PaymentState.Stage.CAPTURED, "receipt");
                if (result.replay()) {
                    replays++;
                    check(result.event().isEmpty(), "event on replay");
                } else {
                    check(event == null, "duplicate event");
                    event = result.event().orElseThrow();
                }
            }
        }
        check(replays == 127 && new PaymentCommands.Captured("P7", 2).equals(event), "race");
        var before = handler.current();
        rejects(IllegalArgumentException.class, () -> handler.handle(
                new PaymentCommands.Command("C2", "P7", 1, PaymentState.Action.DECLINE)));
        rejects(IllegalStateException.class, () -> handler.handle(
                new PaymentCommands.Command("C3", "P7", 0, PaymentState.Action.START)));
        rejects(IllegalArgumentException.class, () -> handler.handle(
                new PaymentCommands.Command("C4", "P8", 2, PaymentState.Action.START)));
        rejects(IllegalStateException.class, () -> handler.handle(
                new PaymentCommands.Command("C5", "P7", 2, PaymentState.Action.START)));
        check(before.equals(handler.current()), "rejection changed state");
        System.out.println("128 submissions, 1 new event, 127 replays");
        return event;
    }

    private static void recovery(PaymentCommands handler, PaymentCommands.Captured event) {
        var bus = new CaptureObservers();
        var dashboard = new AtomicInteger();
        var attempts = new AtomicInteger();
        var accepted = new ArrayList<String>();
        var delivery = new ReceiptDelivery.Compact(text -> {
            accepted.add(text);
            return "accepted-1";
        });
        Consumer<PaymentCommands.Captured> receipt = fact -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("before submission");
            }
            // The fixed amount stands in for a lookup of the original P7 snapshot.
            delivery.submit(new ReceiptDelivery.Receipt(fact.paymentId(), 2500));
        };
        bus.subscribe("receipt", receipt);
        bus.subscribe("dashboard", fact -> dashboard.incrementAndGet());
        rejects(IllegalArgumentException.class, () -> bus.subscribe("receipt", receipt));
        var failures = bus.publish(event);
        check(failures.size() == 1 && failures.get(0).name().equals("receipt"), "failures");
        check(accepted.isEmpty() && dashboard.get() == 1, "isolation");
        receipt.accept(event);
        check(attempts.get() == 2 && accepted.equals(List.of("Captured P7")), "recovery");
        check(dashboard.get() == 1 && handler.current().stage() == PaymentState.Stage.CAPTURED
                && handler.current().version() == 2, "repeated unrelated work");
        System.out.println("2 receipt attempts, 1 acceptance, 1 dashboard update");
    }

    public static void main(String[] args) throws Exception {
        transitions();
        var handler = new PaymentCommands("P7");
        var event = race(handler);
        recovery(handler, event);
    }
}
```

**Walkthrough.** Before the race, C1 has placed P7 in CAPTURING at version 1. The first accepted C2 stores version 2 and produces the event. Every later C2 sees the saved command before comparing versions. The event is published once. The receipt listener fails before the transport runs, yet the dashboard increments. Calling the receipt listener directly with the original event completes the missing work. No further payment command is necessary.

The ordinal-indexed table is tied to the declared enum order and belongs to the test only. Avoid persisting enum ordinals as a business protocol. The race uses O(t) futures for t submissions. The latch permits contention without guaranteeing simultaneous execution. The replay guarantee follows from the shared monitor and history lookup within that monitor. A passing test on one JVM supplies no evidence of coordination across separate application instances.

### Run all six programs

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror ReceiptDelivery.java PaymentChecks.java PaymentState.java PaymentCommands.java CaptureObservers.java WorkflowCheck.java
java ReceiptDelivery
java PaymentChecks
java PaymentState
java PaymentCommands
java CaptureObservers
java WorkflowCheck
```

Expected output

```text
ReceiptDelivery OK
4 requests, 2 risk checks
PaymentState OK
PaymentCommands OK
CaptureObservers OK
7 legal, 23 forbidden
128 submissions, 1 new event, 127 replays
2 receipt attempts, 1 acceptance, 1 dashboard update
```

## 11. Quick revision

| Pattern | Question to ask | Test that exposes a mistake |
|---|---|---|
| Strategy | Who chooses the algorithm? | Change the transport while keeping the layout |
| Template Method | Which steps must stay in order? | Blank output must stop before send |
| Chain of Responsibility | Who can stop processing? | Blocked account must never reach the risk call |
| State | Which actions are legal now? | START after a timeout |
| Command | What identifies a replay? | Same ID with a different action |
| Observer | How does one listener's failure affect the others? | First listener fails, second still runs |

**Opening question.** “Who owns the decision, which facts are already committed, and what work is safe to repeat?”

**Design defense.** “I put legality in the payment state, replay handling in the command handler and delivery recovery in the observer workflow. A receipt failure leaves a confirmed capture unchanged.”

**Guarantee boundary.** “The in-memory monitor covers one object. Durable processing requires a shared record of accepted commands and publication intent. Each external effect still needs its own recovery policy.”

## 12. References

- The Java SE 25 language specification covers [classes, overriding and enum constant bodies](https://docs.oracle.com/javase/specs/jls/se25/html/jls-8.html) and [functional interfaces](https://docs.oracle.com/javase/specs/jls/se25/html/jls-9.html).
- The Java 25 APIs describe [List.copyOf](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/List.html), [CopyOnWriteArrayList snapshot iteration](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html) and the deprecation of [Observable](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Observable.html).
- [Executor](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executor.html) describes task execution policies. [Executors](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html) documents the virtual-thread executor used in the harness.
- AWS Prescriptive Guidance explains the [transactional outbox pattern](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html) and the need to handle duplicate delivery.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · D02 — Creational and structural patterns](D02-creational-and-structural-patterns.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**D03 generated.** Next is **D04 — Application architecture** (P1). Use `NEXT` to generate D04 or `READ AND NEXT` to confirm D03 as read and generate D04.

**Verification.** The six listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features and ran successfully. WorkflowCheck ran in five fresh JVMs. The examples use in-memory state and simulated provider evidence and notifications. No external payment, durable broker or multi-replica service was exercised.
