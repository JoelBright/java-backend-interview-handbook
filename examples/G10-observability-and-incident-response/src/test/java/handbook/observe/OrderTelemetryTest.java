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
