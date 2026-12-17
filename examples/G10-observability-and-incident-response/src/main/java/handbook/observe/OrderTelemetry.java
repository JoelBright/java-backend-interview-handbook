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
