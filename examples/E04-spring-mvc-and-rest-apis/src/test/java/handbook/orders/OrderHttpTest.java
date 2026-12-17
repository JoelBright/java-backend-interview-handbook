package handbook.orders;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderHttpTest {
    @LocalServerPort int port;
    private final ObjectMapper mapper = new ObjectMapper();

    private HttpResponse<String> send(String method, String path, String type,
                                      String accept, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", type).header("Accept", accept)
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, "application/json", "*/*", "");
    }

    private HttpResponse<String> post(String body) throws Exception {
        return send("POST", "/orders", "application/json", "*/*", body);
    }

    private JsonNode json(HttpResponse<String> r) throws Exception {
        return mapper.readTree(r.body());
    }

    private void problem(HttpResponse<String> r, int status, String code) throws Exception {
        assertThat(r.statusCode()).isEqualTo(status);
        assertThat(r.headers().firstValue("Content-Type").orElseThrow())
                .startsWith("application/problem+json");
        assertThat(json(r).path("status").asInt()).isEqualTo(status);
        assertThat(json(r).path("code").asText()).isEqualTo(code);
    }

    private String order(String ref) {
        return """
                {"reference":"%s","quantity":2}
                """.formatted(ref);
    }

    @Test
    void roundTrip() throws Exception {
        var r = post(order("R-1"));
        assertThat(r.statusCode()).isEqualTo(201);
        UUID.fromString(r.headers().firstValue("X-Request-Id").orElseThrow());
        assertThat(r.headers().firstValue("X-Orders-Handler")).contains("selected");
        String path = r.headers().firstValue("Location").orElseThrow();
        assertThat(path).isEqualTo("/orders/" + json(r).get("id").asLong());
        var read = get(path);
        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(json(read)).isEqualTo(json(r));
        assertThat(json(read).get("quantity").asInt()).isEqualTo(2);
    }

    @Test
    void duplicate() throws Exception {
        assertThat(post(order("DUP")).statusCode()).isEqualTo(201);
        problem(post(order("DUP")), 409, "duplicate_reference");
    }

    @Test
    void missing() throws Exception {
        problem(get("/orders/999999"), 404, "order_missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"reference\":\"BAD\",\"quantity\":0}",
                            "{\"reference\":\"bad\",\"quantity\":1}"})
    void invalid(String body) throws Exception {
        var r = post(body);
        problem(r, 400, "invalid_body");
        assertThat(r.headers().firstValue("X-Orders-Handler")).contains("selected");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "{\"reference\":\"A\",\"quantity\":1,\"id\":7}"})
    void unreadable(String body) throws Exception {
        problem(post(body), 400, "unreadable_body");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/orders?limit=0", "/orders?limit=51", "/orders?after=-1", "/orders/0"})
    void bounds(String path) throws Exception {
        problem(get(path), 400, "invalid_parameter");
    }

    @Test
    void conversion() throws Exception {
        problem(get("/orders/abc"), 400, "bad_request");
    }

    @Test
    void mediaType() throws Exception {
        var r = send("POST", "/orders", "text/plain", "*/*", order("MEDIA"));
        assertThat(r.statusCode()).isEqualTo(415);
        assertThat(r.headers().firstValue("X-Request-Id")).isPresent();
        assertThat(r.headers().firstValue("X-Orders-Handler")).isEmpty();
        assertThat(post(order("MEDIA")).statusCode()).isEqualTo(201);
    }

    @Test
    void negotiation() throws Exception {
        assertThat(send("GET", "/orders", "application/json", "application/xml", "")
                .statusCode()).isEqualTo(406);
    }

    @Test
    void method() throws Exception {
        var r = send("DELETE", "/orders", "application/json", "*/*", "");
        assertThat(r.statusCode()).isEqualTo(405);
        assertThat(r.headers().firstValue("Allow").orElseThrow()).contains("GET", "POST");
    }

    @Test
    void pages() throws Exception {
        long start = json(post(order("P-0"))).get("id").asLong();
        var first = json(post(order("P-1")));
        var last = json(post(order("P-2")));
        var page = json(get("/orders?limit=1&after=" + start));
        assertThat(page.get("items").size()).isOne();
        assertThat(page.at("/items/0")).isEqualTo(first);
        assertThat(page.get("nextAfter")).isEqualTo(first.get("id"));
        var end = json(get("/orders?limit=1&after=" + page.get("nextAfter")));
        assertThat(end.at("/items/0")).isEqualTo(last);
        assertThat(end.get("nextAfter").isNull()).isTrue();
        assertThat(json(get("/orders?after=" + last.get("id"))).get("items").size()).isZero();
    }
}
