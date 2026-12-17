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
