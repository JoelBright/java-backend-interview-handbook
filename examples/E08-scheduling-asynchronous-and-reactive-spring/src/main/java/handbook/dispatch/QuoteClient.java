package handbook.dispatch;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.Callable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;

public class QuoteClient implements AutoCloseable {
    private final HttpClient transport = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2)).proxy(HttpClient.Builder.NO_PROXY).build();
    private final RestClient blocking;
    private final WebClient reactive;

    public QuoteClient(String base) {
        var factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(Duration.ofSeconds(4));
        blocking = RestClient.builder().baseUrl(base).requestFactory(factory).build();
        reactive = WebClient.builder().baseUrl(base).build();
    }

    public String read(int id) {
        return blocking.get().uri("/quotes/{id}", id).retrieve().body(String.class);
    }

    public Mono<String> fetch(int id) {
        return reactive.get().uri("/quotes/{id}", id).retrieve().bodyToMono(String.class)
                .timeout(Duration.ofSeconds(5));
    }

    public Flux<String> ordered(Flux<Integer> ids) {
        return ids.flatMapSequential(this::fetch, 2, 1);
    }

    public static Mono<String> adapt(Callable<String> legacy) {
        return Mono.fromCallable(legacy).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public void close() { transport.close(); }
}
