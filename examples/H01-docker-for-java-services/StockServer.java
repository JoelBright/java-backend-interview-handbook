import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class StockServer {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("probe")) {
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/ready"))
                .timeout(Duration.ofSeconds(2)).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || !response.body().equals("ready\n"))
                throw new IllegalStateException("unexpected readiness result");
            return;
        }
        var ready = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("0.0.0.0", 8080), 32);
        var workers = Executors.newFixedThreadPool(2);
        server.setExecutor(workers);
        server.createContext("/ready", exchange -> {
            try (exchange) {
                if (!exchange.getRequestURI().getPath().equals("/ready")) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (!exchange.getRequestMethod().equals("GET")) {
                    exchange.getResponseHeaders().set("Allow", "GET");
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    boolean accepting = ready.get();
                    byte[] body = (accepting ? "ready\n" : "draining\n")
                        .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                    exchange.sendResponseHeaders(accepting ? 200 : 503, body.length);
                    exchange.getResponseBody().write(body);
                }
            } catch (IOException failure) {
                System.err.println("readiness response interrupted");
            }
        });
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(() -> {
            ready.set(false);
            server.stop(3);
            workers.shutdown();
            System.out.println("shutdown complete");
        }));
        server.start();
        ready.set(true);
        System.out.println("ready maxHeap=" + Runtime.getRuntime().maxMemory());
    }
}
