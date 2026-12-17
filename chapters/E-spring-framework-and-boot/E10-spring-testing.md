# E10 — Spring testing

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Background** · E04 on MVC, E05 on database effects and E06 on transaction ownership.
- **Stack** · Boot 3.5.16, Spring Framework 6.2.19, JUnit Jupiter 5.12.2, Mockito 5.17.0, Testcontainers 1.21.4 and PostgreSQL 17.
- **Goals** · Select the smallest test boundary that can expose a given defect, exercise one contract through two adapters, prove rollback behavior and build a repeatable integration fixture.

[Test boundaries](#3-fundamentals) · [Run the project](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A reservation service accepts a reference and a party size. The first request should return 201. The same reference must return 409 without overwriting the first reservation. A mock configured to return true followed by false makes the controller test pass even if the production database allows duplicates.

Which part has actually been verified? The controller can translate two service outcomes. The storage implementation still has to produce those outcomes for the right reason. A useful test suite has explicit answers to three questions.

1. Which defect should break this test?
2. Which components must be real for the defect to be observable?
3. What evidence survives after the operation finishes?

The lab runs the same HTTP expectations against a web slice and a real server. It then inspects the database and demonstrates why a test transaction can leave committed data behind.

## 3. Fundamentals

### Use a boundary that can expose the defect

| Risk | Suitable first test | Evidence still missing |
|---|---|---|
| Seat limit off by one | Plain JUnit parameterized test | Web binding and SQL constraints |
| Invalid JSON reaches the service | MVC slice with a mocked collaborator | Container-level parsing and real storage |
| Wrong PostgreSQL upsert behavior | JDBC integration test against PostgreSQL | HTTP response mapping |
| Required bean missing | Focused context test or complete startup | Actual request execution |
| Two clients observe different JSON shapes | Provider contract test with consumer expectations | Live network routing and deployment compatibility |
| Server commits despite test rollback | Real HTTP plus independent database observation | Failure under concurrent production load |

A test using Spring can still have a narrow boundary. A test using no Spring can be an integration test when it calls a real database or remote adapter. Describe the concrete components instead of arguing about labels.

### JUnit 5 execution model

JUnit Platform discovers and runs tests through engines. Jupiter supplies the programming model used here. The usual lifecycle creates a new test instance per test method invocation. A parameterized method contributes a separate invocation per input. State in a cached Spring context, static fields, external databases or shared files can outlive that instance.

- Use `@BeforeEach` for fresh per-test fixtures and `@AfterEach` for scoped cleanup. Make cleanup safe when setup or assertions fail partway through.
- A nested test group can organize related cases. Parameterized tests help when the invariant is the same across several boundaries. Prefer named cases when each failure has different semantics.
- A Jupiter extension can participate in lifecycle callbacks and parameter resolution. MockitoExtension initializes mock fields and supports strict stubbing. Spring's test extension bridges the TestContext framework and Jupiter.
- Assertions should distinguish relevant failures. A broad assertion that any exception occurred can pass on a wiring error before the intended guard executes.
- Avoid preemptive thread-switching timeouts around test-managed transactional work. The new thread can lose the transaction association. Use bounded underlying operations and know which thread executes the callback.

### Test doubles and what they prove

A stub supplies a predetermined answer. A mock can also verify interactions. A fake has a working simplified implementation, such as an in-memory store. A spy delegates to a real object unless a method is stubbed. Calling a real method accidentally while configuring a spy can have side effects.

`@Mock` supplies a Mockito object to a plain test. It does not install anything in an application context. `@MockitoBean` in Framework 6.2 can replace or supply a context bean. Boot's older `@MockBean` is deprecated on this baseline. Use a qualifier or explicit bean name when several candidates share a type. Replacing a transaction-proxied service also removes a behavior that the test can no longer establish.

Focus interactions on externally meaningful obligations. In the example, an invalid party must never reach persistence. Verifying the number of times an internal normalization helper ran would make a harmless refactor fail.

### Spring test slices

| Annotation | Typical selection | Caution |
|---|---|---|
| `@WebMvcTest` | MVC controllers, binding, converters, advice, relevant filters and MockMvc | Explicitly supply missing collaborators. Security can affect status before controller execution. |
| `@DataJpaTest` | Entities, repository infrastructure and persistence context | Test-managed transactions and database replacement can hide production behavior |
| `@JdbcTest` | JDBC infrastructure and JdbcTemplate | Import the repository implementation when outside the slice |
| `@JsonTest` | JSON mapping with configured components | Does not establish MVC negotiation or HTTP headers |
| `@SpringBootTest` | Application bootstrap and broad integration | The default mock web environment does not listen on a port |

For a persistence slice that must run against a specific database, check Boot's test database replacement behavior and use `@AutoConfigureTestDatabase(replace = NONE)` where necessary. Assert the actual database product when dialect differences matter. For JPA, flush to expose deferred SQL and clear or open a fresh transaction to avoid reading the same managed instance. E05 shows why a flush alone cannot prove commit.

## 4. Internal mechanics

### Two ways to exercise the same HTTP contract

```mermaid
flowchart TD
    A[JUnit contract method] --> B[MockMvc adapter]
    A --> C[JDK HTTP adapter]
    B --> D[DispatcherServlet and controller]
    D --> E[Mocked Booking]
    C --> F[Loopback Tomcat]
    F --> G[DispatcherServlet and controller]
    G --> H[Transactional Booking proxy]
    H --> I[PostgresStore and PostgreSQL]
```

MockMvc uses Spring MVC's dispatch infrastructure with mock servlet request and response objects. Filters and registered advice can participate without a real listening socket. Directly calling the controller method exercises neither servlet binding nor filter execution. A standalone MockMvc setup can be useful for a targeted controller but can miss configuration that the real application registers.

The second adapter uses `@SpringBootTest(webEnvironment = RANDOM_PORT)`. Boot starts a real embedded server on an available port and injects it into the test. A JDK HTTP client sends JSON over loopback. Request processing on a server worker enters a real transaction proxy. DTO serialization and insert outcomes therefore participate in the same request path.

### Test-managed transactions

```text
JUnit thread, test transaction T1
  invoke injected Booking -> REQUIRED joins T1 -> insert LOCAL
  POST over loopback -----------------------------------+
                                                        |
Tomcat worker, service transaction T2                    |
  controller -> Booking proxy -> insert HTTP -> commit <-+
JUnit thread
  end T1 with rollback
  independent SELECT sees zero LOCAL rows and one HTTP row
```

A real HTTP request does not transmit Spring's thread-bound JDBC transaction. A directly injected synchronous service can join it. A REQUIRES_NEW method can commit separately even on the same thread. MockMvc synchronous execution often stays on the test thread, while async dispatch and application executors can introduce additional boundaries.

The fixture uses different keys for T1 and T2. If both tried to insert the same unique key, T2 could wait for T1 to finish while T1 waits for the HTTP response. A test intending to demonstrate rollback would then be measuring a lock wait.

### Context caching and container lifetime

The Spring TestContext framework caches compatible application contexts in the same process. Its cache key reflects configuration classes, profiles, properties, customizers including bean overrides and other context settings. Excessive variations or repeated JVM forks reduce reuse. A singleton mock and a database have independent lifetimes even when a test class instance is new.

Use `@DirtiesContext` only when the changed context truly must be replaced. It can trigger expensive startup and cannot generally undo a committed external database change. Prefer narrow cleanup and immutable fixtures. For container-managed connections ensure the database lifetime covers the context that cached them. A stale pool pointing to an already stopped container is a common suite-only failure.

The project uses a Testcontainers JDBC URL and a test-only driver. A database connection starts a matching disposable container. Boot's service connections are another option when using typed containers. Dynamic property registration is useful for values a service connection does not supply. Keep creation, configuration and cleanup under a clear lifecycle owner.

### What a contract test means here

The contract specifies consumer-visible behavior for a known initial state, a request and a response. It checks status, JSON media type and the two fields the consumer uses. It allows additional fields and ignores property order. A consumer that rejects unknown fields needs a stricter compatibility policy.

The example uses a shared Java interface with Jupiter default test methods. The transport adapters implement `post`. The same expectations run twice. This is a local executable API contract. A cross-team consumer-driven workflow also needs independently owned expectations, artifact versioning, provider verification and compatibility checks in release pipelines. Sharing the provider's DTO class with every consumer test could allow both sides to drift together.

## 5. Implementation

### Minimal unit test

Illustrative Jupiter test using an inline Store implementation whose only operation would fail the test. The full suite below uses Mockito for explicit verification.

```java
@Test
void zeroSeatsNeverReachesStorage() {
    Booking booking = new Booking((ref, seats) -> {
        throw new AssertionError("unexpected insert");
    });
    assertThrows(IllegalArgumentException.class, () -> booking.reserve("TEAM", 0));
}
```

The annotation on `Booking.reserve` has no transaction interceptor in this plain construction. This is intentional for the guard. The full server test exercises transactional behavior.

### Run the reservation project

Use [the Maven lab](../../examples/E10-spring-testing/) with Maven on JDK 25. The unit and MVC cases can run without Docker. Full verification needs local Docker and a disposable PostgreSQL database. Leave the test URL intact and disable external datasource overrides. The schema and fixture cleanup are test-only.

```shell
mvn -v
mvn -f examples/E10-spring-testing/pom.xml "-Dtest=BookingTest,BookingSliceTest" test
mvn -f examples/E10-spring-testing/pom.xml clean verify
```

The full suite should report 4 unit invocations, 3 slice tests and 4 server tests. Each class ends in Test so Surefire discovers it. A class ending in IT can require a configured integration-test runner. Always inspect the test counts before accepting a successful build.

| Precondition | Input | Result |
|---|---|---|
| TEAM absent | POST /reservations with reference TEAM and 1 seat | 201 and outcome reserved |
| TEAM present | Same request again | 409 and outcome duplicate |
| Any | Party of 7 | 400 |
| Any | Malformed JSON in the slice | 400 and no service interaction |

The example deliberately treats a duplicate as a conflict. A production idempotency contract might instead replay the original response after verifying the request fingerprint. Reference syntax is checked at the HTTP boundary. Other callers would need equivalent validation. Synthetic data, loopback and an isolated database keep the tests independent of external accounts.

### Java 25 and Mockito

The test resources select Mockito's subclass mock maker for mockable interfaces and open classes. It cannot mock a final class using subclassing. The first run still reported dynamic agent attachment during test infrastructure initialization. The final build declares Mockito as a Surefire JVM startup agent and uses the version managed by the Boot parent. It assumes a standard Maven local repository layout. Preserve any additional JVM agent options when integrating with coverage tooling. The agent belongs only in test configuration.

### Complete build and application

#### [pom.xml](../../examples/E10-spring-testing/pom.xml)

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
    <artifactId>e10-reservations</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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
        </dependency>
    </dependencies>
    <build>
        <plugins>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-surefire-plugin</artifactId>
                <configuration>
                    <argLine>"-javaagent:${settings.localRepository}/org/mockito/mockito-core/${mockito.version}/mockito-core-${mockito.version}.jar"</argLine>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

#### [src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker](../../examples/E10-spring-testing/src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker)

```text
mock-maker-subclass
```

#### [src/test/resources/application.properties](../../examples/E10-spring-testing/src/test/resources/application.properties)

```properties
server.address=127.0.0.1
spring.datasource.url=jdbc:tc:postgresql:17-bookworm:///reservations
spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver
spring.sql.init.mode=always
```

#### [src/test/resources/schema.sql](../../examples/E10-spring-testing/src/test/resources/schema.sql)

```sql
create table reservations (
    reference varchar(32) primary key,
    seats integer not null check (seats between 1 and 6)
);
```

#### [src/main/java/handbook/reservations/BookingApp.java](../../examples/E10-spring-testing/src/main/java/handbook/reservations/BookingApp.java)

```java
package handbook.reservations;

import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BookingApp {}
```

#### [src/main/java/handbook/reservations/Store.java](../../examples/E10-spring-testing/src/main/java/handbook/reservations/Store.java)

```java
package handbook.reservations;

public interface Store {
    boolean insert(String reference, int seats);
}
```

#### [src/main/java/handbook/reservations/PostgresStore.java](../../examples/E10-spring-testing/src/main/java/handbook/reservations/PostgresStore.java)

```java
package handbook.reservations;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PostgresStore implements Store {
    private final JdbcTemplate db;

    public PostgresStore(JdbcTemplate db) { this.db = db; }

    @Override
    public boolean insert(String reference, int seats) {
        return db.update("""
                insert into reservations(reference, seats) values (?, ?)
                on conflict (reference) do nothing
                """, reference, seats) == 1;
    }
}
```

#### [src/main/java/handbook/reservations/Booking.java](../../examples/E10-spring-testing/src/main/java/handbook/reservations/Booking.java)

```java
package handbook.reservations;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Booking {
    private final Store store;

    public Booking(Store store) { this.store = store; }

    @Transactional
    public boolean reserve(String reference, int seats) {
        if (seats < 1 || seats > 6) throw new IllegalArgumentException("invalid party");
        return store.insert(reference, seats);
    }
}
```

#### [src/main/java/handbook/reservations/BookingApi.java](../../examples/E10-spring-testing/src/main/java/handbook/reservations/BookingApi.java)

```java
package handbook.reservations;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class BookingApi {
    public record Request(@NotNull @Pattern(regexp = "[A-Z0-9-]{1,32}") String reference,
                          @Min(1) @Max(6) int seats) {}
    public record Result(String reference, String outcome) {}
    private final Booking service;

    public BookingApi(Booking service) { this.service = service; }

    @PostMapping(value = "/reservations", consumes = "application/json")
    public ResponseEntity<Result> create(@Valid @RequestBody Request input) {
        boolean created = service.reserve(input.reference(), input.seats());
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.CONFLICT)
                .body(new Result(input.reference(), created ? "reserved" : "duplicate"));
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Benefit | Cost or limit |
|---|---|---|
| Pure unit with a mock | Fast control over rare outcomes | Cannot catch SQL or configuration errors |
| In-memory fake | Exercises a coherent state machine across several calls | May diverge from real concurrency and constraint semantics |
| MVC slice | Exercises request mapping and JSON cheaply | The service result is often stipulated by the test |
| Embedded substitute database | Fast local setup for portable behavior | Vendor-specific syntax, types and locking can differ |
| Testcontainers PostgreSQL | Real constraint, driver and transaction behavior | Docker availability, image startup and isolation discipline |
| Full HTTP plus dependencies | Assembles the most relevant components together | Failures can originate in many layers and cost more to localize |
| Published consumer contracts | Separate teams can verify compatibility without deploying together | Requires shared governance of expectations and provider states |

Use the least expensive test that would fail if a given behavior broke. Add a smaller number of integrated paths to ensure that separately tested components compose correctly. Avoid requiring an arbitrary ratio of test styles. A repository containing important SQL deserves database tests even if its Java code is short.

## 7. Production considerations

### Prevent a green build from concealing a defect

- Compare Surefire and Failsafe discovery with the expected test inventory. Inspect skipped and aborted tests, profile conditions and CI filters. A container test skipped when Docker is unavailable is missing evidence.
- Ensure migration scripts create the same constraints and indexes used in production. The lab uses a small schema script so the invariants are visible. A deployment pipeline should also exercise its real migration history.
- Keep request and response expectations independent of production serialization helpers when testing compatibility. Literal JSON can catch renamed fields that a shared DTO would silently adopt.
- For security tests distinguish authenticated fixtures from credential processing. E07 shows what a mock principal bypasses.
- Before trusting a fault test, reason about its sensitivity. Removing the seat guard should fail the unit test. Changing the controller status should fail both contracts. Replacing the no-op conflict behavior with an overwrite should fail the first-write assertion.

### Isolation and repeatability

The database fixture deletes only known synthetic keys after each server case and explicitly ends an active test transaction before cleanup. Its fixed keys assume sequential execution in a disposable database. For parallel testing allocate isolated schemas or unique per-test key namespaces and clean only a test's own data. Never direct this suite at an existing shared database.

For asynchronous code, coordinate observable state with latches, completion signals or bounded polling. A fixed sleep both increases suite time and hides nondeterminism. Separate wall-clock time from business time with an injected Clock for expiry and calendar rules. Keep real timeouts on network and database operations. Log the seed when randomized generation finds a failure.

### Keep build evidence usable

Report the toolchain, database image, discovered counts and precise failure cause. A mutable major-version image can change its patch across runs. Pin an approved digest when reproduction requires the same image. Sanitize logs and reports, including request payloads and configuration dumps. Keep test credentials synthetic. Rerun failing cases in isolation to locate state leaks, then rerun the suite together before accepting the correction.

## 8. Interview questions and answers

### 1. How do you decide between a unit test and an integration test?

I name the failure first. A wrong seat limit is observable without Spring. An ignored transaction annotation requires a managed proxy. A database-specific conflict rule requires the actual dialect. Then I choose the smallest environment that exercises the behavior and one integrated path for wiring.

### 2. How do @Mock and @MockitoBean differ?

A Mockito mock can be passed directly into a constructor. A context override changes which object Spring injects into other beans. In an MVC slice I supply the missing business service through a context mock. In the full HTTP case I leave the real service in place so its proxy and SQL execute.

### 3. What does MockMvc exercise?

It dispatches a simulated servlet request through MVC infrastructure such as argument resolution, conversion, validation and exception handling. Registered filters can participate. It does not establish a real socket, connector configuration, TLS negotiation or proxy routing. Those need a different test.

### 4. Can a full application test avoid starting a real server?

Yes. The default SpringBootTest web environment can create a mock web context. I use RANDOM_PORT when actual HTTP, connector behavior or a separate server execution thread matters. I obtain the port from the test environment and avoid fixed-port conflicts.

### 5. Why did data survive a transactional integration test?

Test-managed rollback affects participating work in the test transaction. HTTP, independent propagation and asynchronous execution can commit elsewhere. In this example the test rolls back LOCAL while HTTP persists. Cleanup must explicitly cover any separately committed fixture data.

### 6. When can a JPA test give a false positive?

A managed entity can appear updated before the database checks a constraint. I flush to surface SQL and clear the context to avoid reading the original Java instance. To prove committed visibility I end the transaction and read through a fresh one. Deferred checks can still fail at commit.

### 7. What makes a mock-based test brittle?

Verifying every internal call turns the implementation into the contract. I assert returned state and meaningful interactions such as no write on validation failure. If the behavior depends on a database constraint, I test the constraint rather than encoding its entire behavior in a mock.

### 8. Why does a test pass alone but fail with the suite?

Candidates include shared database keys, static state, context reuse, mutable mocks, clocks and container lifecycle mismatches. I run the failing class with its predecessor, inspect test order and isolate fixtures. I use context eviction only for state that cannot safely be restored.

### 9. What does Testcontainers add over a substitute database?

The same engine family can execute the production dialect, unique constraints and relevant transaction semantics. The container still has its own configuration, resources and data distribution. It establishes specific functional behavior without reproducing production throughput, failover or network conditions.

### 10. What is the purpose of contract testing?

Consumers depend on a small observable agreement. A contract makes the agreed request, provider state and response executable. A provider build can detect a breaking change before coordinated deployment. Operational wiring, authentication infrastructure and business end-to-end flows still deserve their own checks.

## 9. Production scenarios

### A. A provider silently renames outcome to state

If the same DTO compiled into the test client changes too, the test may pass. Preserve the consumer's expected field names in an independent fixture. Verify both accepted and duplicate results. Restore the old field for a migration window or introduce a compatible version. Coordinate removal only when supported consumers have moved.

### B. A developer adds a second transactional writer

Assume an independent audit transaction now commits even when the booking rolls back. Reproduce with a failed booking and query the audit table outside the test transaction. Decide whether it records an attempt or an accepted booking. Assert the intended outcome and clean committed audit fixtures explicitly. Do not hide the behavior by mocking the writer in the only integration test.

### C. Parallel CI jobs randomly report duplicate reservations

Trace database name, reference scope and execution order. A reused database with a fixed TEAM key can allow one test to delete another's data. Allocate a distinct database or schema per worker, use per-test identifiers and scope cleanup. Re-execute parallel workers with the same seed and check for stranded rows.

### D. A pipeline reports success in seconds after a test rename

Check the discovered test list and Maven lifecycle. A renamed integration test might no longer match the active runner. Configure an integration phase with Failsafe if using IT names and execute verify. Require the expected suite inventory in CI. Record a missing Docker runtime as a validation blocker rather than silently treating the suite as passed.

## 10. Solved problems

### Problem 1 — Prevent invalid commands from reaching storage

**Input.** Party sizes −1, 0 and 7 must fail. A six-seat command is valid. The store can accept the first call and reject the second.

**Solution.** `BookingTest` uses the Jupiter Mockito extension. Each invalid value must raise IllegalArgumentException with no interaction. The valid case configures two store outcomes and checks both the service result and the arguments. These four invocations isolate the guard and result forwarding. A mocked store cannot establish actual uniqueness.

### Problem 2 — Make the HTTP agreement executable twice

**Input.** TEAM is absent. Submit the same JSON twice, then in an independent case submit an invalid party size.

**Solution.** `ReservationContract` defines two default Jupiter tests over a transport adapter. `BookingSliceTest` initializes the expected service results before invoking the common success case. The inherited invalid case runs without the stub. A separate malformed JSON case checks that the method was never called. The full-server adapter reuses both common tests without stubbing the service.

Compare fields by name rather than serialized text order. An absent outcome fails because the expected value is nonempty. The invalid case checks only status. If a consumer relies on a specific error schema, extend the shared contract and implement a stable error body before claiming coverage.

### Problem 3 — Prove which transaction owns a row

**Input.** Insert LOCAL with the service, then HTTP through the loopback endpoint. Roll back the test transaction.

**Solution.** `differentTransactions` first confirms the direct insert is visible to its own transaction. The HTTP call waits for the separate service transaction to finish. Explicitly end the test transaction and query again. Expected counts are LOCAL zero and HTTP one. Cleanup ends any remaining active test transaction if an earlier assertion failed.

The test requires a pool that can supply the server connection while the test holds one. A single connection can cause starvation and obscure the intended observation.

### Problem 4 — Catch a conflict handler that overwrites data

**Input.** Reserve two seats under TEAM and attempt to replace them with four using the same reference.

**Solution.** `firstWriteWins` checks true followed by false, then exactly one stored row and a seat count of two. Row count alone cannot distinguish DO NOTHING from an upsert that silently replaces the first value. The primary key arbitrates conflicts in PostgreSQL. This sequential exercise does not measure contention. For a race test, use two independent transactions, coordinate their start, bound waits and verify that the surviving value belongs to the successful writer.

### Complete test listings

#### [src/test/java/handbook/reservations/BookingTest.java](../../examples/E10-spring-testing/src/test/java/handbook/reservations/BookingTest.java)

```java
package handbook.reservations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingTest {
    @Mock Store store;

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 7})
    void invalid(int seats) {
        assertThatThrownBy(() -> new Booking(store).reserve("TEAM", seats))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store);
    }

    @Test
    void forwardsResult() {
        when(store.insert("TEAM", 6)).thenReturn(true, false);
        var service = new Booking(store);
        assertThat(service.reserve("TEAM", 6)).isTrue();
        assertThat(service.reserve("TEAM", 6)).isFalse();
        verify(store, times(2)).insert("TEAM", 6);
    }
}
```

#### [src/test/java/handbook/reservations/ReservationContract.java](../../examples/E10-spring-testing/src/test/java/handbook/reservations/ReservationContract.java)

```java
package handbook.reservations;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

interface ReservationContract {
    record Reply(int status, String contentType, String body) {}
    Reply post(String json) throws Exception;

    private void check(Reply response, int status, String outcome) throws Exception {
        assertThat(response.status()).isEqualTo(status);
        assertThat(response.contentType()).startsWith("application/json");
        var json = new ObjectMapper().readTree(response.body());
        assertThat(json.path("reference").asText()).isEqualTo("TEAM");
        assertThat(json.path("outcome").asText()).isEqualTo(outcome);
    }

    @Test
    default void createThenDuplicate() throws Exception {
        String request = """
                {"reference":"TEAM","seats":1}
                """;
        check(post(request), 201, "reserved");
        check(post(request), 409, "duplicate");
    }

    @Test
    default void rejectInvalid() throws Exception {
        assertThat(post("""
                {"reference":"BAD","seats":7}
                """).status()).isEqualTo(400);
    }
}
```

#### [src/test/java/handbook/reservations/BookingSliceTest.java](../../examples/E10-spring-testing/src/test/java/handbook/reservations/BookingSliceTest.java)

```java
package handbook.reservations;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@WebMvcTest(BookingApi.class)
class BookingSliceTest implements ReservationContract {
    @Autowired MockMvc mvc;
    @MockitoBean Booking service;

    @Override
    public Reply post(String json) throws Exception {
        var r = mvc.perform(MockMvcRequestBuilders.post("/reservations")
                .contentType("application/json").content(json)).andReturn().getResponse();
        return new Reply(r.getStatus(), r.getContentType(), r.getContentAsString());
    }

    @Override
    @Test
    public void createThenDuplicate() throws Exception {
        when(service.reserve("TEAM", 1)).thenReturn(true, false);
        ReservationContract.super.createThenDuplicate();
        verify(service, times(2)).reserve("TEAM", 1);
    }

    @Test
    void malformedNeverReachesService() throws Exception {
        assertThat(post("{").status()).isEqualTo(400);
        verifyNoInteractions(service);
    }
}
```

#### [src/test/java/handbook/reservations/BookingServerTest.java](../../examples/E10-spring-testing/src/test/java/handbook/reservations/BookingServerTest.java)

```java
package handbook.reservations;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingServerTest implements ReservationContract {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired Booking service;

    @Override
    public Reply post(String json) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/reservations"))
                .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var r = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Reply(r.statusCode(), r.headers().firstValue("Content-Type").orElse(""), r.body());
        }
    }

    private long count(String reference) {
        return db.queryForObject("select count(*) from reservations where reference = ?",
                Long.class, reference);
    }

    @AfterEach
    void cleanup() {
        if (TestTransaction.isActive()) {
            TestTransaction.flagForRollback();
            TestTransaction.end();
        }
        db.update("delete from reservations where reference in ('TEAM','BAD','LOCAL','HTTP')");
    }

    @Test
    @Transactional
    void differentTransactions() throws Exception {
        assertThat(service.reserve("LOCAL", 2)).isTrue();
        assertThat(count("LOCAL")).isOne();
        assertThat(post("""
                {"reference":"HTTP","seats":2}
                """).status()).isEqualTo(201);
        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertThat(count("LOCAL")).isZero();
        assertThat(count("HTTP")).isOne();
    }

    @Test
    void firstWriteWins() throws Exception {
        assertThat(service.reserve("TEAM", 2)).isTrue();
        assertThat(service.reserve("TEAM", 4)).isFalse();
        assertThat(count("TEAM")).isOne();
        assertThat(db.queryForObject("select seats from reservations where reference = 'TEAM'",
                Integer.class)).isEqualTo(2);
    }
}
```


## 11. Quick revision

| Symptom | Check first |
|---|---|
| Mock is ignored by controller | Is it installed in the context? |
| Unexpected HTTP denial | Filters, principal and CSRF setup |
| Repository test reads its own changes | Flush, clear and actual commit boundary |
| Old data leaks between cases | Separate commits, cache and fixture ownership |
| First request unexpectedly returns 409 | Provider precondition and key isolation |
| Contract passes despite a renamed field | Shared DTO coupling or missing field assertions |
| CI turns green suspiciously fast | Discovery, skips, profiles and lifecycle phases |

**Interview takeaway.** “I state what each test can prove. The mock controls a collaborator, the slice proves MVC translation and the real server demonstrates committed database behavior. A shared contract keeps those expectations aligned.”

## 12. References

- [JUnit 5.12.2 guide](https://docs.junit.org/5.12.2/user-guide/) covers Jupiter lifecycle, interface default methods, extensions and parameterized cases.
- [Spring Boot application testing](https://docs.spring.io/spring-boot/3.5/reference/testing/spring-boot-applications.html), [MockMvc](https://docs.spring.io/spring-framework/reference/testing/mockmvc.html) and [test transactions](https://docs.spring.io/spring-framework/reference/testing/testcontext-framework/tx.html) explain slices, server boundaries and rollback.
- [Mockito mock makers](https://github.com/mockito/mockito/blob/v5.17.0/mockito-core/src/main/java/org/mockito/MockMakers.java) and [Mockito 5.17 agent setup](https://github.com/mockito/mockito/blob/v5.17.0/mockito-core/src/main/java/org/mockito/Mockito.java) document mock capabilities and test JVM instrumentation.
- [Boot Testcontainers integration](https://docs.spring.io/spring-boot/3.5/reference/testing/testcontainers.html) and [Testcontainers JDBC](https://java.testcontainers.org/modules/databases/jdbc/) describe container lifecycle and connection choices.
- [Spring Cloud Contract](https://docs.spring.io/spring-cloud-contract/reference/) describes broader provider and consumer verification workflows.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E09 — Configuration and production readiness](E09-configuration-and-production-readiness.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E10 generated.** Next is [E11 — Build, dependency and migration](E11-build-dependency-and-migration.md) (P1).

**Verification.** Maven 3.9.9 clean verify on Temurin 25.0.5.1+2 passed four unit invocations, three MVC slice tests and four full-server tests on disposable PostgreSQL. The suite passed again after configuring the test JVM agent, without the earlier dynamic Mockito attachment warning. No live consumer environment, external contract broker or production database was used.
