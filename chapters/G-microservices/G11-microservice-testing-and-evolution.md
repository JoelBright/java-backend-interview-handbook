# G11 — Microservice testing and evolution

## 1. Metadata and learning objectives

Volume G · Microservices · P1 · Java 25 LTS · Spring Boot 3.5.16 · JUnit Jupiter · Testcontainers PostgreSQL.

Review E04 REST APIs, E05 persistence testing, G02 compatibility and G07 Kafka schemas. Build a consumer-driven interaction, verify a real provider with realistic persistence and virtualize a dependency. Use a deployment matrix, design a bounded chaos experiment and evolve schemas across mixed versions.

## 2. Executive overview

An inventory provider renames a field while deploying. A current consumer passes all its unit tests because it was written against the new shape. Old shipping replicas fail on the new provider. Later the shipping release is rolled back while the provider remains current. Which pairings were missed?

Compatibility is a claim about specific versions communicating across a boundary. Test the smallest boundary that proves each required behavior. Use fast consumer tests for decoding and decisions, provider verification for actual requests and responses, and representative persistence and full-path checks for the things mocks cannot establish.

## 3. Fundamentals

| Test | What it verifies | Typical limit |
|---|---|---|
| Consumer unit test | Request creation, deserialization and business handling | No proof the provider matches assumptions |
| Consumer-driven contract | Consumer interaction requirements checked against provider state | No complete provider correctness or performance claim |
| Component integration | Serialization, persistence, migrations or broker semantics with real components | Selected infrastructure and synthetic traffic |
| End-to-end | A critical business outcome across deployed components | Expensive diagnosis and setup, limited scenario breadth |
| Chaos experiment | A bounded failure hypothesis under controlled conditions | Results specific to the fault, workload and blast radius |

A consumer-driven contract captures requests the consumer sends and properties of responses it relies on. Version it with consumer build identity. Verify against the provider with deterministic provider states. Pact is one way to share interaction artifacts and verification results. Matching should permit unrelated additive fields and assert types, statuses and domain constraints the consumer actually uses. Avoid making every incidental JSON value a hard requirement.

Service virtualization substitutes a controlled dependency. It can reproduce a timeout, unusual response, slow chunk, malformed body or refusal without contacting a provider. Virtualization speed makes negative testing easy. It also risks drift. Use real provider verification against the same contract and periodically check unusual transport behavior with a suitable HTTP server rather than a request-factory mock.

Testcontainers runs disposable dependencies from known images. It can expose SQL constraints, query dialect, serialization or transaction behavior hidden by in-memory substitutes. Verify local Docker context, dedicated test endpoints, schema isolation and cleanup. Avoid persistent credentials and test execution against a developer's unrelated database.

## 4. Internal mechanics

### Interaction and rollout flow

```text
shipping consumer -> GET /stock/{sku} -> inventory controller -> inventory row
                        |                         |
       fixture responses for consumer rules      provider states with real SQL
                        +----- interaction evidence -----+
                                      |
                       deployment matrix by exact version
```

Assume shipping only needs an availability hint. Inventory stores SKU and nonnegative free count. A 200 carries SKU and integer available, including zero. A 404 means unknown SKU. A 503 means availability cannot be checked and follows a failure policy. Inventory adds a status field, derived from the count. Reserving actual stock still requires an authoritative conditional write. Using a read projection as a stock lock would introduce a different invariant.

Consider states P with four units, Q with zero and an absent SKU. Old consumer requires SKU and available. A new consumer may validate optional status when present. Both consume the new provider. A new consumer must also tolerate absence of status during provider rollout or rollback. Keeping the same types is insufficient if availability changes from units to packs or 404 becomes a fallthrough success.

### Schema and data evolution

For additive HTTP changes retain old semantics while both consumers exist. For removal or repricing introduce a version or parallel field, migrate clients and retire the old form only with usage evidence and a rollback plan. HTTP readers should tolerate irrelevant fields and reject ambiguous critical values. For message streams verify old retained writer/new reader compatibility as well as new writer/old reader where rolling deploy requires it. Match the registry's scope and transitive mode to replay requirements. Verify semantics separately.

Database changes often follow expand, migrate and contract. Expand with nullable or safely defaulted columns and indexes, deploy compatible code, backfill bounded batches, verify counts and reconcile writers, then tighten constraints and remove retired fields after the rollback window. If writes exist through old and new versions, define the source of truth and eliminate races. A fallback read cannot fix a lost dual write. Test down-level code on the expanded schema and rollback of application versions without depending on a destructive schema downgrade.

### Chaos and test fidelity

Define a steady-state observable such as successful checkout ratio and bounded pending order age. Form a hypothesis about a particular fault, for example temporarily disconnect the synthetic inventory endpoint while order creation remains observable. Bound duration and scope. Set automatic abort conditions, remove the fault and check recovery, including replay and queue drain. A controlled local experiment can validate mechanics and tests. Production fault injection requires its own approval, ownership and safeguards.

Distinguish network faults before dispatch from lost responses after commit. A fake 503 shows status handling. It cannot show timeout behavior after a real partial write. Add specialized tests for that contract if the system relies on it. Reproducible integration tests favor isolated fixture state, deterministic failure injection, bounded waits and explicit checks of side effects.

## 5. Implementation

### Minimal interaction contract

```text
given SKU P exists with free=4
when GET /stock/P
then 200 with sku=P and integer available=4

given SKU Q exists with free=0
then GET /stock/Q returns available=0
given SKU is absent
then the provider returns 404
```

The runnable example encodes interaction expectations in tests. It does not depend on a Pact Broker or an online registry. In deployments with independent teams publish versioned artifacts and verify the deployed version matrix in CI. Keep provider state setup internal to tests.

### Executable inventory example

Run using Maven on Java 25 and a local disposable PostgreSQL container. The provider integration binds an ephemeral loopback port and gives the application a Testcontainers JDBC URL. Keep the test process free of external Spring configuration overrides. The consumer tests use MockRestServiceServer with synthetic domain names and intercept calls locally. Expect three tests to pass.

```shell
mvn -f examples/G11-microservice-testing-and-evolution/pom.xml clean verify
```

#### [pom.xml](../../examples/G11-microservice-testing-and-evolution/pom.xml)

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
    <artifactId>g11-contract</artifactId>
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
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.postgresql</groupId>
            <artifactId>postgresql</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.testcontainers</groupId>
            <artifactId>postgresql</artifactId>
            <scope>test</scope>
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

#### [src/main/java/handbook/contract/InventoryApi.java](../../examples/G11-microservice-testing-and-evolution/src/main/java/handbook/contract/InventoryApi.java)

```java
package handbook.contract;

import java.util.Map;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication
class InventoryApi {}

@RestController
class InventoryController {
    private final JdbcTemplate db;
    InventoryController(JdbcTemplate db) { this.db = db; }

    @GetMapping("/stock/{sku}")
    ResponseEntity<Map<String,Object>> stock(@PathVariable String sku) {
        return db.query("select free from inventory where sku=?", (rs, n) -> rs.getInt(1), sku)
            .stream().findFirst()
            .map(free -> ResponseEntity.ok(Map.<String,Object>of("sku", sku,
                "available", free, "status", free > 0 ? "IN_STOCK" : "SOLD_OUT")))
            .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
```

#### [src/main/java/handbook/contract/StockConsumer.java](../../examples/G11-microservice-testing-and-evolution/src/main/java/handbook/contract/StockConsumer.java)

```java
package handbook.contract;

import java.util.OptionalInt;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.client.*;

final class StockConsumer {
    private final RestClient client;
    private final boolean checksStatus;

    StockConsumer(RestClient client, boolean checksStatus) {
        this.client = client;
        this.checksStatus = checksStatus;
    }

    OptionalInt available(String sku) {
        try {
            var json = client.get().uri("/stock/{sku}", sku).retrieve().body(JsonNode.class);
            if (json == null || !json.path("sku").asText("").equals(sku))
                throw new IllegalArgumentException("wrong identity");
            var quantity = json.path("available");
            if (!quantity.isIntegralNumber() || !quantity.canConvertToInt() || quantity.intValue() < 0)
                throw new IllegalArgumentException("invalid stock count");
            int units = quantity.intValue();
            if (checksStatus && json.has("status")
                    && !json.path("status").asText("").equals(units == 0 ? "SOLD_OUT" : "IN_STOCK"))
                throw new IllegalArgumentException("stock status disagrees");
            return OptionalInt.of(units);
        } catch (HttpClientErrorException.NotFound missing) {
            return OptionalInt.empty();
        }
    }
}
```

#### [src/test/java/handbook/contract/ProviderContractTest.java](../../examples/G11-microservice-testing-and-evolution/src/test/java/handbook/contract/ProviderContractTest.java)

```java
package handbook.contract;

import java.util.OptionalInt;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes=InventoryApi.class, webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"server.address=127.0.0.1",
        "spring.datasource.url=jdbc:tc:postgresql:17-bookworm:///contract",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"})
class ProviderContractTest {
    @Autowired JdbcTemplate db;
    @LocalServerPort int port;

    @BeforeEach void fixture() {
        db.execute("create table inventory (sku text primary key, free integer not null check (free>=0))");
        db.update("insert into inventory values ('P',4),('Q',0)");
    }

    @Test void bothConsumersVerifyCurrentProvider() {
        var client = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
        for (boolean current : new boolean[]{false,true}) {
            var consumer = new StockConsumer(client, current);
            assertEquals(OptionalInt.of(4), consumer.available("P"));
            assertEquals(OptionalInt.of(0), consumer.available("Q"));
            assertEquals(OptionalInt.empty(), consumer.available("unknown"));
        }
    }
}
```

## 6. Alternatives and trade-offs

| Choice | Strength | Cost |
|---|---|---|
| Hand-written interaction fixtures | Simple local feedback and no shared infrastructure | Evidence distribution across teams requires additional work |
| Pact-style verified artifacts | Explicit consumer/provider versions, sharing and deployment queries | Artifact ownership, provider states and lifecycle |
| Full API schema integration | Broad structural coverage | Consumer semantic reliance can remain invisible |
| Real containerized dependency | Validates dialect, migrations and constraints | Startup, resource usage and platform dependencies |
| Virtual dependency | Fast, deterministic fault cases | Behavior may diverge from a real service |
| Critical journey test | Verifies wiring and business completion | Setup cost and less precise fault localization |

Use behavior-based matchers for the contract, real infrastructure for boundaries that carry correctness and a small critical system suite after assembly. Verify integrations at the lowest boundary that exposes the real failure mechanism.

## 7. Production considerations

Record immutable build identifiers for deployed instances and associate provider verification with exact versions. Include active and rollback candidates in the compatibility matrix, plus planned deploy order. Rehearse canary and rollback with expanded schemas. Track known callers via client identity and telemetry, including low-volume batch jobs that might otherwise disappear from short observation windows.

Deterministic fixtures should initialize only isolated resources. Use unique databases or test schemas as appropriate, predictable fake data, injected clocks and bounded polling. Failure evidence should include application and container logs, versions and a reproducible command. Use targeted retries to investigate flakes. Treat an unexplained pass on rerun as a defect in evidence, not a reason to accept intermittent failures.

Test authorization and failure degrades explicitly. Verify status, headers, body decisions and durable effects. Check actual completion after async deadlines. Keep versioned schemas, provider states and test examples reviewable alongside code. Use CI gates that distinguish unavailable infrastructure from a contract break. A skipped integration suite cannot verify a release.

## 8. Interview questions and answers

1. **What is consumer-driven testing?** Consumers capture assumptions their calls rely on, then providers verify that behavior with meaningful provider states and exact version evidence.
2. **Why not assert the entire JSON exactly?** Incidental values and harmless additions can fail unnecessarily. Assert precise semantics for consumed fields and allow irrelevant changes.
3. **When is Testcontainers important?** When dialect, transaction behavior, migrations or real broker semantics matter. An in-memory fake may hide those boundaries.
4. **What is virtualized in the lab?** The consumer's request factory receives prescribed responses locally. A separate test runs the real HTTP provider and PostgreSQL.
5. **How is a 503 different from absent stock?** A 503 gives no reliable inventory result. A 404 under the contract identifies an unknown SKU. Zero represents known stock depletion.
6. **What pairings are needed during rollout?** Verify old consumer/new provider, new consumer/old provider and new/new where either side can move first. Retain evidence for rollback pairings.
7. **Does schema compatibility guarantee deployment safety?** It tests structural rules. Invariants such as units, defaults, ordering and temporal effects need behavior checks.
8. **How would you test an asynchronous consumer?** Publish controlled inputs, observe durable effects with bounded waiting, inspect committed progress and repeat relevant crash or duplicate cases.
9. **What is the hypothesis in a chaos test?** A measurable business behavior expected under a specified fault, with scope, stop conditions and recovery criteria.
10. **What if you cannot reproduce provider behavior in a stub?** Use the real provider for that boundary or a narrower faithful test tool. Keep the stub for the consumer scenarios it can represent.

## 9. Production scenarios

### New server returns an enum unknown to old clients

Inspect how clients parse and use the field. A new optional field may be ignored, while an unexpected value in an existing required enum can break deserialization. Roll back or feature gate the producer change, add tolerant handling only where business semantics allow it and redeploy readers ahead of the new value. Retest historical and new writers.

### Contract suite passes but database upgrade fails

Check whether the provider state bypassed the real persistence mapping. Run migrations from realistic prior state in a disposable matching database. Include restricted privileges, defaults, constraint validation and mixed-version reads and writes. Verify the actual production migration plan and application rollback on expanded state.

### A stub says retry succeeds but test orders double

Recreate a committed effect with a lost response. A 503 before dispatch and loss after commit need distinct fixtures. Assert durable operation identity and exactly one intended effect after retry. Virtual delays alone cannot prove server-side state.

### Chaos test alarms keep paging after the fault is removed

Inspect actual recovery, not only fault shutdown. Queues, retries and exhausted pools can persist. Halt the experiment, prioritize current traffic and drain bounded old work. Record recovery duration and missing stop conditions. Add a next-run check for both normal traffic and backlog.

## 10. Solved problems

### 1. Construct the stock rollout matrix

Input old provider emits {sku:P, available:4}. New provider adds status IN_STOCK. Old consumer requires identity and count. New consumer validates optional status.

| | Old provider | New provider |
|---|---|---|
| Old consumer | Baseline | New provider integration |
| New consumer | Virtual old shape | New provider integration |

Check the old baseline from prior evidence or retain that fixture. If the new consumer requires status immediately, it fails with the old provider. Make status optional with a defined count fallback during the transition. Test zero, absent, contradictory status, malformed count and transient service failure before making it mandatory in a later version. The supplied fixtures check the positive pairings and key malformed/unavailable cases. For m consumer and n provider builds a full matrix has O(mn) pairings. Choose the required subset from actual deployed versions and rollout plans.

### 2. Plan a reversible representation change

Inventory reports units as an integer. The provider wants to sell by pack and introduce unitsPerPack. Keep available in units. Add a separately named pack field under a clear rounding and partial-pack policy. For 10 units at 4 per pack, two full packs and two units remain. The old consumer still reads 10. New code must distinguish missing pack metadata from zero packs. A value of zero or negative pack size is invalid.

Backfill metadata, verify sample conversions and deploy readers that preserve old semantics before they depend on new fields. During rollback keep the expanded data model. Test totals under mixed writes and compare old and new representations. Conversion is constant per row with fixed-width nonnegative integers. A full backfill is O(n) with bounded batch memory and idempotent progress.

### 3. Distinguish provider outage from missing stock

Input is an HTTP 503 followed by a 404 for different controlled requests. A correct consumer propagates the transient server error and maps known absence according to the API. Turning both into empty falsely reports that inventory has no SKU. The virtual harness also sends a string where the business contract requires an integer and checks rejection before using it.

For a bounded chaos extension, repeat availability queries to a test dependency, fault only that route and assert failures are classified and admission remains bounded. Disable the fault and verify valid requests recover within the case deadline. Test that unknown SKU remains distinct before and after recovery. This extension is a design. The test below injects deterministic response failures without changing networking.

#### [src/test/java/handbook/contract/ConsumerCompatibilityTest.java](../../examples/G11-microservice-testing-and-evolution/src/test/java/handbook/contract/ConsumerCompatibilityTest.java)

```java
package handbook.contract;

import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ConsumerCompatibilityTest {
    @Test void currentConsumerWorksWithPreviousProvider() {
        var builder = RestClient.builder().baseUrl("https://stock.example.invalid");
        var mock = MockRestServiceServer.bindTo(builder).build();
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withSuccess("{\"sku\":\"P\",\"available\":4}", MediaType.APPLICATION_JSON));
        assertEquals(OptionalInt.of(4), new StockConsumer(builder.build(), true).available("P"));
        mock.verify();
    }

    @Test void incompatibleDataAndServiceFailureRemainVisible() {
        var builder = RestClient.builder().baseUrl("https://stock.example.invalid");
        var mock = MockRestServiceServer.bindTo(builder).build();
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withSuccess("{\"sku\":\"P\",\"available\":\"4\"}", MediaType.APPLICATION_JSON));
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var consumer = new StockConsumer(builder.build(), true);
        assertThrows(IllegalArgumentException.class, () -> consumer.available("P"));
        assertThrows(HttpServerErrorException.ServiceUnavailable.class, () -> consumer.available("P"));
        mock.verify();
    }
}
```



## 11. Quick revision

- Verify what a consumer actually requires against provider states.
- Use both real integrations and controlled negative responses.
- Gate releases on deployed and rollback version combinations.
- Preserve semantic meaning through additive changes and migrations.
- Keep failure experiments bounded and measure recovery as well as disruption.
- Test effects across the boundary that owns them.

## 12. References

- [Pact consumer-driven contract documentation](https://docs.pact.io/)
- [Pact deployment compatibility matrix](https://docs.pact.io/pact_broker/can_i_deploy)
- [Testcontainers PostgreSQL module](https://java.testcontainers.org/modules/databases/postgres/)
- [WireMock fault simulation](https://wiremock.org/docs/simulating-faults/)
- [Schema compatibility modes](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html)
- [Principles of Chaos Engineering](https://principlesofchaos.org/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G10 — Observability and incident response](G10-observability-and-incident-response.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G11 generated.** Next is [G12 — Scaling and reliability engineering](G12-scaling-and-reliability-engineering.md) (P1).

**Verification.** Maven clean verify on Java 25 passed three tests with zero failures, errors or skips. Both consumers used the current HTTP provider on loopback backed by a disposable PostgreSQL 17 container. Virtual fixtures checked the prior response shape, malformed stock and a 503. Pact publication, schema registry and chaos deployment remain design examples.
