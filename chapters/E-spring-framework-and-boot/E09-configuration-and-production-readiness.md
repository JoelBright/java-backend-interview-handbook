# E09 — Configuration and production readiness

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Prerequisites** · E02 on startup, E04 on HTTP responses, E07 on security boundaries and E08 on capacity.
- **Version scope** · Spring Boot 3.5.16, Framework 6.2.19, Micrometer 1.15.12 and embedded Tomcat 10.1.55.
- **Goals** · Resolve competing property values, prevent invalid startup, isolate secrets, choose useful health signals, bound metric cardinality and reason about shutdown with a finite resource budget.

[Startup and probes](#4-internal-mechanics) · [Maven lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

An instance can answer HTTP while its local routing catalog is missing. Restarting the process might discard useful warm-up work. Continuing to send dispatch requests might produce incorrect decisions. A single binary health answer cannot express both concerns.

The lab makes three independent observations. Liveness remains 200 because the process can recover. Readiness changes to 503 so a routing system can withdraw the instance. The business endpoint also returns 503 while its required state is missing, because traffic can arrive before routing changes propagate.

Production readiness starts before the first request. Resolve and validate configuration, initialize critical state, advertise the ability to serve and measure real outcomes. At shutdown reverse admission and handle work already accepted. An interviewer may ask why a service with green health checks still drops requests. Trace the dependency, routing, saturation and shutdown paths separately.

## 3. Fundamentals

### The effective value comes from more than one file

A Spring Environment contains ordered property sources under active profiles. A property can have several candidate values. For ordinary runtime deployments with command-line processing enabled, the following selected sources are shown from lower to higher precedence.

| Source | Example candidate for dispatch.capacity |
|---|---|
| Application defaults supplied programmatically | 2 |
| Packaged application.properties | 4 |
| Packaged application-local.properties with local active | 6 |
| External application.properties in a standard higher-priority location | 8 |
| External application-local.properties in that location | 9 |
| OS environment variable `DISPATCH_CAPACITY` | 10 |
| JVM system property `-Ddispatch.capacity=11` | 11 |
| `SPRING_APPLICATION_JSON` containing the property | 12 |
| Command-line argument `--dispatch.capacity=13` | 13 |

This table omits several servlet, JNDI, test and development sources. Config imports, location groups and active profile order can change ordering inside config data. Avoid reasoning from filenames alone. Inspect which sources actually loaded. Some startup settings, including logging decisions, are consumed too early for a late `@PropertySource` to be reliable.

`spring.config.location` replaces default search locations. `spring.config.additional-location` adds locations. These controls must be available early. `spring.config.import` expresses an import from a declaring document. An imported value can override that document's value. `optional:` makes an absent location tolerable. Use it only when the application has a safe behavior without that source.

### Profiles select, properties parameterize

Use `@Profile` when implementations genuinely differ, such as a local simulator and a real adapter. Use properties for numeric limits, deadlines and endpoint addresses. A profile per feature combination creates a configuration matrix that is difficult to reason about.

A file named `application-local.properties` contributes when local is active. Within the same location and precedence group, later active profiles can override earlier ones. Use `spring.config.activate.on-profile` to condition a document. Declare activation settings and profile groups in non-profile-specific configuration. A profile name does not prove the application is connected to a safe environment. Verify the resolved endpoint separately.

### Typed binding

`@ConfigurationProperties` groups related values and binds them using Boot's conversion and relaxed naming rules. Prefer canonical lower-case kebab-case in configuration. For a typical environment key, replace dots with underscores, remove dashes and uppercase the result. For example `dispatch.retry-delay` maps to `DISPATCH_RETRYDELAY`.

Choose Duration and DataSize with explicit units to avoid ambiguity. Validate mandatory fields and ranges. Add a cross-field validator for invariants such as acquisition timeout plus query budget fitting inside a request deadline. Use `@Value` for a simple isolated lookup where a configuration object adds little. Beware that unknown fields can be ignored by default. A misspelled optional property can silently leave a default in effect.

### Secrets have a lifecycle

Treat the reference to a credential and the credential itself differently. A repository can describe a required mount path. The actual secret should come from an authorized runtime source. Limit read permissions and avoid copying values into command-line arguments, shell history, build logs or exception messages.

Illustrative Boot config tree import for a directory provided by the deployment.

```properties
spring.config.import=configtree:/run/secrets/dispatch/
```

A mounted file named `partner.token` in that directory can supply a property of that name. The example contains no secret and is outside the lab configuration. If this source is mandatory, fail startup on a missing mount and validate the actual value too. A directory can exist with a required file absent or empty.

Plan rotation. Updating a file alone does not guarantee a bound bean or existing client adopts the new credential. Define whether the client reloads, a pool recycles connections or the application rolls. Validate new connections before retiring old credentials. Test with synthetic values. Avoid automatic record `toString` output for secret-bearing configuration.

## 4. Internal mechanics

### From config data to a serving instance

```mermaid
flowchart TD
    A[Prepare Environment] --> B[Resolve config data and profiles]
    B --> C[Bind and validate settings]
    C -->|invalid| D[Abort context startup]
    C -->|valid| E[Initialize beans and web infrastructure]
    E --> F[Run startup work]
    F --> G[Readiness state accepts traffic]
    G --> H{Required catalog loaded?}
    H -->|yes| I[Readiness group UP]
    H -->|no| J[Readiness group OUT_OF_SERVICE]
    I --> H
    J --> H
```

This conceptual flow separates Boot availability state from health group composition. The HTTP connector can be active before all startup work has finished. A runner can perform required initialization before Boot announces readiness. A group can still be unhealthy afterwards if a contributor reports a problem. Implement an admission check for operations that cannot safely run with missing state.

### Actuator decisions

An endpoint's access setting determines the allowed operations at the Actuator level. Exposure chooses whether a transport such as HTTP publishes it. Network policy, authentication and authorization decide who can reach it. These controls are complementary. Publishing every endpoint and relying on a hidden URL is unsafe.

The lab exposes only health on the same loopback port as application traffic. Health details are suppressed. The Micrometer registry still collects counters even though the HTTP metrics endpoint is absent. A protected metrics exporter or management network is a separate production decision.

| Signal | Question | Usual consequence |
|---|---|---|
| Startup | Has initialization progressed far enough for ordinary supervision? | Give a slow-starting process time before applying ordinary probes |
| Liveness | Is this instance internally unable to recover? | A supervisor may restart it |
| Readiness | Can this instance accept its intended traffic now? | A router may stop assigning new requests |
| Business outcome | Are admitted operations meeting the contract? | Alert or investigate even when probes are green |

Boot supplies liveness and readiness availability indicators. A startup probe is typically a supervisor configuration. The lab enables probe groups explicitly, including outside Kubernetes. The group `readinessState,catalog` combines Boot's signal and a custom indicator named catalog. OUT_OF_SERVICE and DOWN conventionally map to HTTP 503, while UP maps to 200. Custom status mappings require reviewing the defaults too.

Keep shared dependencies out of liveness. A database outage affecting every replica is unlikely to improve by restarting all of them. Including the same dependency in readiness can also withdraw every instance, removing even a useful degraded response. Choose the policy based on what each instance can still serve. Keep checks fast, bounded and representative. A separate management connector can remain reachable while the main connector is saturated.

### Metrics and capacity

A Micrometer meter identity includes its name and tags. With two outcomes and three regions, a counter can have six distinct combinations per instrumented scope. Adding an arbitrary request identifier creates a new series for every request. Keep dimensions bounded. Use logs and traces with access controls for identifiers.

Counters increase across the process lifetime. Use rates or deltas with reset handling for dashboards. A Timer tracks count and duration. Histograms allow compatible bucket aggregation for percentile estimation across replicas. Averaging per-instance p99 values does not reconstruct a fleet p99. Gauges represent current state, such as pending connections. Instrument queue wait separately from execution.

For a simplified steady state, 200 requests per second each occupying a database connection for 40 ms imply about 8 connections busy on average. This is a starting estimate, not a safe maximum. Tail duration, burstiness, transaction nesting and database saturation can change the answer. If a database allows 120 connections and 24 are reserved, 12 simultaneous replicas share at most 96, or 8 each with equal allocation. At 16 replicas during rollout that falls to 6. Count other pools and jobs too.

### Graceful shutdown

Spring Boot 3.5 enables graceful web shutdown by default for the embedded servers covered in its guide. The lab sets it explicitly. Closing the application context initiates lifecycle shutdown. With embedded Tomcat the server stops taking new requests at the network layer while allowing in-flight work a bounded opportunity to complete.

`spring.lifecycle.timeout-per-shutdown-phase` controls a lifecycle phase. The total shutdown duration can exceed one phase timeout. A platform termination window must also cover propagation of endpoint removal, any pre-stop work, other lifecycle phases and resource cleanup. Forced process termination can bypass all of it. A draining HTTP connector cannot recover an unrecorded asynchronous job.

## 5. Implementation

### Minimal configuration record

Illustrative value type using Spring Boot configuration properties and Jakarta validation. Register the record with `@EnableConfigurationProperties` or configuration properties scanning and include a validation provider.

```java
@ConfigurationProperties("partner")
@Validated
public record PartnerSettings(@NotBlank String region, @Min(1) int attempts) {}
```

Binding `partner.attempts=0` should prevent startup. A Java default of zero for a missing primitive can also fail the same constraint. Use a boxed type with a presence rule when absence and explicit zero need different messages.

### Run the readiness lab

From the handbook root, with JDK 25 selected for Maven, run the following.

```shell
mvn -v
mvn -f examples/E09-configuration-and-production-readiness/pom.xml clean verify
mvn -f examples/E09-configuration-and-production-readiness/pom.xml "-Dtest=ReadinessTest#drain" test
```

Run in a clean local environment without external Spring configuration overrides. The test application binds to loopback on an ephemeral port. It intentionally starts one invalid application context. Expect a binding failure in the logs for capacity zero and a green test summary. The assertion checks the specific validation cause.

| Case | Expected observation |
|---|---|
| Local profile only | Capacity 6 |
| Local plus command-line capacity 12 | Capacity 12, zone local |
| Invalid capacity 0 | Binding validation failure |
| Catalog temporarily unavailable | Live 200, ready 503, dispatch 503 |
| Catalog restored | Ready 200, dispatch 204 |
| Management exposure | env and metrics routes absent, health details hidden |
| Context closing | Admitted slow request returns finished |

The zone and capacity fields demonstrate binding. They do not resize Tomcat or enforce an application quota. Tomcat uses its own settings. Catalog loading is simulated with a local flag. Dispatch models admission only, without performing a real external delivery. Both assumptions keep the probes and counters independently testable.

### Complete configuration and application

#### [pom.xml](../../examples/E09-configuration-and-production-readiness/pom.xml)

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
    <artifactId>e09-readiness</artifactId>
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
            <artifactId>spring-boot-starter-actuator</artifactId>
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

#### [src/main/resources/application.properties](../../examples/E09-configuration-and-production-readiness/src/main/resources/application.properties)

```properties
server.address=127.0.0.1
server.port=0
server.shutdown=graceful
spring.lifecycle.timeout-per-shutdown-phase=10s
server.tomcat.threads.max=8
server.tomcat.threads.min-spare=2
server.tomcat.accept-count=16
management.endpoints.web.exposure.include=health
management.endpoint.health.probes.enabled=true
management.endpoint.health.show-details=never
management.endpoint.health.group.readiness.include=readinessState,catalog
management.endpoint.health.group.liveness.include=livenessState
dispatch.capacity=4
dispatch.zone=base
```

#### [src/main/resources/application-local.properties](../../examples/E09-configuration-and-production-readiness/src/main/resources/application-local.properties)

```properties
dispatch.capacity=6
dispatch.zone=local
```

#### [src/main/java/handbook/readiness/DispatchSettings.java](../../examples/E09-configuration-and-production-readiness/src/main/java/handbook/readiness/DispatchSettings.java)

```java
package handbook.readiness;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("dispatch")
@Validated
public record DispatchSettings(@Min(1) @Max(64) int capacity, @NotBlank String zone) {}
```

#### [src/main/java/handbook/readiness/ReadinessApp.java](../../examples/E09-configuration-and-production-readiness/src/main/java/handbook/readiness/ReadinessApp.java)

```java
package handbook.readiness;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(DispatchSettings.class)
public class ReadinessApp {
    public static void main(String[] args) {
        SpringApplication.run(ReadinessApp.class, args);
    }
}
```

#### [src/main/java/handbook/readiness/Catalog.java](../../examples/E09-configuration-and-production-readiness/src/main/java/handbook/readiness/Catalog.java)

```java
package handbook.readiness;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.actuate.health.*;
import org.springframework.stereotype.Component;

@Component("catalog")
public class Catalog implements HealthIndicator {
    private final AtomicBoolean loaded = new AtomicBoolean();

    void setLoaded(boolean value) { loaded.set(value); }

    @Override
    public Health health() {
        return loaded.get() ? Health.up().build() : Health.outOfService().build();
    }
}
```

#### [src/main/java/handbook/readiness/Dispatch.java](../../examples/E09-configuration-and-production-readiness/src/main/java/handbook/readiness/Dispatch.java)

```java
package handbook.readiness;

import io.micrometer.core.instrument.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class Dispatch {
    private final Catalog catalog;
    private final Counter accepted;
    private final Counter unavailable;

    public Dispatch(Catalog catalog, MeterRegistry meters) {
        this.catalog = catalog;
        accepted = meters.counter("dispatch.requests", "outcome", "accepted");
        unavailable = meters.counter("dispatch.requests", "outcome", "unavailable");
    }

    @PostMapping("/dispatch")
    public ResponseEntity<Void> dispatch() {
        if (!catalog.health().getStatus().equals(org.springframework.boot.actuate.health.Status.UP)) {
            unavailable.increment();
            return ResponseEntity.status(503).build();
        }
        accepted.increment();
        return ResponseEntity.noContent().build();
    }
}
```

#### [src/main/java/handbook/readiness/LoadCatalog.java](../../examples/E09-configuration-and-production-readiness/src/main/java/handbook/readiness/LoadCatalog.java)

```java
package handbook.readiness;

import org.springframework.boot.*;
import org.springframework.stereotype.Component;

@Component
public class LoadCatalog implements ApplicationRunner {
    private final Catalog catalog;

    public LoadCatalog(Catalog catalog) { this.catalog = catalog; }

    @Override
    public void run(ApplicationArguments args) {
        // Simulate completion of a required local warm-up.
        catalog.setLoaded(true);
    }
}
```

## 6. Alternatives and trade-offs

| Decision | Choose when | Trade-off |
|---|---|---|
| Packaged defaults | A value is safe for every installation | A dangerously permissive default can hide missing deployment data |
| Environment override | A small number of non-secret deployment settings vary | Naming and higher-precedence overrides can obscure the effective value |
| Mounted configuration tree | Deployment supplies files with restricted access | Rotation requires an explicit adoption policy |
| Profile-scoped implementation | The bean graph changes materially | Combinations need startup tests |
| Shared HTTP port for probes | Probe should exercise the main listener | Saturation can delay probes and amplify incident response |
| Separate management listener | Dedicated network controls and operations access are available | A passing probe may miss failure on the application listener |
| Fail startup | The instance cannot operate safely with invalid static inputs | A bad rollout must leave healthy capacity available |
| Temporarily refuse traffic | A recoverable local prerequisite is missing | Routing systems may briefly keep sending requests |

## 7. Production considerations

### Coordinate connection and thread budgets

On a platform-thread Tomcat deployment, `server.tomcat.threads.max` bounds request-processing threads for the usual embedded executor. `server.tomcat.max-connections` limits connections handled by the connector. `server.tomcat.accept-count` concerns the connection backlog when the connection limit is reached. None directly expresses the number of concurrent SQL statements. Check the active executor before applying these settings to a virtual-thread deployment.

For HikariCP, `spring.datasource.hikari.maximum-pool-size` limits connections in that pool. `spring.datasource.hikari.connection-timeout` limits how long a borrower waits to obtain one. A query timeout addresses a different stage. Leave enough request budget for SQL, serialization and response delivery. A transaction holding a connection during remote I/O can exhaust the pool even with a fast database.

Illustrative capacity settings for a deployment using HikariCP. These settings are outside the HTTP-only lab and assume the database owner has allocated six connections per replica, including surge replicas.

```properties
spring.datasource.hikari.maximum-pool-size=6
spring.datasource.hikari.connection-timeout=750
```

The Hikari setting here is in milliseconds. Check acquisition wait, active and pending counts, transaction duration and database utilization before increasing capacity. If the database is already CPU-bound, more concurrent work may increase latency. Make overload visible before the caller's deadline expires.

### Operate a rollout

1. Validate both default and environment-specific configurations in CI. Include missing secrets, invalid ranges and incompatible combinations using synthetic fixtures.
2. Check listener binding, probe paths, security rules and actual HTTP status from the network where the supervisor runs. The lab uses loopback only.
3. Compare accepted traffic, saturation, latency and error rates with a healthy baseline. A successful readiness request is a weak performance sample.
4. Withdraw traffic, stop new work, allow outstanding operations to finish and inspect forced termination counts. Reconcile uncertain side effects using the mechanisms from E06.
5. Roll back an unsafe configuration using a known-good version. Check compatibility with schema and secret changes before reverting application binaries.

Do not expose a public toggle that marks a service healthy. The lab changes catalog state through a test-held bean reference. A production indicator should reflect the actual ability to serve. Use a fresh bounded observation or a cached signal with explicit staleness rules.

## 8. Interview questions and answers

### 1. Why did editing application.properties have no effect?

A higher-precedence source may supply the same key, a different profile may be active or a custom location may replace the default search path. I establish the running artifact and active profiles, then inspect a safe field's origin. I reproduce the precedence with a startup test and keep sensitive values out of the diagnostic output.

### 2. How do profiles differ from conditional properties?

Profiles activate sets of configuration or beans under named environments. A property condition can target a single capability. I use a typed settings object for values and avoid encoding every feature permutation in a profile name. I also test combinations that could leave two competing beans or no implementation.

### 3. Does a record automatically validate configuration?

No. A record supplies a constructor and immutable component references. Register it for binding, provide a Jakarta validation implementation and enable validation. Test a bad value and verify the cause. A context failure from a port collision does not prove the validation rule worked.

### 4. What is the difference between endpoint access and exposure?

Actuator access determines whether an endpoint operation is available. Exposure publishes it over a particular technology. Authentication, authorization and network boundaries control reachability. The lab collects counters internally while leaving the metrics endpoint unexposed.

### 5. Should a database outage fail liveness?

Usually a shared dependency outage should not trigger process restarts. I ask whether restarting this instance can repair the problem. Readiness depends on whether the instance can still honor useful requests. For a partial outage, targeted degradation may be better than withdrawing all routes.

### 6. Why can readiness be green during an outage?

The indicator may check only internal lifecycle state or use a management port with independent resources. The main connector, database pool or required application path may still be failing. I examine business metrics and a representative request alongside the probe.

### 7. How would you rotate a database password safely?

Introduce a replacement credential with the minimum required access. Update the runtime secret source and trigger supported reload or a rolling restart. Prove newly established connections succeed, drain old pools and revoke the previous credential according to the overlap policy. A passing query on a reused connection can hide a bad replacement.

### 8. Why might adding metrics degrade the service?

Every new tag combination creates more identities for the registry and exporter. Unbounded values such as user IDs or request paths can multiply memory, storage and query cost. Use stable route templates and bounded outcomes. Sample detailed traces separately.

### 9. Does increasing request threads improve throughput?

Only if thread scarcity is limiting useful work and downstream resources can absorb it. If requests wait on a saturated database pool, more threads merely move the queue. Measure concurrency, time spent acquiring resources and service time before changing limits.

### 10. Does graceful shutdown guarantee no request loss?

No. It gives work a bounded opportunity to finish when orderly shutdown begins. The platform may terminate the process early, routing changes may lag and clients can disconnect. Long operations need timeouts, durable state and a way to resolve uncertain outcomes.

## 9. Production scenarios

### A. A rollout accepts an invalid capacity

Assume an operator sets a value below the minimum but an older JVM property still wins. Inspect the effective source of the non-sensitive key. Remove the unintended override and add a test for the actual deployment source combination. Validate the rollout on an isolated instance before replacing healthy replicas. Document the supported override path so a future emergency change has one predictable owner.

### B. A shared cache outage restarts every replica

Determine whether cache health has entered the liveness group. If the service can recover after the cache returns, use a local process-health signal instead. Decide whether to serve a fallback or refuse affected routes. Protect the source database against an unbounded fallback surge. Verify recovery without a restart and alert on the degraded path separately.

### C. The service fails only while rolling out

Assume the previous 12 instances each had a maximum of 8 connections and the rollout adds 4 more. The simultaneous ceiling rises from 96 to 128. With a 96-connection allocation, reduce surge, reduce the per-replica cap or negotiate more capacity after measuring database headroom. Watch existing pool usage while a new cap takes effect. Avoid lowering all instances at once without verifying throughput.

### D. A shutdown returns intermittent gateway failures

Correlate routing withdrawal, first termination signal, last admitted request, connector drain and forced process exit. Ensure the platform's termination window covers the slowest supported request plus routing and cleanup margins. Reject work that cannot finish or enqueue it durably. Repeat with a long response and a disconnected client. Verify the business outcome independently of the gateway's status.

## 10. Solved problems

### Problem 1 — Prove the winning source and the failure reason

**Input.** Packaged capacity 4, local capacity 6, command-line capacity 12, then a separate launch with 0.

**Solution.** `localProfile` checks 6. `overrides` verifies 12 and the unchanged local zone, demonstrating per-key resolution. `invalidStartup` launches with zero and checks the root cause for a binding validation failure. The method closes an unexpectedly successful application so a failed assertion does not strand the server.

If a property cannot convert to an integer at all, expect a conversion failure before range validation. Test that case separately when mapping a deployment system's string inputs.

### Problem 2 — Prove a degraded instance can recover

**Input.** Begin after local warm-up, temporarily remove the required catalog and restore it.

**Solution.** `readinessAndMetrics` checks initial readiness, sets the flag false and compares liveness, readiness and actual admission. The process remains live. After restoration the next dispatch succeeds. The two counters each report one event. This checks both the supervisor contract and the application path.

The read of the flag and the dispatch action are separate operations in this toy model. For a real mutable catalog, obtain a stable snapshot for the entire decision. A health check cannot act as a transaction lock.

### Problem 3 — Retain internal metrics without exposing management data

**Input.** The operations team needs application counters, but the public listener should expose only the permitted health surface.

**Solution.** The exposure list contains health alone. `limitedExposure` checks 404 for env and metrics, confirms health responds and checks that components and details are absent. The previous test proves the counters exist internally. In a deployment with authentication, an early access denial can mask whether the endpoint is registered. Add an authorized test from a trusted management network when needed.

### Problem 4 — Observe an in-flight request while closing the context

**Input.** An admitted handler waits on a bounded latch. The test starts closure on a separate thread.

**Solution.** The test waits for the handler to enter, initiates close and waits for a ContextClosedEvent. It then releases the handler in a finally block and checks the body and inactive context. Time limits keep the fixture bounded. The hook is test-only.

This demonstrates completion after closure begins. The event can precede the connector's actual stop-admission step. The test does not establish when the last new connection was refused or simulate load-balancer propagation. To measure that boundary separately, instrument connector state and probe new connections during a controlled shutdown.

### Complete integration tests

#### [src/test/java/handbook/readiness/ReadinessTest.java](../../examples/E09-configuration-and-production-readiness/src/test/java/handbook/readiness/ReadinessTest.java)

```java
package handbook.readiness;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.*;

import static org.assertj.core.api.Assertions.*;

class ReadinessTest {
    private ServletWebServerApplicationContext start(String... args) {
        return (ServletWebServerApplicationContext) new SpringApplicationBuilder(
                ReadinessApp.class, Hooks.class).profiles("local")
                .registerShutdownHook(false).run(args);
    }

    private HttpRequest request(ServletWebServerApplicationContext app, String path) {
        int port = app.getWebServer().getPort();
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(8));
        if (path.equals("/dispatch")) builder.POST(HttpRequest.BodyPublishers.noBody());
        return builder.build();
    }

    private HttpClient client() {
        return HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    }

    private int status(HttpClient client, ServletWebServerApplicationContext app,
                       String path) throws Exception {
        return client.send(request(app, path), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void overrides() {
        try (var app = start("--dispatch.capacity=12")) {
            assertThat(app.getBean(DispatchSettings.class)).isEqualTo(new DispatchSettings(12, "local"));
        }
    }

    @Test
    void localProfile() {
        try (var app = start()) {
            assertThat(app.getBean(DispatchSettings.class).capacity()).isEqualTo(6);
        }
    }

    @Test
    void invalidStartup() {
        assertThatThrownBy(() -> start("--dispatch.capacity=0").close())
                .hasRootCauseInstanceOf(BindValidationException.class);
    }

    @Test
    void readinessAndMetrics() throws Exception {
        try (var app = start(); var http = client()) {
            var catalog = app.getBean(Catalog.class);
            assertThat(status(http, app, "/actuator/health/readiness")).isEqualTo(200);
            catalog.setLoaded(false);
            assertThat(status(http, app, "/actuator/health/liveness")).isEqualTo(200);
            assertThat(status(http, app, "/actuator/health/readiness")).isEqualTo(503);
            assertThat(status(http, app, "/dispatch")).isEqualTo(503);
            catalog.setLoaded(true);
            assertThat(status(http, app, "/actuator/health/readiness")).isEqualTo(200);
            assertThat(status(http, app, "/dispatch")).isEqualTo(204);
            var meters = app.getBean(MeterRegistry.class);
            for (String outcome : new String[]{"accepted", "unavailable"}) {
                assertThat(meters.get("dispatch.requests").tag("outcome", outcome)
                        .counter().count()).isEqualTo(1.0);
            }
        }
    }

    @Test
    void limitedExposure() throws Exception {
        try (var app = start(); var http = client()) {
            assertThat(status(http, app, "/actuator/env")).isEqualTo(404);
            assertThat(status(http, app, "/actuator/metrics")).isEqualTo(404);
            var health = http.send(request(app, "/actuator/health"), HttpResponse.BodyHandlers.ofString());
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).doesNotContain("components", "details");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Hooks {
        @Bean
        SlowRequest slowRequest() { return new SlowRequest(); }
    }

    @RestController
    static class SlowRequest {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @GetMapping("/slow")
        String slow() throws InterruptedException {
            entered.countDown();
            if (!release.await(6, TimeUnit.SECONDS)) throw new IllegalStateException("guard");
            return "finished";
        }
    }

    @Test
    void drain() throws Exception {
        try (var app = start(); var http = client()) {
            var slow = app.getBean(SlowRequest.class);
            var closing = new CountDownLatch(1);
            app.addApplicationListener(event -> {
                if (event instanceof org.springframework.context.event.ContextClosedEvent) {
                    closing.countDown();
                }
            });
            var response = http.sendAsync(request(app, "/slow"), HttpResponse.BodyHandlers.ofString());
            CompletableFuture<Void> close;
            try {
                assertThat(slow.entered.await(4, TimeUnit.SECONDS)).isTrue();
                close = CompletableFuture.runAsync(app::close);
                assertThat(closing.await(3, TimeUnit.SECONDS)).isTrue();
            } finally {
                slow.release.countDown();
            }
            assertThat(response.get(8, TimeUnit.SECONDS).body()).isEqualTo("finished");
            close.get(15, TimeUnit.SECONDS);
            assertThat(app.isActive()).isFalse();
        }
    }
}
```


## 11. Quick revision

| Observation | First investigation |
|---|---|
| Wrong value despite file change | Active profile, effective location and higher-precedence inputs |
| Startup unexpectedly succeeds | Binding registration, validation provider, defaults and typo handling |
| Green management route, failed business path | Main listener, pools, admission and indicator scope |
| Restart storm | External dependencies in liveness |
| Metrics endpoint absent | Exposure and authorization versus internal meter registration |
| High memory after instrumentation | Tag combinations and histogram buckets |
| Failures during rollout | Peak concurrent replicas, resource caps and drain deadlines |

**Interview takeaway.** “I validate configuration before admitting traffic, distinguish restart from routing decisions and check the actual request path. I size resources for the rollout peak and test orderly termination with work in flight.”

## 12. References

- Boot 3.5 [externalized configuration](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html) and [profiles](https://docs.spring.io/spring-boot/3.5/reference/features/profiles.html) explain property precedence, imports and activation.
- [Actuator endpoints](https://docs.spring.io/spring-boot/3.5/reference/actuator/endpoints.html) covers access, exposure, health groups and probes. [Metrics](https://docs.spring.io/spring-boot/3.5/reference/actuator/metrics.html) describes Micrometer integration.
- [Graceful shutdown](https://docs.spring.io/spring-boot/3.5/reference/web/graceful-shutdown.html), [application properties](https://docs.spring.io/spring-boot/3.5/appendix/application-properties/index.html) and [SQL databases](https://docs.spring.io/spring-boot/3.5/reference/data/sql.html) document lifecycle settings, server properties and datasource choices.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E08 — Scheduling, asynchronous and reactive Spring](E08-scheduling-asynchronous-and-reactive-spring.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E09 generated.** Next is **E10 — Spring testing** (P0). Manual continuation uses `NEXT`.

**Verification.** Maven 3.9.9 clean verify on Temurin 25.0.5.1+2 passed all six tests. The suite exercised real loopback HTTP, configuration binding, invalid context startup, health groups, Micrometer counters and context closure. No secrets, database pool, external monitoring system or live orchestrator were used. Capacity numbers are illustrative.
