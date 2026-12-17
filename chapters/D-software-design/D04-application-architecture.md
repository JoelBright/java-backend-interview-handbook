# D04 — Application architecture

## 1. Metadata and learning objectives

**Volume D · Software design and low-level design · P1 · Java 25 LTS**

- **Background** · D01 covers dependency inversion. D02 introduces adapters. D03 separates requested actions from facts and delivery work. This chapter brings those ideas together in one booking application.
- **Environment** · JDK 25, standard library only, UTF-8 source and no preview features. The lab uses real Java packages, separate compilation steps, an in-memory adapter and the JDK dependency analyzer.
- **Goals** · Compare layered, hexagonal and clean architecture. Model an entity, value object, aggregate and bounded context. Trace a command through ports and adapters. Explain which guarantees come from the domain, the persistence contract and the deployment environment.

[Architecture guide](#3-fundamentals) · [Booking design](#4-internal-mechanics) · [Java lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Worked problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

Flight F7 has one seat left. Two customers submit different reservation requests at nearly the same time. Both application threads load a snapshot showing one free seat. Each subtracts one, sees zero remaining and saves its result. The database might finish with zero free seats while **two customers receive confirmations for one seat**.

A nonnegative final count looks correct. The business outcome is wrong. The missing guarantee is that a reservation becomes successful only if the decision was based on a still-current inventory version and its effects were committed together.

| Design question | Where the answer lives in this example |
|---|---|
| Can this flight satisfy a request for three seats? | Inventory aggregate |
| What happens when another request wins the race? | Reservation use case |
| How can two writers avoid accepting the same last seat? | Atomic persistence contract and its implementation |
| How does an HTTP request become a reservation command? | Inbound adapter |
| What should a notification service learn about a successful reservation? | A published event contract between bounded contexts |

Three architectural styles help us inspect different parts of the same design.

- **Layered architecture** separates presentation, application coordination, domain rules and data access.
- **Hexagonal architecture** identifies the conversations the application supports and the outside systems that participate in them.
- **Clean architecture** constrains the direction of source dependencies so business policy can remain independent of delivery and infrastructure details.

Domain-driven design (DDD) supplies a further question. What does the business mean by a flight, a reservation and a confirmation, and which rules must hold immediately? The answer can differ across teams even when their systems refer to the same flight number.

## 3. Fundamentals

### 3.1 Layered architecture — separate responsibilities

A common Java backend starts with a controller, a service and a repository. Those names explain little unless each layer has a defined decision to make.

| Layer | Responsibility | Example of misplaced logic |
|---|---|---|
| Presentation | Decode input, establish authenticated context and translate results | A controller calculates remaining capacity |
| Application | Coordinate one use case, transaction boundaries, retries and output | A service constructs vendor-specific SQL exceptions |
| Domain | Protect business invariants and express legal decisions | An inventory object parses HTTP headers |
| Infrastructure | Implement persistence, messaging and external integrations | A database mapper chooses the customer notification policy |

A strict layered design allows calls only to the next layer. A relaxed design may permit selected shortcuts, such as a read-only report querying a projection directly. State which rule applies. A query that reads an optimized projection can be reasonable. A write endpoint bypassing inventory validation to update a row directly changes the consistency model.

Layers are logical boundaries. Tiers are deployment boundaries. A four-layer program can run in one JVM. Splitting each layer into a network service adds latency and failure points without necessarily improving business ownership.

### 3.2 Hexagonal architecture — define the conversations

A **port** describes an interaction in application terms. An **adapter** connects a particular technology or caller to that interaction.

```text
Driving side                     Application                       Driven side

HTTP controller ───┐                                            ┌─ SQL adapter
                    ├─► ReserveSeats ─► BookingService ─► Store ─┤
Batch importer ────┘                        │                   └─ In-memory store
                                            ▼
                                        Inventory
```

The inbound port ReserveSeats is implemented by the application. The HTTP controller and batch importer invoke it. The outbound port Store is defined by the application and implemented by external adapters. Both ports use terms meaningful to the use case.

A port can be a Java interface, a callable API or a message protocol. Creating an interface for every helper does not establish a hexagonal design. A useful port describes a stable conversation that can be exercised independently of a specific adapter.

**A boundary test.** Can a test invoke the real reservation rules without starting an HTTP server, creating an ORM session or connecting to a broker? Can a different storage adapter implement the same conflict and replay semantics? The second question is harder. A replacement that merely compiles may silently weaken the guarantee.

### 3.3 Clean architecture — point source dependencies inward

Clean architecture describes policy at different levels. General business rules sit toward the center. Application-specific use cases coordinate those rules. Adapters translate representations. Frameworks and drivers provide the outer execution environment.

```text
Source dependencies in the lab. Each arrow means imports or references.

lab ─────────────► adapter ───────────► application ───────────► domain
 │                    │                                          ▲
 └────────────────────┴──────────────────────────────────────────┘
```

At runtime the application calls a store object. At compile time the concrete store imports the interface owned by the application. Dynamic dispatch allows the runtime call to travel outward while the source dependency still points inward.

An interface named InventoryRepository in the application package can still leak infrastructure if its methods accept a JDBC Connection, return an ORM-specific page or require callers to catch a vendor exception. Inspect public types, exception contracts, annotations, configuration and generated classes alongside package names.

**Terminology trap.** Clean architecture uses the word entity for central business rules. A DDD entity specifically has continuity of identity. A persistence entity is a mapped storage representation. One Java type can sometimes serve multiple roles. The three terms answer different questions.

### 3.4 DDD — distinguish identity, values and consistency

| Concept | Meaning | Booking example |
|---|---|---|
| Ubiquitous language | Shared vocabulary within a model | A confirmation consumes inventory. A search result only advertises availability |
| Entity | Has an identity that persists through changes | F7's inventory before and after a booking |
| Value object | Defined by its values and validity rules | A positive seat quantity |
| Aggregate | A consistency boundary whose root protects invariants | One departure's remaining inventory and its permitted changes |
| Aggregate root | Entry point for changes to the aggregate | Inventory decides whether the requested quantity fits |
| Repository | Collection-like access to aggregate state | Load inventory by departure identity |
| Domain service | A domain rule that has no natural home in one entity or value | A transfer eligibility rule comparing two departure schedules |
| Application service | Coordinates a business operation | Load, decide, conditionally commit and handle conflicts |
| Bounded context | Boundary within which terms and rules have a specific meaning | Inventory, Search and Notifications each model a departure differently |

A value object can reject zero seats at construction. The inventory must still decide whether a valid positive quantity fits this flight. The application decides what to do if the stored version changed. These validations occur at different levels because they require different information.

The lab represents an entity as immutable snapshots. Two snapshots with the same flight ID refer to the same business entity even if their fields differ. Java record equality compares all components, so comparing entire records answers “are these snapshots equal?” Use the flight ID when asking whether they represent the same inventory.

### 3.5 Find an aggregate by writing down the invariant

Start with a concrete rule. Within one departure, successful reservations must consume no more seats than the initial capacity. Assume no cancellations or capacity changes during this exercise.

```text
initial capacity = remaining seats + sum of confirmed seat quantities
remaining seats ≥ 0
```

A flight schedule, aircraft maintenance record, customer profile and notification history may all be related to a booking. None needs to be locked merely to decrement the inventory in this model. Keep references to external concepts by stable identity and load only the information needed for a decision.

A smaller aggregate can reduce contention. Splitting a single inventory into several independently updated counters can also permit overselling unless the counters have disjoint capacity allocations or another coordination mechanism. Define the invariant before choosing a partitioning scheme.

**Changed requirement.** If the caller selects seat 12A, a count alone is insufficient. The system must also prevent two confirmed claims on that specific seat for the same departure. A unique seat claim or equivalent conditional write is required. The count-only aggregate is appropriate for the stated capacity problem.

### 3.6 Bounded contexts — map meaning across a boundary

| Context | Meaning of flight F7 | Consistency requirement |
|---|---|---|
| Search | Advertised departure with a recent availability estimate | Some staleness may be acceptable |
| Inventory | A specific departure with authoritative reservable capacity | Prevent overselling at commit |
| Reservations | A customer's recorded booking and lifecycle | Preserve confirmation identity and history |
| Notifications | Information needed to compose a receipt | Delivery may lag behind confirmation |

Here F7 abbreviates a unique departure instance. A real recurring flight number needs a stable departure identifier that distinguishes dates and routes. A shared identifier lets contexts communicate without sharing one mutable Flight class.

A translation layer can protect the local vocabulary from a legacy system. If a vendor status of ACCEPTED means “queued for evaluation,” translating it directly to Confirmed would grant seats before the vendor finishes. Translate it to a pending state and require later evidence. DDD calls such a protective translation boundary an anti-corruption layer.

A bounded context can be a module in a monolith. A separate deployable service becomes attractive when ownership, release cadence, operational isolation or scaling justify the distributed coordination it introduces.

## 4. Internal mechanics

### 4.1 Requirements and assumptions

The example provides one use case, reserving an entire positive seat quantity on an existing departure. A request either succeeds in full or leaves capacity unchanged.

- Each command carries a flight ID, a request ID and a positive quantity. Request identity is scoped to the flight in this single-tenant lab.
- An exact replay returns the original result, including the original remaining count. A new availability query reads the current inventory.
- Reusing a request ID with a different quantity is a conflict. The lab remembers successful and insufficient-capacity decisions. A missing flight is an input error.
- Every accepted reservation advances inventory version once. Insufficient capacity leaves the version unchanged. Only accepted reservations create confirmation events.
- On a stale write, reload and recompute within a bounded attempt budget. Exhausting the budget is a technical failure, distinct from insufficient capacity.
- The exercise excludes authentication, payment, expiring holds, seat assignment and cancellation. Its in-memory commit is local to one store object.

### 4.2 Proposed HTTP boundary

The following contract illustrates an inbound adapter. The Java lab invokes the same use case directly without starting a server.

```http
POST /departures/F7/reservations HTTP/1.1
Content-Type: application/json
Idempotency-Key: R17

{"seats":2}
```

An accepted response for an inventory starting at five seats could contain the following representation.

```json
{"flight":"F7","requestId":"R17","status":"CONFIRMED","remaining":3,"version":1}
```

| Condition | Example adapter response |
|---|---|
| New confirmed reservation | 201 with the confirmation representation |
| Exact replay | Return the saved business result and follow the documented replay status policy |
| Malformed quantity or missing request ID | 400 with a field-level reason |
| Unknown departure | 404 |
| Insufficient seats | 409 with a capacity-specific reason |
| Request key reused with different input | 409 with an identity-conflict reason |
| Repeated contention exhausts attempts | 503 with a retry policy that preserves the original key |

Authenticate the caller, authorize access to the departure and scope replay lookup before returning any saved result. In a multi-tenant service, include the relevant tenant and principal or ownership scope in the key and compare all material command fields. The request ID is a correlation and replay mechanism. Possession of it confers no access rights.

### 4.3 Persistence boundary and data model

The application needs an atomic operation stronger than separate saveInventory, saveReceipt and publish calls. Its Store port offers load and commit. The commit takes the exact snapshot used for the decision, the request and the proposed result. It resolves replay, checks concurrency and records the decision.

| Logical record | Example key | Other data |
|---|---|---|
| Inventory | departure_id | remaining, version |
| Request receipt | departure_id + request_id | quantity, result status, remaining at decision, result version |
| Outbox entry | departure_id + request_id + event type | event ID, quantity, aggregate version, schema version and publication status |

The aggregate controls seat arithmetic. The commit contract protects the relationship between the stored inventory, its request receipt and its event. These are different responsibilities. Loading a complete history of all customers into the inventory object would add work unrelated to the capacity decision.

### 4.4 Sequence and failure windows

```text
Inbound adapter       BookingService         Inventory             Store
      │                     │                    │                    │
      ├─ reserve(R17,2) ───►│                    │                    │
      │                     ├─ load(F7) ─────────────────────────────►│
      │                     │◄─ remaining=5, version=0 ───────────────┤
      │                     ├─ reserve(2) ──────►│                    │
      │                     │◄─ proposed 3,v1 ───┤                    │
      │                     ├─ commit(snapshot, request, decision) ───►│
      │                     │                    │   resolve replay   │
      │                     │                    │   check version    │
      │                     │                    │   save atomically  │
      │                     │◄─ recorded result ───────────────────────┤
      │◄─ confirmation ─────┤                    │                    │
```

A decision is provisional until commit succeeds. The domain method performs no external work so that retrying it cannot send duplicate messages. If the response is lost after commit, the caller can resubmit the same key. The store checks recorded identity before stale-version handling. It returns the original receipt even if the newly computed proposal differs.

### 4.5 Trace the last-seat race

| Step | Request A | Request B | Stored snapshot |
|---|---|---|---|
| 1 | Load one seat at v0 | Load one seat at v0 | 1, v0 |
| 2 | Propose confirmation | Propose confirmation | 1, v0 |
| 3 | Commit wins | Waiting | 0, v1 |
| 4 | Receive confirmation | Commit sees stale v0 | 0, v1 |
| 5 | Finished | Reload v1 and record insufficient capacity | 0, v1 |

The losing writer must rerun the decision with the latest state. Blindly replacing the expected version on an old proposal would authorize a decision made against outdated capacity. When A and B are retries of the same request, the second caller receives the first receipt instead. These two cases need different tests.

## 5. Implementation

Create the following directory tree in an empty lab directory. The package name at the start of each listing determines its location. Use a terminal in the directory containing src.

```text
src/
  domain/Inventory.java
  application/ReserveSeats.java
  application/BookingService.java
  adapter/MemoryStore.java
  lab/Demo.java
  lab/BookingCheck.java
```

The first five files form the application and minimal demo. The sixth file in §10 contains the executable verification exercises. The lab uses dependency injection by constructor. No framework is needed to select the adapter.

### 5.1 domain/Inventory.java — the smallest useful business decision

```java
package domain;

import java.util.Objects;

public record Inventory(String flight, int remaining, long version) {
    public Inventory {
        if (Objects.requireNonNull(flight).isBlank() || remaining < 0 || version < 0) {
            throw new IllegalArgumentException("invalid inventory");
        }
    }

    public record Seats(int count) {
        public Seats {
            if (count <= 0) throw new IllegalArgumentException("positive quantity required");
        }
    }

    public enum Status { CONFIRMED, INSUFFICIENT }

    public record Decision(Status status, Inventory after) {}

    public Decision reserve(Seats seats) {
        if (seats.count() > remaining) {
            return new Decision(Status.INSUFFICIENT, this);
        }
        return new Decision(Status.CONFIRMED,
                new Inventory(flight, remaining - seats.count(), Math.incrementExact(version)));
    }
}
```

For an inventory of five seats, reserve(new Seats(2)) produces a new snapshot of three seats. The original still holds five. The subtraction is safe because the quantity is positive and no greater than remaining. Version overflow raises an exception before any store mutation. The record is a snapshot of the aggregate root and Seats is a value object.

### 5.2 application/ReserveSeats.java — inbound and outbound contracts

```java
package application;

import domain.Inventory;
import java.util.Objects;
import java.util.Optional;

public interface ReserveSeats {
    record Request(String flight, String requestId, Inventory.Seats seats) {
        public Request {
            if (Objects.requireNonNull(flight).isBlank()
                    || Objects.requireNonNull(requestId).isBlank()) {
                throw new IllegalArgumentException("missing identity");
            }
            Objects.requireNonNull(seats);
        }
    }

    record Result(String flight, String requestId, Inventory.Status status,
                  int remaining, long version) {}

    Result reserve(Request request);

    interface Store {
        Inventory load(String flight);

        // Present means committed or replayed. Empty means stale, reload and retry.
        Optional<Result> commit(Inventory before, Request request, Inventory.Decision decision);
    }

    final class KeyConflict extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    final class Contention extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
```

ReserveSeats is the inbound API. Store is the outbound API nested here for brevity. In a larger module, separate source files can make ownership and visibility easier to inspect. The contract reserves Optional.empty() exclusively for a stale snapshot. A missing departure raises NoSuchElementException in the lab adapter. Neither outcome is a capacity refusal.

### 5.3 application/BookingService.java — coordinate one use case

```java
package application;

import java.util.Objects;

public final class BookingService implements ReserveSeats {
    private final Store store;
    private final int maxAttempts;

    public BookingService(Store store, int maxAttempts) {
        this.store = Objects.requireNonNull(store);
        if (maxAttempts < 1) throw new IllegalArgumentException("attempt budget");
        this.maxAttempts = maxAttempts;
    }

    @Override public Result reserve(Request request) {
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            var before = store.load(request.flight());
            var decision = before.reserve(request.seats());
            var recorded = store.commit(before, request, decision);
            if (recorded.isPresent()) return recorded.orElseThrow();
        }
        throw new Contention();
    }
}
```

Every attempt starts with a new load. A duplicate request may still incur a read and a pure calculation. The authoritative identity check happens inside commit. This example assumes the departure remains available throughout the replay window. A system that archives inventories sooner needs a receipt lookup that can serve authorized replays independently of active inventory.

For a budget of b attempts, one invocation performs at most b loads and b commits. The application keeps O(1) snapshots live per attempt. Actual database latency, queueing and contention dominate the arithmetic. The loop retries only a definite stale result. It never interprets a connection timeout as a definite rollback.

### 5.4 adapter/MemoryStore.java — an executable persistence contract

This adapter supports multiple departures. All access to mutable state uses one monitor. It demonstrates coordinated updates for callers sharing this object. The same lock serializes unrelated flights, which is a deliberate simplification.

```java
package adapter;

import application.ReserveSeats;
import application.ReserveSeats.Request;
import application.ReserveSeats.Result;
import domain.Inventory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

public final class MemoryStore implements ReserveSeats.Store {
    private record Key(String flight, String requestId) {}
    private record Saved(Request request, Result result) {}
    public record Confirmed(String flight, String requestId, int seats, long version) {}

    private final HashMap<String, Inventory> inventory = new HashMap<>();
    private final HashMap<Key, Saved> receipts = new HashMap<>();
    private final ArrayList<Confirmed> events = new ArrayList<>();

    public MemoryStore(Inventory... initial) {
        for (var item : initial) {
            if (inventory.putIfAbsent(item.flight(), item) != null) {
                throw new IllegalArgumentException("duplicate departure");
            }
        }
    }

    @Override public synchronized Inventory load(String flight) {
        var item = inventory.get(flight);
        if (item == null) throw new NoSuchElementException("departure");
        return item;
    }

    @Override public synchronized Optional<Result> commit(
            Inventory before, Request request, Inventory.Decision decision) {
        var key = new Key(request.flight(), request.requestId());
        var saved = receipts.get(key);
        if (saved != null) {
            if (!saved.request().equals(request)) throw new ReserveSeats.KeyConflict();
            return Optional.of(saved.result());
        }
        if (!before.flight().equals(request.flight())) {
            throw new IllegalArgumentException("wrong departure");
        }
        if (!load(request.flight()).equals(before)) return Optional.empty();
        if (!before.reserve(request.seats()).equals(decision)) {
            throw new IllegalArgumentException("inconsistent decision");
        }

        var after = decision.after();
        var result = new Result(after.flight(), request.requestId(), decision.status(),
                                after.remaining(), after.version());
        if (decision.status() == Inventory.Status.CONFIRMED) {
            inventory.put(after.flight(), after);
            events.add(new Confirmed(after.flight(), request.requestId(),
                                     request.seats().count(), after.version()));
        }
        receipts.put(key, new Saved(request, result));
        return Optional.of(result);
    }

    public synchronized List<Confirmed> events() { return List.copyOf(events); }
}
```

The snapshot equality check includes departure, quantity remaining and version. The adapter defensively checks a proposed decision by invoking the same pure domain rule. There is only one definition of the seat arithmetic. A different design could prevent arbitrary decision construction through a narrower API.

Under ordinary execution, no other synchronized operation can see a partially updated store. This monitor offers no rollback after process failure or VM errors. The event list is an in-memory record of publication intent. It has no relay or durable delivery mechanism. Expected lookup is constant time for well-distributed bounded-length keys. Storage grows with the number of flights, retained requests and recorded events. Taking an event snapshot costs O(e) for e events.

### 5.5 lab/Demo.java — wire the objects at the edge

```java
package lab;

import adapter.MemoryStore;
import application.BookingService;
import application.ReserveSeats;
import domain.Inventory;

public class Demo {
    public static void main(String[] args) {
        var store = new MemoryStore(new Inventory("F7", 5, 0));
        ReserveSeats booking = new BookingService(store, 3);
        var request = new ReserveSeats.Request("F7", "R17", new Inventory.Seats(2));
        var first = booking.reserve(request);
        var again = booking.reserve(request);
        if (!first.equals(again) || store.events().size() != 1) throw new AssertionError();
        System.out.println(first);
        System.out.println("Replay matched, one confirmation");
    }
}
```

The composition root imports concrete classes to assemble the application. The variable used by the caller has the inbound port type. This is the same operation a controller or batch adapter could invoke after translating input.

Compile in dependency order from a fresh output directory. The project has no third-party dependencies. In PowerShell, use `New-Item -ItemType Directory -Path out` to create the directory before the following commands.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d out src/domain/Inventory.java
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -cp out -d out src/application/ReserveSeats.java src/application/BookingService.java
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -cp out -d out src/adapter/MemoryStore.java
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -cp out -d out src/lab/Demo.java
java -cp out lab.Demo
jdeps -verbose:package -filter:none out
```

Expected application output

```text
Result[flight=F7, requestId=R17, status=CONFIRMED, remaining=3, version=1]
Replay matched, one confirmation
```

Inspect the package dependencies listed by jdeps. The domain should have no references to application, adapter or lab. The application may use domain but must have no reference to adapter or lab. The adapter references application and domain. The lab knows all three. Compiling inward packages before outer ones in a clean directory catches direct dependencies in the wrong direction. A single classpath does not permanently enforce these boundaries. Repeat the check in CI or use separate build modules with restricted dependencies.

## 6. Alternatives and trade-offs

| Design | Strength | Cost or risk | Good fit |
|---|---|---|---|
| Layered transaction script | Direct path from endpoint to database | Business rules can spread across scripts | Small administrative operations with simple rules |
| Layered application with domain objects | Centralizes business decisions | Mapping and persistence choices still need care | Several workflows share invariants |
| Hexagonal application | Different drivers and storage adapters can exercise the same use case | More interfaces and contract tests | HTTP, batch and external integrations vary independently |
| Clean dependency direction | Inner policy can compile independently of infrastructure | Boundary types and translation can multiply | Long-lived policy with changing delivery mechanisms |
| Modular monolith | Local calls and transactions with explicit ownership | Boundaries can erode through direct imports and table access | Teams that benefit from one deployment and coherent transactions |
| Independently deployed services | Independent releases and targeted scaling | Network failures, versioned contracts and distributed recovery | Well-understood boundaries with a measurable need for autonomy |

These choices operate on different axes. A modular monolith can use layers internally, expose ports to outside systems and enforce inward dependencies. A microservice can still have tightly coupled internals. Compare designs against the same change request, consistency requirement and failure budget.

**When a port is too weak.** A generic CRUD repository with findById and save can obscure the atomicity required by the booking operation. A purpose-specific commit operation states exactly what another adapter must preserve. Conversely, a pure lookup does not need a full command or event framework.

**Java and Spring.** The lab uses records, immutable collection snapshots and virtual threads supported on Java 21 and 25. A Java 8 port would need explicit immutable classes with value equality, older collection factories, explicit types and a conventional executor with shutdown. In a Spring application configuration can wire these objects as beans. A transactional adapter can own the database commit. If the use case itself owns a larger transaction, define how stale attempts roll back and acquire fresh state before retrying. A port interface alone creates no transaction.

## 7. Production considerations

### 7.1 Translate the store contract into a database transaction

One relational approach is to run each commit attempt in a short transaction under a documented isolation policy.

1. Claim or resolve the scoped request identity using a unique key. Compare the canonical request with an existing receipt. If another writer is still committing, wait or retry according to the database's conflict semantics.
2. For a new identity, check the authoritative inventory under a row lock or use a conditional versioned update. A confirmed booking must check both the expected version and sufficient remaining capacity. A stale result must roll back the provisional claim before the application retries.
3. For insufficient capacity, verify that the decision still represents the authoritative snapshot under the chosen concurrency policy. Persist the negative receipt without decrementing inventory. If cancellations or new capacity are possible, define whether a previously declined request requires a new key to try again.
4. Write the final receipt and the confirmation outbox entry, when applicable, in the same transaction as the inventory change. Commit before announcing success.
5. On an ambiguous commit result, look up the original scoped request and reconcile. A timeout on the client connection does not establish that the database rolled back.

An implementation using pessimistic locking can load and decide under a lock inside one short unit of work. Optimistic concurrency allows independent reads but can cause repeated conflicts on a popular departure. Choose based on measured contention and transaction duration. Keep remote calls out of that lock.

### 7.2 Scale and failure handling

| Failure or pressure | What to observe | Response |
|---|---|---|
| Popular flight causes write conflicts | Attempts per reservation, conflict rate and lock wait | Bound retries, apply backoff or serialize writes by departure |
| Search shows sold-out inventory as available | Projection age and refusal rate | Treat search as advisory and recheck on the authoritative write path |
| Commit succeeds but response is lost | Original request identity and receipt | Return the stored result on an authorized exact replay |
| Event publisher is down | Oldest unsent record and backlog | Resume the relay and monitor progress without repeating the booking |
| Relay republishes a confirmation | Event identity and per-consumer history | Make consumers replay-safe and reconcile ambiguous external effects |
| Request history grows | Retained keys, age and estimated replay window | Define retention and behavior for expired keys before deleting records |

Partitioning unrelated departures across workers can increase throughput. One popular departure still shares a finite inventory invariant. Adding replicas cannot remove that dependency. If partitions own disjoint seat allotments, define how unused allotments return to the pool without being sold twice.

### 7.3 Security, observability and verification

Authenticate at entry, enforce ownership at the use-case boundary and scope every store lookup. Limit quantity and identifier lengths before expensive work. Avoid raw customer details in events, logs and metrics. Propagate a correlation reference across the inbound request, transaction and event relay.

Keep separate counters for attempts, confirmed reservations, confirmed seats, capacity refusals, identity conflicts and transient contention. Reconcile confirmed quantities with authoritative inventory using the same snapshot and accounting for any adjustments. A count of HTTP successes alone includes replays.

Test domain decisions without infrastructure, run the same port contract against every adapter and add database-specific integration tests with separate connections. Force lost responses, transaction rollback and simultaneous claims. Static dependency checks cannot verify isolation, SQL constraints, configuration or runtime reflection.

## 8. Interview questions and answers

### 1. How would you distinguish layered, hexagonal and clean architecture in one answer?

Layers group responsibilities. Hexagonal architecture organizes interactions through ports and adapters. Clean architecture asks which code depends on which policy. In the booking example I can use all three. The API translates input, the use case coordinates inventory and the storage adapter implements a contract owned by the application.

### 2. What is the difference between a domain service and an application service?

A domain service expresses a business decision that does not naturally belong to one entity or value. An application service coordinates the workflow, loads state and manages the result. The seat check fits Inventory, so extracting a domain service for that single comparison would add indirection without improving ownership.

### 3. Why define the repository interface inside the application?

The use case knows which guarantees it needs. Defining the port there allows the database adapter to implement those guarantees without forcing database types into the core. If the repository is part of the domain language and used directly by domain policy, a domain-owned interface can also be reasonable. The contract and dependency direction matter more than the folder name.

### 4. Should a domain object also be a persistence entity?

It can be a pragmatic choice when the mapping is simple and framework constraints do not distort behavior. Separate models are useful when persistence requires mutable setters, lazy relationships or a schema shaped differently from the business model. I would compare mapping cost against the risks to domain invariants and testability.

### 5. Is an aggregate the same as a group of related database tables?

An aggregate identifies what must remain consistent through one business change. One aggregate might span several tables. A foreign key to a customer does not require loading the customer's entire profile for every seat reservation. I start with the invariant and identify the smallest state that can protect it.

### 6. Why is a version check necessary if the aggregate already checks remaining seats?

The aggregate answers a question about one snapshot. Another writer can consume the seats after that snapshot was read. The commit must verify the decision is still current. If it loses the race, the use case reloads and recalculates before returning a business answer.

### 7. Should every bounded context become a microservice?

No. A bounded context defines a language and model. A deployment boundary adds network protocols and operational responsibilities. I can start with modules, explicit APIs and data ownership, then separate a context when its release or scaling needs justify the cost.

### 8. How would you avoid an anemic domain model?

Put decisions with the state needed to enforce them. Inventory validates capacity and produces a legal next snapshot. BookingService coordinates the store. If every controller performs its own seat arithmetic while the entity exposes unrestricted setters, the rule can drift. A simple read projection is perfectly reasonable as a data carrier.

### 9. Can a query bypass the aggregate?

A read-only availability search can read a projection optimized for its query. It must respect authorization and advertise its freshness appropriately. A confirmation still uses the authoritative write model. Separate read and write paths do not automatically require different databases or services.

### 10. What would you automate to keep the architecture intact?

Compile modules against only permitted dependencies, inspect bytecode references and run shared adapter contract tests. Check that concurrent writers cannot oversell, exact replays preserve the original receipt and failures do not emit false confirmations. Review boundary payloads as public contracts. A package dependency test alone misses semantic coupling.

## 9. Production scenarios

### 1. A legacy controller writes inventory and emails the customer in the same method. How would you migrate it?

Capture the existing responses and failure behavior first. Extract the seat decision into a pure domain operation. Put reservation coordination behind an inbound port and wrap the legacy store with an adapter. Introduce atomic receipt and outbox recording before moving email delivery to a separate consumer. Compare old and new decisions using recorded inputs. Avoid running two live writers for the same booking.

### 2. A replacement persistence adapter passes unit tests but oversells in staging. What is missing?

Inspect whether its update checks the version atomically or performs a read followed by an unconditional save. Reproduce with two independent connections reading the same version. Require one successful claim, a stale result for the other and exactly one recorded confirmation. Test rollback after the inventory write but before receipt insertion. A single-process fake cannot establish those database properties.

### 3. Search and Inventory disagree about available seats. Which system is correct?

Determine the timestamp and meaning of each result. Search can accurately represent an earlier projection while Inventory correctly refuses a current request. Measure event propagation delay, show the customer an appropriate availability message and preserve Inventory as the final authority. If the product promises a guaranteed seat before checkout, model an explicit hold with expiration and release.

### 4. A group must reserve seats on two flights or book neither. Can we call reserve twice?

Two independent calls can leave a partial booking. If both inventories share a transactional datastore and the business requires immediate all-or-nothing behavior, consider a short multi-row transaction with a consistent lock order and one group receipt. Across independent owners, consider coordinated holds, confirmation deadlines and compensating releases. Explain the intermediate states and recovery path. A compensating workflow cannot promise instantaneous atomic visibility across unrelated systems.

## 10. Solved problems

### 10.1 Prove the domain invariant on small inventories

**Problem.** For initial remaining capacity from 0 through 20 and requested quantities from 1 through 25, verify all 525 combinations. Include invalid quantities and a version overflow. The rule must accept exactly the requests that fit.

**Solution.** Use the independent predicate quantity ≤ remaining. For acceptance, assert that the new remainder plus the requested quantity equals the original remainder and that the version advances once. For rejection, assert that the whole snapshot is unchanged. The domainCases method below implements this check.

At remaining 3 and request 3, the answer is confirmed with zero seats left. At request 4, the answer is insufficient with all three seats retained. These two inputs catch an accidental strict comparison and a partial allocation. Each decision takes constant time and auxiliary space.

### 10.2 Force a stale commit and a lost response

**Problem.** Exercise the outbound contract without depending on thread scheduling. Verify that a retry recomputes the answer and that repeating an accepted request after a later booking returns the historical result.

**Solution.** Wrap the real memory store with a test adapter. On its first commit, submit an independent winning request through a second BookingService. The original write now has a stale snapshot. The first service must reload, recalculate and return insufficient capacity. A second adapter always returns stale, verifying that the attempt budget terminates the retry loop.

For a lost response, submit R1 for two seats out of five. Discard the response from the caller's perspective. Submit R2 for one more seat. An exact replay of R1 must still report three remaining at version 1, although the current snapshot has two remaining at version 2. Altering R1's quantity must produce KeyConflict. The replay must create no extra event.

### 10.3 Race distinct requests and identical retries

**Problem.** Submit 64 commands against a one-seat departure. First use different IDs. Then use one shared ID on a fresh inventory. Count successful responses and actual confirmed reservations separately.

**Solution.** Use virtual threads and a start latch. With distinct IDs, exactly one response is confirmed. With one shared ID, all 64 callers receive the same confirmed result. Both cases must consume one seat and record one event. The attempt budget of two suffices for this particular test because only one successful write can change the version. A general workload with multiple successful writes needs a separately chosen budget.

### 10.4 lab/BookingCheck.java — complete verification harness

```java
package lab;

import adapter.MemoryStore;
import application.BookingService;
import application.ReserveSeats;
import application.ReserveSeats.Request;
import application.ReserveSeats.Result;
import domain.Inventory;
import java.util.ArrayList;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class BookingCheck {
    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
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

    private static Request request(String id, int quantity) {
        return new Request("F7", id, new Inventory.Seats(quantity));
    }

    private static void domainCases() {
        int cases = 0;
        for (int left = 0; left <= 20; left++) {
            var before = new Inventory("F7", left, 8);
            for (int quantity = 1; quantity <= 25; quantity++) {
                var decision = before.reserve(new Inventory.Seats(quantity));
                var after = decision.after();
                if (quantity <= left) {
                    check(decision.status() == Inventory.Status.CONFIRMED, "must fit");
                    check(after.remaining() + quantity == left, "conservation");
                    check(after.version() == 9 && after.flight().equals("F7"), "identity");
                } else {
                    check(decision.status() == Inventory.Status.INSUFFICIENT, "must refuse");
                    check(after.equals(before), "changed on refusal");
                }
                cases++;
            }
        }
        rejects(IllegalArgumentException.class, () -> request("bad", 0));
        rejects(IllegalArgumentException.class, () -> request("bad", -1));
        rejects(IllegalArgumentException.class, () -> new Inventory("F7", -1, 0));
        rejects(ArithmeticException.class, () -> new Inventory("F7", 1, Long.MAX_VALUE)
                .reserve(new Inventory.Seats(1)));
        System.out.println(cases + " domain cases OK");
    }

    private static void stale() {
        var store = new MemoryStore(new Inventory("F7", 1, 0));
        var winner = new BookingService(store, 1);
        class Interleaving implements ReserveSeats.Store {
            int commits;

            @Override public Inventory load(String flight) { return store.load(flight); }

            @Override public Optional<Result> commit(Inventory before, Request command,
                                                     Inventory.Decision proposal) {
                if (++commits == 1) winner.reserve(request("winner", 1));
                return store.commit(before, command, proposal);
            }
        }
        var injected = new Interleaving();
        var loser = new BookingService(injected, 2);
        var refused = loser.reserve(request("loser", 1));
        check(injected.commits == 2 && refused.status() == Inventory.Status.INSUFFICIENT,
                "must recompute after stale write");
        check(store.events().size() == 1 && store.events().get(0).requestId().equals("winner"),
                "wrong event");
        rejects(ReserveSeats.KeyConflict.class, () -> winner.reserve(request("loser", 2)));

        class AlwaysStale implements ReserveSeats.Store {
            int attempts;

            @Override public Inventory load(String flight) { return store.load(flight); }

            @Override public Optional<Result> commit(Inventory before, Request command,
                                                     Inventory.Decision proposal) {
                attempts++;
                return Optional.empty();
            }
        }
        var unavailable = new AlwaysStale();
        rejects(ReserveSeats.Contention.class,
                () -> new BookingService(unavailable, 3).reserve(request("retry", 1)));
        check(unavailable.attempts == 3, "attempt budget");
        System.out.println("Stale write and bounded retry OK");
    }

    private static void replay() {
        var store = new MemoryStore(new Inventory("F7", 5, 0), new Inventory("F8", 1, 0));
        ReserveSeats service = new BookingService(store, 2);
        service.reserve(request("R1", 2));
        service.reserve(request("R2", 1));
        var again = service.reserve(request("R1", 2));
        check(again.equals(new Result("F7", "R1", Inventory.Status.CONFIRMED, 3, 1)),
                "historical receipt");
        rejects(ReserveSeats.KeyConflict.class, () -> service.reserve(request("R1", 1)));
        check(store.load("F7").equals(new Inventory("F7", 2, 2)), "current snapshot");
        check(store.events().size() == 2, "duplicate event");
        var other = service.reserve(new Request("F8", "R1", new Inventory.Seats(1)));
        check(other.status() == Inventory.Status.CONFIRMED && store.events().size() == 3,
                "key scope");
        rejects(NoSuchElementException.class,
                () -> service.reserve(new Request("F9", "R1", new Inventory.Seats(1))));
        System.out.println("Historical replay and request scope OK");
    }

    private static void race(boolean sharedKey) throws Exception {
        var store = new MemoryStore(new Inventory("F7", 1, 0));
        ReserveSeats service = new BookingService(store, 2);
        var release = new CountDownLatch(1);
        var futures = new ArrayList<Future<Result>>();
        int successes = 0;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                for (int i = 0; i < 64; i++) {
                    var command = request(sharedKey ? "same" : "R" + i, 1);
                    futures.add(executor.submit(() -> {
                        release.await();
                        return service.reserve(command);
                    }));
                }
            } finally {
                release.countDown();
            }
            for (var future : futures) {
                Result result = future.get();
                if (result.status() == Inventory.Status.CONFIRMED) successes++;
                if (sharedKey) {
                    check(result.equals(new Result("F7", "same", Inventory.Status.CONFIRMED, 0, 1)),
                            "replay mismatch");
                }
            }
        }
        check(successes == (sharedKey ? 64 : 1), "response count");
        check(store.load("F7").equals(new Inventory("F7", 0, 1)), "last seat");
        var events = store.events();
        check(events.size() == 1 && events.get(0).seats() == 1, "confirmation count");
        System.out.println((sharedKey ? "Shared key" : "Distinct keys")
                + " | confirmed responses " + successes + " | events " + events.size());
    }

    public static void main(String[] args) throws Exception {
        domainCases();
        stale();
        replay();
        race(false);
        race(true);
    }
}
```

Run after the commands in §5.5.

```sh
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -cp out -d out src/lab/BookingCheck.java
java -cp out lab.BookingCheck
```

Expected output

```text
525 domain cases OK
Stale write and bounded retry OK
Historical replay and request scope OK
Distinct keys | confirmed responses 1 | events 1
Shared key | confirmed responses 64 | events 1
```

The latch permits contention without guaranteeing simultaneous execution. The forced interleaving exercises the stale path regardless of scheduling. The monitor and identity check explain why the memory adapter preserves the invariant. A production persistence adapter must independently demonstrate equivalent behavior across connections and process restarts.

## 11. Quick revision

| Prompt | Answer to lead with | Failure to test |
|---|---|---|
| Layered architecture | Assign each decision to a layer | Business rule copied into a controller |
| Hexagonal architecture | Define inbound use cases and outbound technology-independent contracts | Adapter compiles but loses atomicity |
| Clean architecture | Outer code depends on inner policy | Vendor types leak through an application interface |
| Entity versus value | Identity persists across changes. Values compare by content | Record equality mistaken for business identity |
| Aggregate | Protect a specific consistency invariant | Two writers accept the same last seat |
| Bounded context | State whose language and rules apply | Search availability treated as a guarantee |
| Retry semantics | Replay the stored result for the same scoped request | Lost reply after commit |

**Opening question.** “Which business rule must remain true even if two requests arrive together, and which information may lag?”

**Design defense.** “The inventory owns capacity arithmetic. The use case decides when to recompute. The storage contract binds confirmation, receipt and event to the same successful commit.”

**Trade-off.** “I can begin with a modular monolith and enforce source dependencies locally. A separate service makes sense when independent ownership or scaling outweighs the additional consistency and recovery work.”

## 12. References

- Martin Fowler describes [presentation, domain and data layering](https://martinfowler.com/bliki/PresentationDomainDataLayering.html). Alistair Cockburn explains [hexagonal architecture](https://alistair.cockburn.us/hexagonal-architecture/). Robert C. Martin describes [clean architecture and the dependency rule](https://blog.cleancoder.com/uncle-bob/2012/08/13/the-clean-architecture.html).
- Fowler's notes on [bounded contexts](https://martinfowler.com/bliki/BoundedContext.html) and [aggregates](https://martinfowler.com/bliki/DDD_Aggregate.html) cover model boundaries. Microsoft's [tactical DDD guide](https://learn.microsoft.com/en-us/azure/architecture/microservices/model/tactical-domain-driven-design) discusses entities, value objects and services.
- The JDK 25 documentation covers [jdeps dependency analysis](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jdeps.html) and [executor creation](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html).
- AWS Prescriptive Guidance covers the [transactional outbox pattern](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html) and duplicate message handling.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · D03 — Behavioral patterns](D03-behavioral-patterns.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**D04 generated.** Next is **D05 — LLD interview case studies** (P0). Use `NEXT` to generate D05 or `READ AND NEXT` to confirm D04 as read and generate D05.

**Verification.** Six source files compiled in dependency order with Temurin 25.0.5.1+2 using `-encoding UTF-8 --release 25 -Xlint:all -Werror` without preview features. Demo and BookingCheck ran successfully. The dependency analysis used jdeps and the verification harness ran in five fresh JVMs. The HTTP contract and durable transaction design are illustrative. No live server, database, broker or multi-replica service was tested.
