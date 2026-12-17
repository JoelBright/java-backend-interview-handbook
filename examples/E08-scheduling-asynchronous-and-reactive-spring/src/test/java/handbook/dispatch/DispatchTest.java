package handbook.dispatch;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.*;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = DispatchTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DispatchTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({WorkConfig.class, Worker.class, Poller.class, Quotes.class})
    static class Config {}

    @Autowired Worker worker;
    @Autowired Poller poller;
    @LocalServerPort int port;
    private static final Duration LIMIT = Duration.ofSeconds(10);

    private QuoteClient client() {
        return new QuoteClient("http://127.0.0.1:" + port);
    }

    @Test
    void boundedAdmission() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = worker.dispatch(() -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
        CompletableFuture<String> queued;
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            queued = worker.dispatch(() -> {});
            assertThat(queued).isNotDone();
            assertThatThrownBy(() -> worker.dispatch(() -> {}))
                    .isInstanceOf(TaskRejectedException.class);
        } finally {
            release.countDown();
        }
        assertThat(first.get(5, TimeUnit.SECONDS)).startsWith("dispatch-");
        assertThat(queued.get(5, TimeUnit.SECONDS)).startsWith("dispatch-");
    }

    @Test
    void workerFailure() {
        var result = worker.dispatch(() -> { throw new IllegalStateException("failed"); });
        assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseMessage("failed");
    }

    @Test
    void scheduled() {
        int before = poller.count();
        await().atMost(LIMIT).until(() -> poller.count() >= before + 2);
    }

    @Test
    void bothClients() {
        try (var api = client()) {
            assertThat(api.read(7)).isEqualTo("quote-7");
            StepVerifier.create(api.fetch(7)).expectNext("quote-7")
                    .expectComplete().verify(LIMIT);
        }
    }

    @Test
    void errorPaths() {
        try (var api = client()) {
            assertThatThrownBy(() -> api.read(0)).isInstanceOf(HttpClientErrorException.NotFound.class);
            StepVerifier.create(api.fetch(0)).expectError(WebClientResponseException.NotFound.class)
                    .verify(LIMIT);
        }
    }

    @Test
    void orderedResponses() {
        try (var api = client()) {
            StepVerifier.create(api.ordered(Flux.just(3, 1, 2)))
                    .expectNext("quote-3", "quote-1", "quote-2")
                    .expectComplete().verify(LIMIT);
        }
    }

    @Test
    void demandAndCancel() {
        var produced = new AtomicInteger();
        var cancelled = new AtomicBoolean();
        var feed = Flux.range(1, 10).hide().doOnNext(i -> produced.incrementAndGet())
                .doOnCancel(() -> cancelled.set(true));
        StepVerifier.create(feed, 0)
                .then(() -> assertThat(produced.get()).isZero())
                .thenRequest(2).expectNext(1, 2)
                .thenRequest(1).expectNext(3)
                .thenCancel().verify(LIMIT);
        assertThat(produced.get()).isEqualTo(3);
        assertThat(cancelled.get()).isTrue();
    }

    @Test
    void deferBlockingWork() {
        var caller = Thread.currentThread();
        var started = new AtomicBoolean();
        Mono<String> result = QuoteClient.adapt(() -> {
            started.set(true);
            assertThat(Thread.currentThread()).isNotSameAs(caller);
            return "legacy";
        });
        assertThat(started.get()).isFalse();
        StepVerifier.create(result).expectNext("legacy").expectComplete().verify(LIMIT);
        assertThat(started.get()).isTrue();
    }

    @Test
    void timeoutWithVirtualTime() {
        StepVerifier.withVirtualTime(() -> Mono.never().timeout(Duration.ofSeconds(5)))
                .thenAwait(Duration.ofSeconds(6)).expectError(TimeoutException.class)
                .verify(LIMIT);
    }
}
