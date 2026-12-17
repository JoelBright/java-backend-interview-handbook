package handbook.app;

import handbook.labels.Labeler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.core.SpringVersion;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class LabelServerTest {
    private static HttpResponse<String> get(int port, String id) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/labels/" + id))
                .timeout(Duration.ofSeconds(5)).GET().build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static ServletWebServerApplicationContext start(String... args) {
        return (ServletWebServerApplicationContext) SpringApplication.run(LabelApplication.class, args);
    }

    @Test
    void discoversImportsAndListensOnLoopback() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0")) {
            int port = context.getWebServer().getPort();
            assertThat(context.getBeansOfType(Labeler.class)).containsOnlyKeys("defaultLabeler");
            assertThat(context.getBean(StartupTrace.class).steps())
                    .containsExactly("server " + port, "started", "runner", "ready");
            var result = get(port, "7");
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).isEqualTo("LAB-7");
            assertThat(get(port, "0").statusCode()).isEqualTo(400);
            assertThat(get(port, "abc").statusCode()).isEqualTo(400);
            System.out.println("Lab runtime " + Runtime.version() + " Boot "
                    + SpringBootVersion.getVersion() + " Framework " + SpringVersion.getVersion());
        }
    }

    @Test
    void commandLineOverridesPackagedPrefix() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0",
                "--handbook.labels.prefix=OPS", "--handbook.labels.include-version=true")) {
            int port = context.getWebServer().getPort();
            assertThat(get(port, "7").body()).isEqualTo("OPS-7-v1");
        }
    }

    @Test
    void disabledDefaultKeepsRouteButReturnsUnavailable() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0",
                "--handbook.labels.enabled=false")) {
            assertThat(context.getBeansOfType(Labeler.class)).isEmpty();
            var result = get(context.getWebServer().getPort(), "7");
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.body()).isEqualTo("labels unavailable");
        }
    }
}
