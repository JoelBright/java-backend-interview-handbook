# G10 — Observability and incident response

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · OpenTelemetry Java SDK · W3C Trace Context.

Review G02 calls, G04 degradation and G08 durable effects. Correlate telemetry across a service boundary, apply RED and USE, define a service-level indicator (SLI) and objective (SLO), calculate error-budget burn and triage a cross-service failure.

## 2. Executive overview

Order placement latency rises while every service reports low application error rates. The gateway serves fallback responses and the database CPU is low. Which evidence tells you whether orders are actually being placed?

Observability starts from the user outcome and follows work through the system. Metrics show changes in aggregate behavior. Traces link selected execution paths and causal boundaries. Structured logs expose discrete decisions such as stock timeout, retry or fallback. At incident time evidence needs to answer the same question across all three signals.

## 3. Fundamentals

| Signal | Data model | Typical question |
|---|---|---|
| Metric | Aggregated measurement over time with bounded dimensions | How many ordered requests were slow or failed? |
| Trace | Spans sharing a trace identity with parent links and optional causal links | Which path consumed the budget for this slow order? |
| Structured log | Event with timestamp, severity, event name and attributes | Why did reservation recovery classify this attempt as unresolved? |

Use RED for a service or endpoint. Rate measures work, errors measure bad outcomes, and duration describes latency distributions. Use USE for resources. Utilization represents how busy the resource is, saturation indicates queued or delayed demand and errors capture faults such as dropped work. A connection pool can have low database CPU alongside high lease utilization and saturation. Use these methods together to connect symptoms to constraints.

An SLI defines a measured ratio, such as eligible order requests that return a valid result within 200 ms divided by all eligible order requests. Define validity, threshold, exclusions and the measurement point. Synthetic health checks may need a separate population. Include timeout results observed at ingress even where the app never received the call. An SLO such as 99.9% good over 30 days defines allowable error. An SLA describes an external agreement and potential consequences.

Count latency-good outcomes directly or use histogram buckets aligned with the threshold. Quantiles from different instances cannot generally be averaged. Aggregate matching bucket counts then estimate the quantile, or compute exact threshold alignment from the appropriate counters. Counter rate queries need reset handling. An empty denominator is missing evidence and requires a policy. Always diagnose volume shifts and changes in eligibility.

## 4. Internal mechanics

### Trace and measurement path

```text
gateway span -> order SERVER span -> inventory CLIENT span -> inventory SERVER span
    |                 |                         |
    |                 +-> order SLO counters    +-> dependency duration and errors
    +-> edge outcomes and latency                     +
                      structured events carry trace_id and request_id
```

Incoming traceparent carries trace identity, upstream span identity and flags under the W3C format. Extract its context and use it as the parent of the server span. For outbound calls inject the current client span context into headers. Verify cross-thread context in executors and callbacks. Scope activation must be restored when a thread is reused. Messaging may connect batches or fan-in using span links to several causal contexts. A retry can use one logical operation span with distinct attempt spans.

Treat inbound trace headers and baggage as untrusted observability inputs. Validate formats, limit size and honor boundary policy for propagating data. Never authorize based on a trace ID or baggage. A correlation ID can represent a customer-visible request or workflow and can persist across multiple traces. Keep request, trace and operation IDs in appropriately restricted logs or traces, not metric labels.

OpenTelemetry instrumentation records signals through APIs and SDK or agent wiring. Resources describe the producing service, version and environment. Processors and exporters route or batch data, often through a collector that can filter, aggregate and forward. Cap queues and handle telemetry loss. Instrumentation failure should not take down order placement. Head sampling decides early and is cheaper. Tail sampling can retain more relevant traces at the cost of collection, delay and memory. Representative un-sampled metrics remain essential for SLOs.

### Runtime behavior and incident correlation

A client span with long duration and a short child server span suggests transit, queueing, client pool waits or timing boundaries that do not match. Verify span coverage and clock offsets before attributing delay. An absent child could mean context propagation failure, sampling or a request that never reached the server. Match dependency metrics and logs, then test the leading hypothesis. In a Java service correlate JVM allocation, garbage collection, executor queues and connection pool wait with request and dependency times. Average CPU alone misses short pauses and skew across instances.

### Error-budget math

For target 99.9%, the allowed bad fraction is 0.001. Burn rate is observed bad fraction divided by allowed bad fraction. At 1% bad, burn is 10. Under stationary request volume and bad fraction, a 30-day budget would be exhausted in a tenth of the window. Use multiple alert windows. A long window filters spikes. A matching short window confirms that the incident continues. Separate fast paging from slow tickets and enforce minimum valid volume or suitable synthetic probes.

## 5. Implementation

### Minimal correlated event

```json
{"event":"reservation.dependency_failed","operation":"place_order","dependency":"inventory","outcome":"deadline","request_id":"demo-17","trace_id":"4bf92f3577b34da6a3ce929d0e0e4736","attempt":1,"elapsed_ms":161}
```

Log stable event names and bounded error categories. Include trace IDs and scoped request IDs for joins. Exclude credentials, sensitive payloads and free-form user data by default. Emit metrics independently so intermittent log transport does not corrupt the SLO.

### Executable order instrumentation

The OpenTelemetry SDK fixture extracts a synthetic W3C context, creates a server span and simulated client span, and records good/bad counters. It verifies the inherited IDs, error status and threshold boundary. In a real HTTP adapter inject the child context in outbound headers and instrument the downstream receiver. The lab uses in-memory exporters and a controllable monotonic clock. There is no collector or external destination.

Run from the repository root with Java 25 and Maven.

```shell
mvn -f examples/G10-observability-and-incident-response/pom.xml clean verify
```

Expect one integration-style SDK test to pass. A request exactly at 200 ms counts as good if it succeeded. A slow success is bad for the SLO but does not become a failed transport span. This distinction keeps latency policy separate from diagnostic status.

#### [pom.xml](../../examples/G10-observability-and-incident-response/pom.xml)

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
    <artifactId>g10-observability</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>io.opentelemetry</groupId>
            <artifactId>opentelemetry-sdk</artifactId>
        </dependency>
        <dependency>
            <groupId>io.opentelemetry</groupId>
            <artifactId>opentelemetry-sdk-testing</artifactId>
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

#### [src/main/java/handbook/observe/OrderTelemetry.java](../../examples/G10-observability-and-incident-response/src/main/java/handbook/observe/OrderTelemetry.java)

```java
package handbook.observe;

import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;

final class OrderTelemetry {
    private final OpenTelemetry telemetry;
    private final LongSupplier clock;
    private final LongCounter requests;
    private final Tracer tracer;

    OrderTelemetry(OpenTelemetry telemetry, LongSupplier clock) {
        this.telemetry = telemetry;
        this.clock = clock;
        tracer = telemetry.getTracer("handbook.orders");
        requests = telemetry.getMeter("handbook.orders")
            .counterBuilder("order.requests").setUnit("{request}").build();
    }

    boolean order(Map<String,String> carrier, BooleanSupplier stock) {
        Context parent = telemetry.getPropagators().getTextMapPropagator()
            .extract(Context.root(), carrier, new TextMapGetter<>() {
                public Iterable<String> keys(Map<String,String> headers) {
                    return headers.keySet();
                }
                public String get(Map<String,String> headers, String key) {
                    return headers == null ? null : headers.get(key);
                }
            });
        Span order = tracer.spanBuilder("POST /orders").setParent(parent)
            .setSpanKind(SpanKind.SERVER).startSpan();
        long start = clock.getAsLong();
        boolean success = false;
        try (var scope = order.makeCurrent()) {
            Span dependency = tracer.spanBuilder("stock.reserve").setSpanKind(SpanKind.CLIENT)
                .startSpan();
            try (var dependencyScope = dependency.makeCurrent()) {
                success = stock.getAsBoolean();
                if (!success) dependency.setStatus(StatusCode.ERROR);
                return success;
            } catch (RuntimeException e) {
                dependency.setStatus(StatusCode.ERROR);
                throw e;
            } finally {
                dependency.end();
            }
        } finally {
            boolean good = success && clock.getAsLong() - start <= 200_000_000;
            if (!success) order.setStatus(StatusCode.ERROR);
            requests.add(1, Attributes.builder()
                .put("slo.result", good ? "good" : "bad")
                .put("operation", "place_order").build());
            order.end();
        }
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Appropriate use | Trade-off |
|---|---|---|
| Java agent | Broad coverage for supported runtime libraries | Version compatibility and gaps in business semantics |
| Manual spans and metrics | Explicit business boundaries and custom operations | Developer effort and context propagation responsibility |
| Head sampling | Protect high-volume telemetry pipelines | A rare failure may be discarded before it occurs |
| Tail sampling | Retain slow or failed traces based on recorded outcome | Buffering, whole-trace routing and memory cost |
| Aggregated metrics | Continuous SLI and capacity calculations | Less detail about individual operations |
| Structured event logs | Forensics and secondary dimensions | Storage volume, delayed queries and sensitive data handling |

Use agent or framework instrumentation for standard calls and add manual business observations at chosen boundaries. Avoid duplicate spans for one operation unless you document a different layer. Prefer histograms and counters for budget policies where absolute traffic matters.

## 7. Production considerations

Start an incident with impact, affected operations, start time, change history and a coordinator. Establish whether to mitigate immediately, for example roll back a bad rollout or shed optional traffic. Keep a log of changes and expected effects. Separate responders investigating symptoms from owners coordinating mitigation where team size permits. Confirm the impact curve after each material change.

Investigate from the edge inward. Check request rates and good responses by route, compare affected cohorts, find sampled representative traces, inspect errors and cross-check the dependency's view. Examine resources where latency concentrates. Test a measured hypothesis such as pool wait dominating application time while the database remains below capacity. A graph moving at the same time as latency suggests an investigation target. Validate the mechanism before recording root cause.

Choose low-cardinality attributes such as operation, error class and deployment environment. Use route templates instead of raw paths. Control tenant drilldowns through authorized logs or deliberate bounded cohorts. Keep dashboards reproducible and link alerts to an owner, measured symptom and investigation query. Distinguish paging for actionable fast burn from tickets for lower urgency.

Test collector unavailability, debug-level surge, context lost across threads and clock drift. Queue limits, sampling and redaction protect application budgets and privacy. Observe telemetry drops and ingestion delay from an independent channel. Pin resource identity and version for rollout comparisons. Set retention consistent with data rights and investigate downstream replication of sensitive logs before exporting.

After recovery, produce a timeline of symptoms, decisions and uncertain points. Assign fixes with owners, validation conditions and due dates. Rehearse the failure with bounded fault injection and compare the before/after SLI, recovery and observability. Incidents can have multiple contributing causes and latent conditions.

## 8. Interview questions and answers

1. **Which metric would you page on for orders?** An SLI reflecting valid results within the user deadline, measured at the edge and expressed as sustained budget burn. Each supporting resource alarm needs a response.
2. **Why is average latency inadequate?** A small slow population can be hidden by many fast requests. Use distributions and explicit threshold counters for the latency the product promises.
3. **What does a trace ID provide?** A way to correlate sampled spans across boundaries with propagated context. It gives no authorization and cannot guarantee every causal operation was captured.
4. **Can metrics include a customer ID?** Arbitrary IDs create unbounded time series and privacy exposure. Use low-cardinality cohorts and approved lookup paths.
5. **What is the difference between RED and USE?** RED describes service behavior through rate, errors and duration. USE diagnoses resource utilization, saturation and errors.
6. **Why keep logical and attempt metrics?** Retry storm pressure shows up in attempt volume. User outcomes require one logical request count. Either series alone hides a part of the mechanism.
7. **When is a slow success an error?** If it missed an SLO threshold it's a bad event for that objective. Transport success may remain correct in its diagnostic span.
8. **How do you interpret a missing child span?** Verify propagation, sampling, exporter loss and whether the call started before drawing conclusions.
9. **Why use paired burn windows?** The longer window provides evidence of sustained budget loss and the shorter confirms the condition is still active. Tune both to the response time and traffic.
10. **How would you know rollback worked?** Compare good ratio, latency distribution and volume for the affected cohort against the expected recovery, verify dependency pressure and check for delayed side effects.

## 9. Production scenarios

### Checkout latency spikes while the database is underused

Compare connection lease duration, wait queue and app retries. Look for transactions that hold a lease while waiting on a remote dependency. Check slow traces before adding connections. Limit concurrent admissions, disable a runaway retry if authorized and move network waits outside transaction boundaries. Confirm both wait and business success recover.

### A rollout raises errors for one zone

Slice by zone and version using stable dimensions. Compare gateway upstream selection and failure reasons. Affected traffic may share configuration or dependencies despite different app instances. Route away from the zone within capacity, or roll back the specific bad version. Verify that remediation improves the SLI without overloading other zones.

### Availability looks high after a fallback launches

Compare product success with status-code counts. If an accepted response means a durable order was created, verify actual accepted operation count. Label degradation and track pending completion age. Update the SLI to reflect the promised behavior, and audit policy changes so historical comparisons remain meaningful.

### The tracer stops exporting during an incident

Use independently retained edge metrics, application event logs and dependency counters. Check exporter queue, drops, authentication and collector capacity. Restore in bounded steps. Avoid turning on unsampled export across the fleet during saturation. Establish the visibility gap in the incident timeline.

## 10. Solved problems

### 1. Compute burn and choose the alert decision

Assume an objective of 99.9% good over 30 days. The last hour had 5,000 eligible requests with 75 bad. Bad fraction is 0.015 and burn is 15. The last five minutes had 480 eligible requests and 8 bad. Burn is approximately 16.7. A rule requiring both windows above 14.4 would fire. If bad in the short window falls to 1, short burn becomes about 2.1 and the pair clears despite the long window's residual errors.

At constant volume, burning 14.4 times the budget for one hour uses 14.4/720 = 2% of the 30-day budget. With variable volume use actual affected events and period volume for precise consumption. Check zero traffic, a denominator change and a label mismatch before paging. The arithmetic takes constant work given aggregated counts. Collecting eligible totals costs work proportional to the relevant input series.

### 2. Locate latency using two views

Input trace shows 460 ms edge duration, 420 ms order duration and 360 ms inventory client duration. Corresponding inventory server span lasts 65 ms. Other orders show large pool-wait observations before socket use. Candidate explanation is delay in connection acquisition, transport or measurement scope around the client.

Compare measured pool wait with the unaccounted span time. Inspect load, waits and lease occupancy alongside inventory arrivals. Verify matching IDs and boundary timestamps. If 270 ms is pool wait and the remaining times align with normal transport, reduce hold time and cap concurrent demand. A missing server span would require first checking sampling and propagation before inferring network loss. Do not sum nested span durations because their intervals overlap. Joining n spans by ID takes O(n) expected time with a hash index and O(n) storage.

### 3. Verify edge boundary and trace ancestry

Supply a traceparent with a known remote span ID. Make the first request succeed at exactly 200 ms. Make the second succeed at 201 ms, one return false and one throw. Expected totals are one good and three bad. Eight spans finish, with errors set on both spans of each failed operation. The first client span must use the locally created server span as its parent and share the incoming trace ID. An invalid inbound header should still allow a local trace. In a live deployment add an HTTP integration test for injection and extraction at the actual gateway and destination.

#### [src/test/java/handbook/observe/OrderTelemetryTest.java](../../examples/G10-observability-and-incident-response/src/test/java/handbook/observe/OrderTelemetryTest.java)

```java
package handbook.observe;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.*;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderTelemetryTest {
    @Test void propagatesParentAndCountsSlowAndFailedRequests() {
        var spans = InMemorySpanExporter.create();
        var metrics = InMemoryMetricReader.create();
        var provider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
        var meter = SdkMeterProvider.builder().registerMetricReader(metrics).build();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(provider)
                .setMeterProvider(meter).setPropagators(ContextPropagators.create(
                    W3CTraceContextPropagator.getInstance())).build()) {
            var clock = new AtomicLong();
            var service = new OrderTelemetry(sdk, clock::get);
            String trace = "4bf92f3577b34da6a3ce929d0e0e4736";
            String upstream = "00f067aa0ba902b7";
            var headers = Map.of("traceparent", "00-" + trace + "-" + upstream + "-01");
            assertTrue(service.order(headers, () -> {
                clock.addAndGet(200_000_000);
                return true;
            }));
            assertTrue(service.order(Map.of(), () -> {
                clock.addAndGet(201_000_000);
                return true;
            }));
            assertFalse(service.order(Map.of(), () -> false));
            assertThrows(IllegalStateException.class, () -> service.order(
                Map.of("traceparent", "invalid"), () -> { throw new IllegalStateException(); }));
            var exported = spans.getFinishedSpanItems();
            assertEquals(8, exported.size());
            assertEquals(4, exported.stream()
                .filter(s -> s.getStatus().getStatusCode() == StatusCode.ERROR).count());
            var parents = exported.stream().filter(s -> s.getTraceId().equals(trace)).toList();
            assertEquals(2, parents.size());
            var server = parents.stream().filter(s -> s.getName().equals("POST /orders"))
                .findFirst().orElseThrow();
            var client = parents.stream().filter(s -> s.getName().equals("stock.reserve"))
                .findFirst().orElseThrow();
            assertEquals(upstream, server.getParentSpanId());
            assertEquals(server.getSpanId(), client.getParentSpanId());
            var points = metrics.collectAllMetrics().stream()
                .filter(m -> m.getName().equals("order.requests")).findFirst().orElseThrow()
                .getLongSumData().getPoints();
            assertEquals(Map.of("good", 1L, "bad", 3L), points.stream()
                .collect(Collectors.toMap(
                    p -> p.getAttributes().get(io.opentelemetry.api.common.AttributeKey
                        .stringKey("slo.result")), p -> p.getValue())));
        }
    }
}
```



## 11. Quick revision

- Define good events and eligible population before building dashboards.
- Use RED for service experience and USE for resource pressure.
- Correlate spans with structured events using stable identifiers.
- Keep metric dimensions bounded and telemetry isolated from critical latency.
- Calculate burn over paired windows and validate traffic assumptions.
- Measure mitigation against the user outcome and document uncertain evidence.

## 12. References

- [OpenTelemetry Java SDK](https://opentelemetry.io/docs/languages/java/sdk/)
- [W3C Trace Context Recommendation](https://www.w3.org/TR/trace-context/)
- [OpenTelemetry signal concepts](https://opentelemetry.io/docs/concepts/signals/)
- [Google SRE Workbook on SLO alerting](https://sre.google/workbook/alerting-on-slos/)
- [Brendan Gregg's USE Method](https://www.brendangregg.com/usemethod.html)
- [Tom Wilkie on RED instrumentation](https://grafana.com/blog/the-red-method-how-to-instrument-your-services/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G09 — Distributed security](G09-distributed-security.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G10 generated.** Next is [G11 — Microservice testing and evolution](G11-microservice-testing-and-evolution.md) (P1).

**Verification.** Java 25 Maven clean verify passed one OpenTelemetry SDK test with zero failures, errors or skips. The lab asserted ancestry, eight completed spans, failure statuses and exact good/bad counts. The clock and inventory behavior are controlled. Collector delivery, real HTTP propagation and incident scenarios remain illustrative.
