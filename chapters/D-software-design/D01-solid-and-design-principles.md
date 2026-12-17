# D01 — SOLID and design principles

## 1. Metadata and learning objectives

**Volume D · Software design and low-level design · P0 · Java 25 LTS**

- **Background** · A02 covers object contracts. A06 introduces functional interfaces. The relevant design rules are developed here from first principles.
- **Environment** · JDK 25, UTF-8 source, standard library only. Five runnable Java listings share one directory. The payment examples use scripted providers with no network calls or credentials.
- **Goals** · Identify independent reasons for change, decide where an abstraction earns its cost, specify behavioral contracts, and verify a refactoring against both successful and failed operations.

[Principles](#3-fundamentals) · [Design mechanics](#4-internal-mechanics) · [Calculator and payment examples](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A provider adds a new payment status. A developer maps it to `false` because the checkout interface returns a boolean. Checkout treats false as a confirmed decline and invites another attempt. The first authorization may already have succeeded.

The Java code compiles, the dependency was injected, and the test double returns exactly what the interface permits. The design still loses a distinction the caller needs to make a safe decision.

A senior design interview often starts here. The interviewer wants to see how you connect a change request to a boundary, a behavioral promise and a test. SOLID gives you five questions for that discussion.

| Principle | Question to ask in a review | Example |
|---|---|---|
| Single responsibility (SRP) | Which independent decisions could force edits here? | Checkout policy and provider status translation |
| Open/closed (OCP) | Which recurring extension should leave the existing decision logic intact? | Register another binary calculation |
| Liskov substitution (LSP) | What can every caller safely assume about every implementation? | An unknown outcome must never be reported as confirmed approval |
| Interface segregation (ISP) | Which operations does this particular client require? | Checkout authorizes, while support looks up an attempt |
| Dependency inversion (DIP) | Who owns the vocabulary and contract at this boundary? | Checkout defines its outcomes and an adapter translates vendor replies |

The companion principles DRY, KISS and YAGNI help decide how far to go. The chapter uses two deliberately different decisions. A fixed calculator can remain a switch. Checkout needs an explicit uncertainty outcome even if the only provider today is a simulator.

## 3. Fundamentals

### 3.1 Single responsibility — follow the change requests

Responsibility concerns decisions that change for different reasons. Consider three requests against a checkout class.

1. Product changes the maximum amount eligible for automatic authorization.
2. An integration team updates the provider's reply codes.
3. Customer support changes the wording of a decline message.

If all three edit one method, testing a wording change may require setting up a provider response and triggering an authorization path. A useful split puts the amount rule in checkout policy, the code mapping in the provider adapter and the wording in a presentation component. Each can be tested with values from its own vocabulary.

A class may contain several methods that protect one invariant. A reservation can expose reserve, release and remaining capacity while keeping one coherent responsibility. Splitting every method into a separate service can scatter the very rule the design needs to protect.

### 3.2 Open/closed — name the expected extension

OCP asks you to design around a particular form of change. For a configurable calculator, new operations with the same two-long signature can be supplied as functions. The dispatcher only recognizes names and delegates. Adding multiplication changes the configuration and tests.

The boundary has limits. A square root needs one operand. A currency conversion needs rounding and currency information. A general expression evaluator needs parsing and precedence. Forcing all of these through a two-long interface makes invalid calls easy. Revisit the contract when the shape of the problem changes.

For a fixed set of business outcomes, an exhaustive switch is useful. Adding an outcome should make callers reconsider their behavior. Java's enum and sealed-type switches can expose missing cases at compilation when the consumers are recompiled without a catch-all branch.

### 3.3 Liskov substitution — protect observable behavior

Suppose a client is correct when using an abstraction. Replacing one implementation with another that claims to implement the same contract should preserve the properties on which that client relies.

| Contract dimension | What a substitute must preserve | Violation |
|---|---|---|
| Preconditions | Accept the inputs the contract promises to support | Silently require at least 100 units where the public minimum is 1 |
| Postconditions | Deliver the promised meaning of each result | Return approved when a request was only queued |
| Invariants | Preserve required properties of the object or result | Change the attempt ID during translation |
| Failure behavior | Respect the documented distinction between failure modes | Convert an ambiguous timeout into a confirmed decline |
| Effects across calls | Honor specified replay or mutation guarantees | Issue another external request when a documented read-only lookup is called |

The compiler checks signatures and certain type rules. It cannot infer the business meaning of “approved.” State the promises in writing and run the same behavioral tests against each implementation. A new provider can have a different success rate and still satisfy the contract. What matters is that identical evidence receives a compatible interpretation.

A provider with a higher minimum may still fit if eligibility is an explicit part of the contract and checked before invocation. A hidden implementation-specific exception for legal requests is a warning that the current abstraction overpromises.

### 3.4 Interface segregation — start with the caller

Imagine a PaymentProvider interface with authorize, refund, lookUp and exportSettlement. A checkout test double must implement four operations even though checkout calls only one. A provider that cannot export settlements may throw UnsupportedOperationException.

Draw a small client-to-operation matrix.

| Client | Authorize | Look up | Refund | Export |
|---|---|---|---|---|
| Checkout | Yes | | | |
| Reconciliation | | Yes | | |
| Support | | Yes | Yes | |
| Accounting | | | | Yes |

This suggests separate capabilities. A single concrete provider can implement several of them. A support workflow can receive both lookup and refund capabilities. The interface boundaries restrict what a caller depends on. Actual access control still belongs in the executing service.

A one-method interface is useful when it captures an independent role. Operations usually used together under one invariant may belong together. Splitting a transaction into unrelated begin, write and commit objects can make invalid call sequences harder to prevent.

### 3.5 Dependency inversion — distinguish construction from ownership

Dependency injection is a way to supply a collaborator. Dependency inversion concerns the direction of source dependencies. Consider these constructor signatures, shown as abbreviated design sketches.

```text
Checkout(VendorSdk client)
Checkout(Authorizer authorizer)
```

Both use constructor injection. The first still requires checkout to import the vendor type. The second gives checkout control over its vocabulary if Authorizer, Attempt and Outcome belong to the application and contain no vendor-specific data types.

A bootstrap method or configuration class creates the concrete SDK and adapter, then passes the adapter into checkout. This is called the composition root. It is a deliberate place where concrete choices are visible. A Spring container can perform the wiring, but the ownership of the contract remains a design decision.

### 3.6 DRY, KISS and YAGNI

| Principle | Practical reading | A common overcorrection |
|---|---|---|
| DRY — Don't Repeat Yourself | Give one business decision one authoritative definition | Merge unrelated policies because their current formulas match |
| KISS — Keep It Simple | Prefer the smallest design that makes correct behavior clear | Hide distinct failure states behind one boolean |
| YAGNI — You Aren't Gonna Need It | Defer speculative capabilities until a concrete requirement justifies them | Defer error handling for a failure the current integration can already produce |

Two services may both use a threshold of 500 today. If one controls free shipping and the other controls manual review, their owners can change them independently. A shared constant called DEFAULT_THRESHOLD creates accidental coupling. Conversely, if two screens need the same shipping eligibility rule, duplicating it invites conflicting answers after the next policy change.

### 3.7 Coupling and cohesion

**Cohesion** describes how strongly the contents of a module contribute to the same purpose. **Coupling** describes what another module must know or coordinate with to use it.

- **Type coupling** occurs when checkout imports vendor request or exception types.
- **Data coupling** grows when a function receives an entire mutable order graph to read one amount.
- **Temporal coupling** appears when correctness requires an undocumented sequence such as configure, connect, then authorize.
- **Semantic coupling** exists when two systems must interpret an outcome, currency unit or retry key identically.

Some coupling is essential. Checkout and its adapter must agree on what an approval means. Make that dependency explicit, stable and testable. To evaluate cohesion, check which changes repeatedly touch the same files and which tests must be set up for a small edit. These are diagnostic clues. File length and interface count alone cannot settle the question.

## 4. Internal mechanics

### 4.1 Refactor from observed behavior

A safe migration starts by characterizing the current program. Record its visible outputs, exception types and side effects for representative inputs. Mark behavior that is intentionally changing. Preserving an existing defect by accident can be as damaging as breaking a relied-upon behavior.

| Step | Calculator | Checkout |
|---|---|---|
| Capture current behavior | Addition, subtraction, bad operator, overflow | Known approvals and declines, call count, attempt ID |
| Identify the pressure | Teams need to supply more binary operations | Provider status codes change independently of checkout |
| Extract a boundary | LongBinaryOperator keyed by name | Application-owned Authorizer |
| Preserve existing behavior | Compare old and new arithmetic results | Preserve confirmed outcomes and eligibility rules |
| Make a deliberate change | Register checked multiplication | Represent ambiguous outcomes explicitly |
| Verify the change | Boundary-value comparison and extension tests | Shared provider contract and call-count checks |

The calculator is a behavior-preserving refactoring for existing operations. Introducing UNKNOWN changes the public outcome model. Treat that part of the payment migration as an API change with consumer tests and a rollout plan.

### 4.2 Compile-time dependencies and runtime calls

Conceptual source dependencies for the payment example

```text
application
    Checkout ─────► Authorizer ◄───── VendorAdapter     infrastructure
        │               │                  │
        └────────► Attempt, Outcome        └────► VendorClient

bootstrap constructs VendorClient, VendorAdapter and Checkout
```

Runtime sequence for an eligible request

```text
Caller      Checkout       Authorizer implementation       VendorClient
  │             │                     │                         │
  ├─ submit ───►│                     │                         │
  │             ├─ check limit        │                         │
  │             ├─ authorize ────────►│                         │
  │             │                     ├─ send same ID ─────────►│
  │             │                     │◄─ timeout ──────────────┤
  │             │◄─ UNKNOWN ─────────┤                         │
  │◄─ UNKNOWN ──┤                     │                         │
```

The runtime call travels from checkout to the adapter. The adapter's source depends on the application interface. Moving the interface into an infrastructure package and returning an SDK response through it would leak the dependency back into checkout.

### 4.3 Specify the failure contract before implementing it

Assume one tenant and currency, positive amounts in minor units and a nonblank attempt ID supplied by the caller. This is an authorization exercise. Approval does not establish capture or settlement.

| Evidence | Application outcome | Allowed immediate action |
|---|---|---|
| Amount exceeds local limit | REJECTED | Return a local policy result without contacting the provider |
| Provider confirms authorization | APPROVED | Continue to the next authorized workflow step |
| Provider explicitly declines | DECLINED | Treat this attempt as declined |
| Response lost or unrecognized | UNKNOWN | Record uncertainty and arrange reconciliation before a new attempt |

The adapter makes one provider call per eligible invocation. The example has no durable history across invocations. Repeating submit with the same ID can call the provider again. A real idempotency guarantee would need a request identity policy, storage and integration-specific behavior. Section 7 develops that distinction.

## 5. Implementation

Save each Java listing under its public class name in one directory. The two programs in this section run independently. The tests in §10 use their public types. No dependency injection container or build plugin is required.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Calculator.java Payments.java
java Calculator
java Payments
```

### 5.1 Calculator.java — compare a fixed switch with a configurable registry

**Requirement.** Support exact signed long addition and subtraction. Reject unknown symbols and fail on overflow. A second configuration also needs multiplication. Callers supply an operation name and two operands.

```java
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongBinaryOperator;

public class Calculator {
    private final Map<String, LongBinaryOperator> operations;

    public Calculator(Map<String, LongBinaryOperator> operations) {
        this.operations = Map.copyOf(operations);
    }

    public static long original(String symbol, long a, long b) {
        return switch (symbol) {
            case "+" -> Math.addExact(a, b);
            case "-" -> Math.subtractExact(a, b);
            default -> throw new IllegalArgumentException("unknown operation");
        };
    }

    public long evaluate(String symbol, long a, long b) {
        LongBinaryOperator operation = operations.get(symbol);
        if (operation == null) throw new IllegalArgumentException("unknown operation");
        return operation.applyAsLong(a, b);
    }

    public static void main(String[] args) {
        var rules = new HashMap<String, LongBinaryOperator>();
        rules.put("+", Math::addExact);
        rules.put("-", Math::subtractExact);
        var basic = new Calculator(rules);
        rules.put("*", Math::multiplyExact);
        var extended = new Calculator(rules);
        if (original("-", 9, 4) != 5 || basic.evaluate("+", 9, 4) != 13
                || extended.evaluate("*", 9, 4) != 36) throw new AssertionError();
        try {
            basic.evaluate("*", 9, 4);
            throw new AssertionError("configuration leaked");
        } catch (IllegalArgumentException expected) {
            System.out.println("Calculator OK");
        }
    }
}
```

Expected output is `Calculator OK`. The first calculator retains its original two operations because Map.copyOf snapshots the mappings. The second receives multiplication through wiring. A copied map does not make a mutable function thread-safe. These functions are stateless and have no such dependency.

**What actually improved?** If two products expose different sets of binary operations, the same dispatcher can serve both. If the product permanently supports two operators, the switch makes the complete behavior easier to inspect. The registry trades compiler visibility for configuration flexibility. Validate required operations and reject duplicate registrations before publishing a configuration if competing registrations are possible. A plain put replaces an earlier mapping.

### 5.2 Payments.java — isolate policy from provider translation

A typical legacy method might combine an eligibility check, SDK construction, response parsing and a catch-all fallback. The following fragment is intentionally incomplete and illustrates a defect.

```text
if amount exceeds limit, return false
try sending authorization with a newly created vendor client
return whether the response code equals "00"
on any exception, return false
```

The caller cannot distinguish a local rejection, a definite decline, a timeout or a programming error. A safer implementation names the evidence available. The fictional vendor defines 00 as confirmed approval and 05 as confirmed decline. Its client represents a lost reply with a checked TimeoutException. Unrecognized or missing replies remain unresolved.

```java
import java.util.Objects;
import java.util.concurrent.TimeoutException;

public class Payments {
    public record Attempt(String id, long amountMinor) {
        public Attempt {
            if (Objects.requireNonNull(id).isBlank() || amountMinor <= 0) {
                throw new IllegalArgumentException("invalid attempt");
            }
        }
    }

    public enum Outcome { REJECTED, APPROVED, DECLINED, UNKNOWN }

    @FunctionalInterface
    public interface Authorizer {
        Outcome authorize(Attempt attempt);
    }

    @FunctionalInterface
    public interface VendorClient {
        String send(String id, long amountMinor) throws TimeoutException;
    }

    public static final class VendorAdapter implements Authorizer {
        private final VendorClient client;

        public VendorAdapter(VendorClient client) {
            this.client = Objects.requireNonNull(client);
        }

        @Override
        public Outcome authorize(Attempt attempt) {
            try {
                String reply = client.send(attempt.id(), attempt.amountMinor());
                if ("00".equals(reply)) return Outcome.APPROVED;
                if ("05".equals(reply)) return Outcome.DECLINED;
                return Outcome.UNKNOWN;
            } catch (TimeoutException timeout) {
                return Outcome.UNKNOWN;
            }
        }
    }

    public static final class Checkout {
        private final long limitMinor;
        private final Authorizer authorizer;

        public Checkout(long limitMinor, Authorizer authorizer) {
            if (limitMinor <= 0) throw new IllegalArgumentException("limit");
            this.limitMinor = limitMinor;
            this.authorizer = Objects.requireNonNull(authorizer);
        }

        public Outcome submit(Attempt attempt) {
            if (attempt.amountMinor() > limitMinor) return Outcome.REJECTED;
            Outcome result = Objects.requireNonNull(authorizer.authorize(attempt));
            if (result == Outcome.REJECTED) {
                throw new IllegalStateException("local outcome returned by provider");
            }
            return result;
        }
    }

    public static void main(String[] args) {
        VendorClient scripted = (id, amount) -> switch (id) {
            case "ok" -> "00";
            case "no" -> "05";
            case "lost" -> throw new TimeoutException();
            default -> "unrecognized";
        };
        var checkout = new Checkout(5000, new VendorAdapter(scripted));
        if (checkout.submit(new Attempt("ok", 5000)) != Outcome.APPROVED
                || checkout.submit(new Attempt("no", 25)) != Outcome.DECLINED
                || checkout.submit(new Attempt("lost", 25)) != Outcome.UNKNOWN
                || checkout.submit(new Attempt("other", 25)) != Outcome.UNKNOWN
                || checkout.submit(new Attempt("ok", 5001)) != Outcome.REJECTED) {
            throw new AssertionError();
        }
        System.out.println("Payments OK");
    }
}
```

Expected output is `Payments OK`. The amount at the limit is eligible. A larger amount returns before the adapter is invoked. The adapter catches only the modeled timeout. Unexpected programming failures propagate for diagnosis. An exception escaping checkout is never evidence that the remote side did nothing.

**Design review.** Checkout owns the eligibility decision. The adapter owns provider-specific vocabulary. The constructor expresses required dependencies and main wires a simulation. A new provider can implement Authorizer without editing checkout. This is the extension point. Outcome is intentionally closed so consumers can reason about a small set of possibilities.

One weakness remains visible. Outcome includes a local-only value that an Authorizer can still return. Checkout guards that misuse at runtime. A larger public API could define separate provider and checkout result types and translate exhaustively between them. That makes the invalid provider result unrepresentable at the cost of another type and mapping step. The nested classes keep the example runnable in one file. Separate packages or modules can enforce dependency direction in a larger codebase.

## 6. Alternatives and trade-offs

| Decision | Choose the simpler option when | Introduce a boundary when |
|---|---|---|
| Switch or registry | Variants are fixed and all cases should be reviewed together | Different deployments supply different operations with the same contract |
| Concrete class or interface | A stable local computation has one clear implementation | A client needs a capability independent of provider details or external effects |
| Function or named interface | Inputs, output and meaning are obvious from a short expression | The role has domain guarantees such as uncertainty handling and side effects |
| Shared helper or separate rules | Two policies happen to share an expression today | Both callers must follow the same definition and change together |
| Composition or inheritance | A collaborator can be supplied and replaced independently | Use inheritance only when every subtype honors the parent's behavioral promises |
| Manual wiring or container | The object graph is small and construction is obvious | The application already manages lifecycles, configuration and many dependencies centrally |

**Java 8 comparison.** Functional interfaces, method references and checked arithmetic methods used here exist in Java 8. A Java 8 port can replace records with immutable classes, switch expressions with ordinary switch statements, var with explicit types, and Map.copyOf with an unmodifiable defensive copy plus explicit null validation. Define blank-string validation carefully when replacing String.isBlank. Java 21 supports the principal language features in the examples. Verification uses Java 25.

## 7. Production considerations

### 7.1 Make a retry contract explicit

A stable attempt ID is necessary for correlating a retry. It is insufficient on its own to prevent duplicate effects. For a service handling concurrent requests, one possible design uses a durable record keyed by tenant and attempt ID.

| Persisted field | Why it matters |
|---|---|
| Tenant and attempt ID | Scope uniqueness and lookup |
| Fingerprint of canonical business inputs | Detect reuse of a key with a different amount, currency or destination |
| State and version | Coordinate competing requests and prevent stale updates |
| Provider reference and correlation key | Reconcile an ambiguous result with the original attempt |
| Last update and next review time | Identify stalled work and schedule recovery |

Conceptual execution sequence for a production extension

```text
Request → atomically claim key and store request fingerprint → commit
        → send authorization with the provider's documented retry key
        → persist confirmed result or mark unresolved → return known state

Replayed key + different fingerprint → reject conflicting reuse
Replayed key + confirmed result      → return stored result
Replayed key + unfinished work       → report pending and coordinate recovery
```

Use a unique constraint or equivalent atomic claim so two application replicas cannot both win the initial reservation. A local database commit cannot atomically include an arbitrary external HTTP effect. A crash after the provider acts and before the local update can leave an unresolved record. Reconcile against the provider's supported lookup or replay mechanism. When that mechanism cannot establish the result, route to manual review. A local lease expiring alone is insufficient evidence that sending again is safe.

### 7.2 Operate the boundary

- **Failure handling.** Set deadlines. Define which documented failures permit retry, cap attempts and apply backoff. Preserve the original business identity when retrying the same action. Separate unresolved outcomes from confirmed declines in the user experience.
- **Concurrency and scale.** Keep request state local. Size outbound concurrency to downstream capacity, bound reconciliation queues and isolate slow providers. Stateless checkout instances can scale horizontally if coordination uses shared durable state.
- **Security.** Authorize each operation and scope lookups to the authenticated tenant. Keep credentials in managed configuration. Avoid raw payment details, unrestricted provider responses or high-cardinality identifiers in metrics.
- **Observability.** Track attempted calls, local rejections, confirmed results, unknown outcomes, oldest unresolved age and reconciliation outcomes. Compare changes in unknown rate against adapter releases and provider response categories.
- **Migration.** Replay sanitized recorded replies through old and new translators without invoking a real authorization twice. Inventory all consumers of the old boolean, migrate their outcome handling, then retire the old representation. Route unresolved legacy data through a documented review policy.

The executable code models translation and authorization policy only. Persistence, authentication, distributed coordination and provider-specific reconciliation require separate integration tests.

## 8. Interview questions and answers

### 1. How do you recognize a single-responsibility violation?

I look for independent changes that repeatedly collide in the same module. If a new provider code, a revised spending limit and a copy change all require editing checkout, I would identify the invariant behind each decision and separate them where that reduces coordination. A long method alone is weak evidence.

### 2. Does OCP mean you should never edit existing code?

No. I identify which variations are common enough to deserve an extension point. A calculator dispatcher can stay stable while the configuration supplies new operations. A change to the operation signature or error contract is a legitimate reason to revisit the dispatcher and its callers.

### 3. How can an implementation satisfy an interface and violate LSP?

It can strengthen a precondition, weaken a result guarantee or change effects that clients rely on. An Authorizer that maps every timeout to DECLINED has the correct method signature. It still breaks the promise that a decline represents an explicit provider decision.

### 4. Is every UnsupportedOperationException an LSP violation?

It depends on the advertised contract. An operation explicitly documented as optional can legally be unsupported. A client that needs it must establish the capability first. If a role promises refunds unconditionally, a provider that always throws for refunds is a poor substitute for that role.

### 5. Why use a domain interface when Java already has Function?

LongBinaryOperator is a good match for pure two-long arithmetic. Authorizer carries business meaning about effects, eligibility and uncertainty that a generic function signature does not communicate. A named interface also gives those promises a stable place for documentation and contract tests.

### 6. How does DIP differ from dependency injection?

Injection tells me how an object gets a collaborator. DIP tells me which layer defines the contract and which code imports the details. I can constructor-inject a concrete SDK and still expose the application to its vocabulary. A client-owned abstraction lets the integration layer implement the contract.

### 7. Should every service have an interface?

I would start with the client and identify a real boundary. An external integration, a clearly interchangeable policy or a module dependency worth enforcing can justify an interface. A local deterministic helper may be easiest to understand and test as a concrete class or static method.

### 8. How do you resolve DRY versus independent evolution?

Ask whether both expressions must change for the same business reason. Repeated implementation of the same shipping rule invites inconsistent behavior. Shipping and review thresholds may only be coincidentally equal. I would keep those policies separately named and test them with different values.

### 9. How do you keep a design simple while handling failures?

I preserve the minimum distinctions needed for the next decision. A timeout and a confirmed decline require different actions, so the outcome model must distinguish them. I can defer a configurable workflow engine until the number and variability of workflows justify one.

### 10. How do you demonstrate that a refactoring helped?

I compare the scope of a representative change before and after. Can I add a provider by supplying an adapter and running the existing contract suite? Can I test the amount rule without provider setup? I also count new obligations such as configuration validation, extra mappings and migration work. Less code in one method alone is inconclusive.

## 9. Production scenarios

### 1. A partner now returns PENDING. Can we reuse UNKNOWN?

First establish what PENDING promises. If it supplies a durable reference and a documented later resolution, callers may need an explicit pending state with a lookup schedule. If the only safe next action is already the same reconciliation workflow, retain the provider evidence and reuse that workflow. Never convert it to approval to preserve an old boolean API. Test delayed confirmation, duplicate callbacks and callback delivery before the response is processed.

### 2. Product wants configurable arithmetic formulas from users. Is the registry sufficient?

The existing registry selects a named operation for two typed operands. User expressions add syntax, precedence, input limits and evaluation rules. Define a small allowed grammar, bound expression depth and work, validate symbols and specify division and overflow policies. Keep existing binary functions where their contracts fit. Avoid executing arbitrary user-supplied code.

### 3. A new provider supports authorization but cannot look up an attempt. Should it launch?

Check the recovery requirement. If automatic recovery depends on a lookup capability, an authorization-only adapter cannot meet the full operational need by itself. Investigate a documented provider replay guarantee, a reconciliation feed or an approved manual review path. Keep the provider disabled for workflows that require a capability it cannot supply.

### 4. Two teams extracted a shared threshold and one team now blocks the other's release. What went wrong?

Trace ownership and change history. If the two decisions evolve independently, give each policy its own name, configuration key and boundary tests. Initially copy the old value into both keys to preserve behavior. Change one policy under a targeted rollout and verify the other is unaffected. Retain shared validation only if its constraints genuinely apply to both.

## 10. Solved problems

The following three programs are executable design exercises. Each one states a behavior that must survive a change, then shows how a test can detect a regression.

### 10.1 CalculatorCheck.java — characterize the existing contract

**Problem.** Confirm that replacing the switch preserves addition and subtraction results, overflow exceptions and unsupported-operator behavior. Then verify a new extension independently. A test that compares only ordinary positive inputs can pass even when an implementation wraps on overflow.

**Approach.** Capture a successful value or the exception type for each invocation. Cross seven representative signed long values with three original operation requests. The unsupported symbol is part of the old behavior. The new multiplication configuration is tested separately.

```java
import java.util.Map;
import java.util.function.LongSupplier;

public class CalculatorCheck {
    private record Observation(Long value, Class<? extends RuntimeException> failure) {}

    private static Observation observe(LongSupplier operation) {
        try {
            return new Observation(operation.getAsLong(), null);
        } catch (ArithmeticException | IllegalArgumentException ex) {
            return new Observation(null, ex.getClass());
        }
    }

    public static void main(String[] args) {
        var calculator = new Calculator(Map.of(
                "+", Math::addExact, "-", Math::subtractExact, "*", Math::multiplyExact));
        long[] values = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -1, 0, 1,
                         Long.MAX_VALUE - 1, Long.MAX_VALUE};
        int cases = 0;
        for (String op : new String[]{"+", "-", "?"}) {
            for (long a : values) {
                for (long b : values) {
                    Observation old = observe(() -> Calculator.original(op, a, b));
                    Observation now = observe(() -> calculator.evaluate(op, a, b));
                    if (!old.equals(now)) throw new AssertionError(op + " " + a + " " + b);
                    cases++;
                }
            }
        }
        if (calculator.evaluate("*", -7, 6) != -42
                || observe(() -> calculator.evaluate("*", Long.MAX_VALUE, 2)).failure()
                        != ArithmeticException.class) throw new AssertionError();
        System.out.println(cases + " calculator comparisons OK");
    }
}
```

For Long.MAX_VALUE + 1 the old implementation throws ArithmeticException. Substituting unchecked addition would produce Long.MIN_VALUE, a different observation. The grid contains 3 × 7 × 7 = 147 comparisons. This is bounded regression evidence. Since both implementations delegate to the same Math methods, it does not independently verify the JDK arithmetic implementation.

With s symbols and v test values, the harness performs Θ(sv²) comparisons and retains constant additional state per comparison. The extension changes behavior for `*` intentionally. Comparing that symbol against the old rejection would test the wrong contract.

### 10.2 ProviderContract.java — detect a behavioral substitution failure

**Problem.** A second vendor uses ACCEPT and DENY instead of 00 and 05. Demonstrate that both adapters respect the same outcomes and that a mistaken timeout mapping fails the shared suite. Also verify that a local rejection makes zero provider calls.

**Approach.** Supply each adapter with the same instrumented transport. For each scenario it checks the forwarded ID, amount and number of calls. The expected outcomes are independent of the adapter being tested. The intentionally faulty variant returns a false decline on a lost reply.

```java
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

public class ProviderContract {
    private static Payments.Authorizer partner(Payments.VendorClient client, boolean faulty) {
        return attempt -> {
            try {
                String reply = client.send(attempt.id(), attempt.amountMinor());
                if ("ACCEPT".equals(reply)) return Payments.Outcome.APPROVED;
                if ("DENY".equals(reply)) return Payments.Outcome.DECLINED;
                return Payments.Outcome.UNKNOWN;
            } catch (TimeoutException ex) {
                return faulty ? Payments.Outcome.DECLINED : Payments.Outcome.UNKNOWN;
            }
        };
    }

    private static void contract(Function<Payments.VendorClient, Payments.Authorizer> factory,
                                 String approved, String declined) {
        record Case(String name, String reply, long amount, Payments.Outcome expected) {}
        var cases = new Case[]{
            new Case("minimum", approved, 1, Payments.Outcome.APPROVED),
            new Case("limit", approved, 5000, Payments.Outcome.APPROVED),
            new Case("decline", declined, 100, Payments.Outcome.DECLINED),
            new Case("missing", null, 100, Payments.Outcome.UNKNOWN),
            new Case("future", "NEW", 100, Payments.Outcome.UNKNOWN),
            new Case("local", approved, 5001, Payments.Outcome.REJECTED),
            new Case("lost", null, 100, Payments.Outcome.UNKNOWN)
        };
        for (Case test : cases) {
            int[] calls = {0};
            Payments.VendorClient client = (id, amount) -> {
                calls[0]++;
                if (!test.name().equals(id) || test.amount() != amount) {
                    throw new AssertionError("request changed");
                }
                if (id.equals("lost")) throw new TimeoutException();
                return test.reply();
            };
            var checkout = new Payments.Checkout(5000, factory.apply(client));
            var actual = checkout.submit(new Payments.Attempt(test.name(), test.amount()));
            int expectedCalls = test.expected() == Payments.Outcome.REJECTED ? 0 : 1;
            if (calls[0] != expectedCalls) throw new AssertionError("call count");
            if (actual != test.expected()) throw new AssertionError(test.name());
        }
    }

    public static void main(String[] args) {
        contract(Payments.VendorAdapter::new, "00", "05");
        contract(client -> partner(client, false), "ACCEPT", "DENY");
        try {
            contract(client -> partner(client, true), "ACCEPT", "DENY");
            throw new AssertionError("fault escaped");
        } catch (AssertionError detected) {
            if (!"lost".equals(detected.getMessage())) throw detected;
        }
        System.out.println("Two adapters passed, faulty timeout mapping detected");
    }
}
```

**Walkthrough.** A 5001-unit request exits through the local policy, so the fake transport sees zero calls. The lost-reply case reaches the transport exactly once. Both conforming implementations report UNKNOWN. The faulty variant reports DECLINED. The outer test accepts only the deliberate failure labeled lost. A different regression still fails the run.

The shared suite verifies seven scenarios for each conforming adapter. It models synchronous, single-invocation behavior. It cannot prove that a remote provider deduplicates requests or that concurrent submissions are coordinated. Those need an integration contract and recovery tests with realistic persistence.

### 10.3 OrderRules.java — separate coincidentally equal policies

**Problem.** Free shipping starts at 500 minor units. Orders at or above 500 also require review. A later change moves the review threshold to 800 while shipping must stay unchanged. Model both decisions and prove that changing one leaves the other intact.

**Approach.** A shared threshold variable makes the second requirement impossible without a code change. Give each decision a named configuration value. Keep the shared amount validation in one place because both decisions operate on the same valid order subtotal. Two extra interfaces are unnecessary for two comparisons.

```java
public class OrderRules {
    public record Decision(boolean freeShipping, boolean needsReview) {}

    public record Policy(long shippingMinimum, long reviewMinimum) {
        public Policy {
            if (shippingMinimum < 0 || reviewMinimum < 0) {
                throw new IllegalArgumentException("negative threshold");
            }
        }

        public Decision decide(long subtotal) {
            if (subtotal < 0) throw new IllegalArgumentException("negative subtotal");
            return new Decision(subtotal >= shippingMinimum, subtotal >= reviewMinimum);
        }
    }

    public static void main(String[] args) {
        var before = new Policy(500, 500);
        var after = new Policy(500, 800);
        for (long subtotal = 0; subtotal <= 1000; subtotal++) {
            Decision old = before.decide(subtotal);
            Decision now = after.decide(subtotal);
            if (old.freeShipping() != now.freeShipping()
                    || old.needsReview() != (subtotal >= 500)
                    || now.needsReview() != (subtotal >= 800)) {
                throw new AssertionError("subtotal " + subtotal);
            }
        }
        if (!after.decide(499).equals(new Decision(false, false))
                || !after.decide(500).equals(new Decision(true, false))
                || !after.decide(799).equals(new Decision(true, false))
                || !after.decide(800).equals(new Decision(true, true))) {
            throw new AssertionError();
        }
        try {
            after.decide(-1);
            throw new AssertionError("negative subtotal accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("1001 subtotals checked, shipping unchanged");
        }
    }
}
```

At 500 the new policy grants free shipping without review. At 800 both decisions are true. Each decision takes constant time and space. The two values can now change independently. The single policy record still assumes one subtotal and one release boundary. If shipping later depends on destination while review depends on fraud history, extract separate policies with their own inputs and tests.

### Run all five programs

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror Calculator.java Payments.java CalculatorCheck.java ProviderContract.java OrderRules.java
java Calculator
java Payments
java CalculatorCheck
java ProviderContract
java OrderRules
```

Expected output

```text
Calculator OK
Payments OK
147 calculator comparisons OK
Two adapters passed, faulty timeout mapping detected
1001 subtotals checked, shipping unchanged
```

## 11. Quick revision

| Principle | Interview-ready explanation | Warning sign |
|---|---|---|
| SRP | Group decisions that change for the same reason | Changing a provider code forces a UI policy edit |
| OCP | Protect a specific stable decision from recurring extensions | Every new binary operation edits several dispatchers |
| LSP | Every implementation preserves the caller's relied-upon behavior | Timeout becomes confirmed decline |
| ISP | Expose the capabilities each client needs | Authorization-only provider has a dummy refund method |
| DIP | Application policy owns its contract | An SDK response crosses the application boundary |
| DRY | Keep one authoritative definition of a shared rule | Two implementations of the same eligibility policy drift |
| KISS | Keep essential distinctions visible with minimal machinery | A boolean hides three different failure decisions |
| YAGNI | Delay extensions without a concrete need | A plugin framework exists for two fixed operators |

**Opening question.** “Which change has actually happened, who owns that decision, and what must remain true for existing callers?”

**Design defense.** “I kept the local amount rule in checkout and moved provider translation behind an application-owned interface. I made uncertainty explicit because it changes whether a retry is safe.”

**Verification argument.** “I compared behavior before and after the calculator refactor, then exercised the same contract against two adapters. A deliberately wrong timeout mapping demonstrated that the suite catches the failure we care about.”

## 12. References

- Robert C. Martin discusses [the single responsibility principle](https://blog.cleancoder.com/uncle-bob/2014/05/08/SingleReponsibilityPrinciple.html) and [the open/closed principle](https://blog.cleancoder.com/uncle-bob/2014/05/12/TheOpenClosedPrinciple.html).
- Barbara Liskov and Jeannette Wing develop the behavioral foundation of substitution in [A Behavioral Notion of Subtyping](https://www.cs.cmu.edu/`wing/publications/LiskovWing94.pdf).
- Martin Fowler covers [dependency injection and service location](https://martinfowler.com/articles/injection.html) and [YAGNI](https://martinfowler.com/bliki/Yagni.html).
- The [Java SE 25 language specification on interfaces](https://docs.oracle.com/javase/specs/jls/se25/html/jls-9.html) covers functional interfaces. The Java 25 APIs document [Map.copyOf](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Map.html) and [checked arithmetic in Math](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Math.html).

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · C07 — Java Streams coding and SQL-style aggregation](../C-coding-patterns/C07-java-streams-coding-and-sql-style-aggregation.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**D01 generated.** Next is **D02 — Creational and structural patterns** (P0). Use `NEXT` to generate D02 or `READ AND NEXT` to confirm D01 as read and generate D02.

**Verification.** The five listings compiled with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features and ran successfully. The provider contract exercised scripted responses only. No live payment, persistent retry store or distributed concurrency test was involved.
