# G02 — Service communication and API design

## 1. Metadata and learning objectives

**Volume G · Microservices and distributed systems · P0 · Java 25 LTS**

- **Background** · E04 on HTTP, E06 on uncertain commits, E08 on deadlines and G01 on service ownership.
- **Goals** · Choose between HTTP resource APIs, gRPC and messages. Define observable outcomes, propagate deadlines and identifiers, and test old readers against new responses.
- **Lab** · [Reservation HTTP contract](../../examples/G02-service-communication-and-api-design/) on Boot 3.5.16 with Java's HTTP client, Jackson, loopback Tomcat and a deliberate delay after an inventory decision.

[Communication models](#3-fundamentals) · [Failure timeline](#4-internal-mechanics) · [HTTP project](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems)

## 2. Executive overview

A caller wants to hold three of the last five seats. The inventory service records the hold. The response misses the caller's deadline. Should the caller create another reservation?

It needs a way to discover or replay the earlier outcome. A timeout reports a local observation. It says little about whether a remote application accepted the command. The request might never have arrived, might still be executing or might have produced a result that the caller did not receive.

A useful API contract defines the resource or operation, caller identity, payload, success and error semantics, expected timing and behavior after uncertainty. Transport selection comes after identifying who needs an answer and when.

## 3. Fundamentals

### Distinguish caller waiting from delivery style

| Communication | Example | What the immediate response establishes |
|---|---|---|
| Synchronous HTTP exchange | POST a reservation and wait for 201 | The provider reports creation according to its contract |
| Asynchronous HTTP workflow | Submit a report, receive 202 and a status URL | Work accepted for processing, outcome pending |
| Unary gRPC | ReserveSeats returns a typed result | One RPC completed from the client's perspective |
| Server streaming | Subscribe to a feed of progress updates | Receiving one update does not complete the operation |
| Message command | Request invoice generation from a worker | A publisher acknowledgement establishes the broker-specific acceptance guarantee |
| Domain event | ReservationHeld | A producer asserts that a fact occurred. Consumers decide their own reactions. |

An asynchronous client library can make an HTTP request without blocking a worker while the business workflow still waits for a response. A queue can decouple process availability while two services remain tightly coupled by a shared schema or an immediate request-reply requirement. Assess temporal, data and deployment coupling separately.

### REST and HTTP

REST is an architectural style with constraints including a uniform interface, stateless interactions and cacheability. An HTTP endpoint returning JSON can still be an RPC-style API. Resource modeling emphasizes stable identifiers, representations, method semantics and links where useful.

For a seat hold, POST to a collection can create a server-side decision. Return a Location for the resource. GET lets a caller retrieve a representation. A cancellation might be an explicit new transition that preserves history. Choose a method based on the resource semantics, including whether repeating it has the same intended effect. E04 covers safe and idempotent HTTP methods.

### gRPC and Protocol Buffers

gRPC uses a service definition, usually Protocol Buffers, and generated client and server interfaces. Unary, server-streaming, client-streaming and bidirectional streaming calls offer different interaction models. The usual gRPC transport uses HTTP/2. A generated method signature hides encoding details but still crosses a failure boundary.

Illustrative proto3 definition for the same operation. It is intentionally outside the Maven build.

```protobuf
syntax = "proto3";
package inventory.v1;

service Inventory {
  rpc Reserve(ReserveRequest) returns (Reservation);
}

message ReserveRequest {
  string command_id = 1;
  int32 seats = 2;
}

message Reservation {
  string reservation_id = 1;
  int32 seats = 2;
  string state = 3;
  optional int32 expires_in_seconds = 4;
  reserved 5;
  reserved "legacy_code";
}
```

Binary protobuf messages use field numbers for wire identity. Avoid reusing deleted numbers and reserve removed names where relevant. Adding a new field can be wire-compatible while still changing business behavior. Define presence explicitly when zero and omitted mean different things. Generated source compatibility, JSON mapping and binary wire compatibility have distinct rules.

### Messaging contracts

A command has an intended handler and can be rejected. An event describes a fact and can have many independent consumers. A broker routes records according to product-specific rules. Define keying, ordering unit, duplicate handling, retention and replay. An illustrative envelope follows.

```json
{
  "eventId": "event-418",
  "type": "ReservationHeld",
  "schemaVersion": 2,
  "reservationId": "hold-7",
  "correlationId": "workflow-19",
  "causationId": "reserve-42",
  "occurredAt": "2025-01-09T15:30:00Z",
  "data": {"seats": 3}
}
```

An event ID identifies one event across deliveries. The causation ID identifies the command or event that led to it. The correlation ID links related steps. Do not use a workflow-wide correlation ID to deduplicate every message in that workflow. It can legitimately contain multiple distinct events.

## 4. Internal mechanics

### A timeout after acceptance

```mermaid
sequenceDiagram
    participant C as Checkout client
    participant A as Inventory API
    participant D as Decision owner
    C->>A: POST three seats, key K
    A->>D: check K and allocate
    D-->>A: held, two remaining
    A->>A: test gate delays reply
    C->>C: request deadline expires
    C->>A: repeat three seats, same K
    A->>D: retrieve recorded decision
    D-->>A: original receipt
    A-->>C: 201 and Location
    C->>A: GET Location
    A-->>C: 200 and the same receipt
```

The lab uses a synchronized map and decrements inventory inside the same critical section. The test hook waits **outside** that section. If it waited while holding the monitor, the retry could not read the decision. Production needs durable atomic coordination across service instances. A local map loses all receipts on process exit.

### Deadline accounting

Use one bounded business deadline across several calls. Suppose checkout has 1,200 ms remaining. It reserves 200 ms for response assembly and 150 ms for a possible recovery step. At most 850 ms remains for inventory, including any queueing, connection acquisition, handshake and response. If 600 ms elapses, a retry cannot receive another full 850 ms without violating the budget.

Distinguish a connect timeout from a complete call deadline, a response-header wait, an idle read timeout and an end-to-end business deadline. For streaming calls define expected idle time and maximum operation duration. Use monotonic elapsed-time calculations locally. Across process boundaries propagate a bounded deadline or remaining budget using a trusted contract and account for transmission and clock behavior.

gRPC clients should set an explicit realistic deadline. On expiry the client can receive DEADLINE_EXCEEDED while the server may already have committed. Servers should check cancellation for unnecessary work and propagate appropriate downstream deadlines. Cancelling a call cannot erase an already completed side effect.

The lab intentionally gives the first attempt and the recovery attempt separate timeouts. It demonstrates uncertainty and replay, not a production deadline allocator. G04 develops bounded retry policy.

### Stable and per-attempt identity

| Identifier | Lifetime | Why it exists |
|---|---|---|
| Command or idempotency key | Same logical write across retries | Avoid applying one command twice |
| Resource ID | Lifetime of the resource | Read or transition the resulting object |
| Correlation ID | Related business workflow | Investigate a multi-step journey |
| Trace and span IDs | Distributed tracing context and individual spans | Show causality, timing and parent-child relationships |
| Attempt ID | One network attempt | Distinguish retries of the same command |

The fixture deliberately reuses its key as the identifier for a single synthetic reservation. Production systems often keep separate resource IDs and scoped idempotency records. Authenticate the caller and check resource ownership on every replay and lookup. Validate length and format of externally supplied correlation data. A request identifier should never serve as permission to view someone else's data.

A W3C traceparent field carries standardized trace context. It has a defined format and semantics. A custom X-Correlation-Id here is a workflow UUID. Propagate validated context to downstream calls and avoid raw user or credential values in identifiers. G10 focuses on telemetry.

### Compatibility is directional

| Change | Older client talking to new provider | New client talking to old provider |
|---|---|---|
| Add optional response field | Tolerant reader can ignore it. Strict reader may fail. | New reader must tolerate its absence. |
| Require an additional input | Old request lacks it | Old provider may ignore or reject it |
| Add an enum value | Exhaustive parsing or branching can fail | New value might never appear |
| Change money from cents to units | JSON can parse while semantics silently change | Old values can be misinterpreted |
| Rename a protobuf field without renumbering | Binary decoding can remain compatible | JSON and generated source references can break |

Write the compatibility matrix for every supported producer and consumer version. For example, add an optional field, deploy readers that tolerate absence and only then require writers to populate it. For a breaking semantic transition introduce an explicit new contract, keep the old behavior stable for a defined interval and retire it based on usage and ownership.

## 5. Implementation

### Minimal consumer contract

Illustrative HTTP exchange. The first request uses a stable command UUID and a separate workflow UUID.

```http
POST /v1/reservations HTTP/1.1
Host: inventory.example.invalid
Content-Type: application/json
Idempotency-Key: 2c257711-847d-45e1-a913-16046f9a136b
X-Correlation-Id: c0228451-cdbf-4334-bbb0-94c830c9a77f

{"seats":3}
```

The response carries a Location and a body with id, seats, state and schemaVersion. The lab replays the original 201 for equivalent successful requests. Another API could explicitly document a 200 replay with the same resource. A changed valid payload under the recorded key yields 409 with a problem code. An invalid quantity yields 400 before the service executes.

### Run the complete lab

Use JDK 25 and Maven from the repository root.

```shell
mvn -v
mvn -f examples/G02-service-communication-and-api-design/pom.xml clean verify
mvn -f examples/G02-service-communication-and-api-design/pom.xml "-Dtest=WireTest#timeoutAfterDecision" test
```

The four tests use an ephemeral loopback server with one synthetic inventory. Run sequentially because the fixture resets shared state between cases. The application is a test configuration with a one-use delay gate. There is no public deployment, authentication, durable database or timer that actually expires the hold.

### Complete application and build

#### [pom.xml](../../examples/G02-service-communication-and-api-design/pom.xml)

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>
    <groupId>handbook</groupId>
    <artifactId>g02-wire</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
            <exclusions>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-core</artifactId>
                </exclusion>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-junit-jupiter</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
    </dependencies>
</project>
```

#### [src/test/resources/application.properties](../../examples/G02-service-communication-and-api-design/src/test/resources/application.properties)

```properties
server.address=127.0.0.1
server.port=0
```

#### [src/main/java/handbook/wire/Reservations.java](../../examples/G02-service-communication-and-api-design/src/main/java/handbook/wire/Reservations.java)

```java
package handbook.wire;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class Reservations {
    public record Request(@Min(1) @Max(5) int seats) {}
    public record Receipt(UUID id, int seats, String state, int schemaVersion) {}

    public interface AfterDecision {
        void beforeResponse(UUID key);
    }

    private final Map<UUID, Receipt> receipts = new HashMap<>();
    private final AfterDecision hook;
    private int available = 5;

    public Reservations(AfterDecision hook) { this.hook = hook; }

    private synchronized Receipt decide(UUID key, int seats) {
        var existing = receipts.get(key);
        if (existing != null) return existing;
        if (available < seats) return null;
        available -= seats;
        var receipt = new Receipt(key, seats, "held", 2);
        receipts.put(key, receipt);
        return receipt;
    }

    @PostMapping("/v1/reservations")
    public ResponseEntity<?> reserve(@RequestHeader("Idempotency-Key") UUID key,
            @RequestHeader("X-Correlation-Id") UUID correlation, @Valid @RequestBody Request request) {
        var receipt = decide(key, request.seats());
        if (receipt == null || receipt.seats() != request.seats()) {
            var problem = ProblemDetail.forStatus(HttpStatus.CONFLICT);
            problem.setProperty("code", receipt == null ? "insufficient" : "key_reused");
            return ResponseEntity.status(409).header("X-Correlation-Id", correlation.toString())
                    .body(problem);
        }
        hook.beforeResponse(key);
        return ResponseEntity.created(URI.create("/v1/reservations/" + key))
                .header("X-Correlation-Id", correlation.toString()).body(receipt);
    }

    @GetMapping("/v1/reservations/{id}")
    public synchronized ResponseEntity<Receipt> get(@PathVariable("id") UUID id) {
        return ResponseEntity.ofNullable(receipts.get(id));
    }

    synchronized int available() { return available; }

    synchronized void resetFixture() {
        receipts.clear();
        available = 5;
    }
}
```

## 6. Alternatives and trade-offs

| Requirement | Good starting point | Qualification |
|---|---|---|
| Public resource API with broad client support | HTTP with documented JSON representations | Preserve HTTP semantics, error schemas and compatibility |
| Typed internal operations with streaming | gRPC | Manage schema evolution, channels, deadlines, proxies and client generation |
| Background work with durable admission | Message command with explicit status | Define broker guarantees, retry ownership and poison-message handling |
| Independent reactions to a business fact | Published domain event | Duplication, out-of-order observations and schema retention |
| Long operation with an HTTP caller | 202 and an operation resource | Publish reliable terminal state and safe polling guidance |
| Strong immediate decision inside one process | Local module call | Avoid adding a network boundary without an operational reason |

Measure realistic payloads, connection reuse, concurrency and client capabilities before claiming a transport wins on speed. JSON inspection may be convenient for a public integration. Binary encoding can reduce some payloads. Network latency, serialization, retries and backend work can dominate either representation.

## 7. Production considerations

### Define the command record

A production schema might store caller scope, operation name, idempotency key, canonical request fingerprint, state, result identifier, response metadata and expiry. Enforce uniqueness across the intended scope. A key used by another tenant must not reveal an earlier receipt. Choose a comparison based on normalized business fields, with treatment of defaults and units defined.

| Existing record | Same payload | Different payload |
|---|---|---|
| None | Attempt the operation under uniqueness protection | No prior command to compare |
| In progress | Wait briefly or return a documented pending result and lookup | Reject conflicting reuse |
| Completed | Return the stored outcome or resource | Reject conflicting reuse |
| Expired or removed | Apply the documented late-replay policy | Reuse depends on retention and key policy |

The lab stores successful decisions and returns insufficient capacity without recording that rejection. In G01 both acceptance and rejection were remembered. This difference matters if capacity later becomes available. Specify which outcomes are sticky, how invalid requests are treated and how long callers may retry.

### Control time and resource use

For an illustrative arrival rate of 100 checkout requests per second and 300 ms mean inventory response time, steady-state concurrency is about 30 requests before retries. A slowdown to two seconds can raise demand to 200 at the same rate. Bound pending calls, per-caller traffic and downstream work. A timeout without admission control can leave the server processing abandoned requests alongside retries.

For parallel requests, the slowest mandatory response often determines completion time. Specify which dependencies are optional, which errors may degrade a response and when remaining work should be cancelled. For serial chains, divide a remaining budget at each hop. Avoid retry policies at all layers multiplying one business request.

### Keep contracts reviewable

Use OpenAPI for the HTTP operation's parameters, required headers, request body, response statuses and examples. Use a reviewed proto definition for services and messages, or an event specification such as AsyncAPI for channels and message contracts. Keep examples and negative cases under version control. Specifications cannot alone express every ordering, replay, authorization or retention guarantee. Document those operational semantics explicitly.

Before retiring a version, measure callers by known client or version categories, contact owners through established channels and verify fallback plans. Avoid including raw command IDs in metric tags. Secure internal and external transport according to the trust boundary. Apply object authorization at the service even when a gateway authenticated the request.

## 8. Interview questions and answers

### 1. How do you choose synchronous communication versus messaging?

Ask when the caller needs a decision. An immediate inventory hold can justify a bounded synchronous call. Sending a receipt can follow a durable event. A message reduces the need for simultaneous availability but adds lag, redelivery and a separate error-handling path.

### 2. Is gRPC always faster than a REST endpoint?

No. gRPC can offer efficient encoding, multiplexing and strong generated contracts. Performance depends on payload shape, connection reuse, compression, client libraries and downstream work. I compare end-to-end latency and resource use under equivalent workloads and failure conditions.

### 3. What happens after a deadline expires?

The caller no longer has a timely result. The remote operation might have completed or might still be running. I distinguish a read from a state-changing command. A write needs a stable identity, status lookup or a reconciliation protocol before replay.

### 4. How does a correlation ID differ from an idempotency key?

A correlation ID links activity across a workflow. An idempotency key identifies one intended operation. A checkout may reserve stock, charge and notify using a common correlation ID and three different command keys. Deduplicating on the shared correlation ID could suppress legitimate work.

### 5. Is a POST safe to retry with a key?

Only when the receiving service actually implements the replay contract for that key, caller scope and payload. It must coordinate concurrent requests and store the effect and decision durably. The key's existence in an HTTP header alone provides no guarantee.

### 6. How can adding a field break a client?

A strict deserializer can reject unknown fields. A new enum value can break an exhaustive branch. A response can also exceed size limits. I test actual supported consumer versions and keep new fields optional until older readers have been accounted for.

### 7. Can I reuse a removed protobuf tag?

No. Older messages with that number can still exist in queues, storage and deployed binaries. Reusing it can mix unrelated semantics. Reserve removed numbers and consider reserving names to protect text and JSON representations.

### 8. What does HTTP 202 guarantee?

The request was accepted for processing. It does not establish final success. I specify where the client can observe progress, how failures are reported and when state expires. If acceptance promises durable work, persist the job before responding.

### 9. How do you avoid a chatty remote API?

Design coarse-grained operations around business decisions. Replace a check followed by a decrement with one guarded reservation. For reads, introduce a bounded batch request or a dedicated projection instead of requesting one remote object per display row. Preserve authorization for every object.

### 10. How do you evolve a public error contract?

Use stable machine-readable categories and documented status semantics. Keep human messages independent of client branching. Introduce new error codes with a safe unknown-code policy. Include correlation information for investigation without returning stack traces or confidential data.

## 9. Production scenarios

### A. The gateway retries a timed-out write with a new key

Trace the original and replayed request by workflow and attempt identifiers. Determine whether both committed. Reconcile duplicate holds using business evidence. Generate one key at the operation owner and preserve it through gateways and retries. Test lost responses and concurrent submissions. Disable automatic replay of unsafe operations without a verified contract.

### B. A protobuf consumer starts misreading old messages

Inspect the schema history for field-number reuse, changed types or incompatible enum behavior. Keep the raw payload and schema revision in a controlled replay environment. Restore compatible decoding, reserve retired numbers and replay only after checking downstream idempotency. A successful parse can still represent an incorrect business value.

### C. A report generation endpoint frequently exceeds gateway timeouts

Persist the work request, return 202 with a protected operation resource and provide terminal success and failure states. Use a bounded queue, a cancellation policy and expiry for large reports. Couple the request key to the job ID so a client timeout cannot enqueue multiple copies. For small reports the synchronous path may still be simpler.

### D. A mobile release rejects a newly added field

Reproduce with the deployed client's parser settings. If the provider can safely omit the new field for impacted clients, use a compatibility path while the client is corrected. Add the consumer fixture to contract checks. Avoid assuming that all clients can be upgraded immediately. Define how long the server supports old clients and how that decision is measured.

## 10. Solved problems

### Problem 1 — Recover after a response timeout

**Input.** Five seats remain. Submit a three-seat command and hold only the first response after the service records its decision.

**Solution.** `timeoutAfterDecision` arms a one-use gate. A latch proves the server reached the post-decision point. The test then verifies a real client request timeout. A generic future wait timeout would be a different failure and must not satisfy the assertion. Two seats remain.

The retry sends the same key and payload. The server returns the recorded receipt and its Location. A GET confirms the same JSON and the balance remains two. The test releases the original handler in a finally block even if verification fails. Its result establishes one in-process decision despite a lost response. It cannot prove recovery after a server restart.

### Problem 2 — Reject inconsistent reuse

**Input.** Reserve two seats, then request one under the same key.

**Solution.** `conflict` expects 201 followed by 409 with `key_reused`. The service checks the earlier decision before changing capacity. Remaining inventory is three. A separate zero-seat request produces 400 and leaves all five seats. In a full system include every semantic input in the fingerprint, including inventory identity and currency when relevant.

The hash map lookup has expected constant time under ordinary key distribution. Storage grows with successful distinct keys. A production cleanup policy must cover the promised replay horizon and prevent old commands from becoming unintended new writes.

### Problem 3 — Test the same JSON with two older parsers

**Input.** A server returns id, seats, state and schemaVersion. The old records declare only the first three fields.

**Solution.** Deserialize the same response with an explicitly tolerant record and a strict record using a fresh Jackson ObjectMapper. The first returns the expected three values. The second throws UnrecognizedPropertyException. This is a concrete counterexample to unconditional additive compatibility. The default behavior of a Boot-managed mapper can differ from a plain mapper. Preserve client-specific settings in a compatibility suite.

### Problem 4 — Replace a synchronous confirmation with asynchronous admission

**Requirements.** A legacy client treats 201 as a confirmed hold. A new capacity provider can take minutes to produce a decision.

**Solution.** Preserve the existing guarantee on the old endpoint while supported. Expose a distinct operation resource for the asynchronous path. Persist a command ID, request fingerprint and initial PENDING state before returning 202. A worker writes HELD or REJECTED together with a durable result event. GET on the protected operation reports the terminal state. Replays return the same operation. A pending operation may expire only under a defined business rule.

Test a client losing the initial response, a worker failing after commit, conflicting key reuse and an older client that must never mistake PENDING for HELD. This is a design solution. The executable lab uses synchronous confirmation.

### Complete HTTP tests

#### [src/test/java/handbook/wire/WireTest.java](../../examples/G02-service-communication-and-api-design/src/test/java/handbook/wire/WireTest.java)

```java
package handbook.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = WireTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WireTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(Reservations.class)
    static class Config {
        @Bean Gate gate() { return new Gate(); }
    }

    static class Gate implements Reservations.AfterDecision {
        final AtomicBoolean hold = new AtomicBoolean();
        final CountDownLatch decided = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void beforeResponse(UUID key) {
            if (hold.compareAndSet(true, false)) {
                decided.countDown();
                try {
                    if (!release.await(12, TimeUnit.SECONDS)) throw new AssertionError("gate timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record OldReader(UUID id, int seats, String state) {}
    record StrictReader(UUID id, int seats, String state) {}

    @Autowired Gate gate;
    @Autowired Reservations inventory;
    @LocalServerPort int port;
    private final ObjectMapper json = new ObjectMapper();
    private final UUID key = UUID.randomUUID();
    private final UUID correlation = UUID.randomUUID();
    private HttpClient client;

    @BeforeEach
    void reset() {
        inventory.resetFixture();
        client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    }

    @AfterEach
    void close() { client.close(); }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }

    private HttpRequest request(int seats, int seconds) {
        return HttpRequest.newBuilder(uri("/v1/reservations"))
                .timeout(Duration.ofSeconds(seconds))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key.toString())
                .header("X-Correlation-Id", correlation.toString())
                .POST(HttpRequest.BodyPublishers.ofString("{\"seats\":" + seats + "}")).build();
    }

    private HttpResponse<String> post(int seats) throws Exception {
        return client.send(request(seats, 5), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void timeoutAfterDecision() throws Exception {
        gate.hold.set(true);
        var pending = client.sendAsync(request(3, 3), HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(gate.decided.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> pending.get(6, TimeUnit.SECONDS))
                    .hasRootCauseInstanceOf(HttpTimeoutException.class);
            assertThat(inventory.available()).isEqualTo(2);
            var retry = post(3);
            assertThat(retry.statusCode()).isEqualTo(201);
            assertThat(retry.headers().firstValue("X-Correlation-Id")).contains(correlation.toString());
            var location = retry.headers().firstValue("Location").orElseThrow();
            var read = client.send(HttpRequest.newBuilder(uri(location))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(read.statusCode()).isEqualTo(200);
            assertThat(json.readTree(read.body())).isEqualTo(json.readTree(retry.body()));
            assertThat(inventory.available()).isEqualTo(2);
        } finally {
            gate.release.countDown();
        }
    }

    @Test
    void conflict() throws Exception {
        assertThat(post(2).statusCode()).isEqualTo(201);
        var duplicate = post(1);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(json.readTree(duplicate.body()).get("code").asText()).isEqualTo("key_reused");
        assertThat(inventory.available()).isEqualTo(3);
    }

    @Test
    void validation() throws Exception {
        assertThat(post(0).statusCode()).isEqualTo(400);
        assertThat(inventory.available()).isEqualTo(5);
    }

    @Test
    void additiveField() throws Exception {
        var body = post(1).body();
        assertThat(json.readValue(body, OldReader.class)).isEqualTo(new OldReader(key, 1, "held"));
        assertThatThrownBy(() -> json.readValue(body, StrictReader.class))
                .isInstanceOf(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class);
    }
}
```


## 11. Quick revision

| Requirement | Contract decision |
|---|---|
| Immediate answer | Bounded synchronous operation with unknown-outcome recovery |
| Deferred processing | Durable acceptance, operation ID and terminal state |
| Retried write | Stable scoped key, canonical input and stored result |
| Workflow investigation | Correlation ID plus trace and per-attempt metadata |
| JSON extension | Verify tolerant and strict readers |
| Protobuf evolution | Preserve field numbers, presence and semantic meaning |
| Message replay | Stable event identity, ordering scope and consumer deduplication |

**Interview takeaway.** “A timeout is a client observation. I design the contract so the caller can determine what happened without blindly repeating the effect. I test that contract with both the existing and proposed consumers.”

## 12. References

- [HTTP semantics](https://www.rfc-editor.org/rfc/rfc9110.html) and [Problem Details](https://www.rfc-editor.org/rfc/rfc9457.html) cover status codes, response semantics and structured errors.
- [gRPC core concepts](https://grpc.io/docs/what-is-grpc/core-concepts/), [deadlines](https://grpc.io/docs/guides/deadlines/) and [proto3 language guide](https://protobuf.dev/programming-guides/proto3/) cover RPC behavior and compatibility.
- [W3C Trace Context](https://www.w3.org/TR/trace-context/), [OpenAPI 3.1.1](https://spec.openapis.org/oas/v3.1.1.html) and [AsyncAPI 3.0](https://www.asyncapi.com/docs/reference/specification/v3.0.0) describe relevant wire contracts.
- [Java 25 HttpRequest.Builder](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpRequest.Builder.html) documents request timeout and header configuration.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · G01 — Architecture evolution and service boundaries](G01-architecture-evolution-and-service-boundaries.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G02 generated.** Next is [G03 — Discovery, gateways and configuration](G03-discovery-gateways-and-configuration.md) (P0).

**Verification.** Maven 3.9.9 clean verify on Temurin 25.0.5.1+2 passed four loopback HTTP tests with no failures, errors or skips. The tests reproduced a client timeout after a recorded decision, replay, conflicting input, validation and reader compatibility. No gRPC channel, durable store or message broker participated.
