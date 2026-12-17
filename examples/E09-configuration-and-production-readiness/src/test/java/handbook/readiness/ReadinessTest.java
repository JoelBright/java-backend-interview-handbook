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
