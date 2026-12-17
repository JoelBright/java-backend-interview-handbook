package handbook.resilience;

import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

final class Quotes {
    interface Client {
        int readCents(long timeoutMs);
    }
    interface Pause {
        void sleep(long ms) throws InterruptedException;
    }
    static final class Temporary extends RuntimeException {}
    static final class Deadline extends RuntimeException {}
    record Quote(int cents, boolean stale) {}

    final CircuitBreaker breaker = CircuitBreaker.of("prices",
        CircuitBreakerConfig.custom()
            .slidingWindowSize(4).minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(2)
            .ignoreException(e -> !(e instanceof Temporary)).build());
    final Bulkhead slots = Bulkhead.of("prices", BulkheadConfig.custom()
        .maxConcurrentCalls(2).maxWaitDuration(Duration.ZERO).build());
    final RateLimiter rate;

    private final LongSupplier clock;
    private final Pause pause;
    private final LongSupplier jitter;

    Quotes() {
        this(System::nanoTime, Thread::sleep,
            () -> ThreadLocalRandom.current().nextLong(21));
    }

    Quotes(LongSupplier clock, Pause pause, LongSupplier jitter) {
        this(clock, pause, jitter, Duration.ofSeconds(1));
    }

    Quotes(LongSupplier clock, Pause pause, LongSupplier jitter, Duration period) {
        rate = RateLimiter.of("prices", RateLimiterConfig.custom()
            .limitForPeriod(6).limitRefreshPeriod(period)
            .timeoutDuration(Duration.ZERO).build());
        this.clock = clock;
        this.pause = pause;
        this.jitter = jitter;
    }

    Quote display(Client client, int recentCents) throws InterruptedException {
        long start = clock.getAsLong();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    int cents = rate.executeSupplier(() ->
                        slots.executeSupplier(() ->
                            breaker.executeSupplier(() -> {
                                long left = 150 - (clock.getAsLong() - start) / 1_000_000;
                                if (left <= 5) throw new Deadline();
                                return client.readCents(Math.min(80, left - 5));
                            })));
                    return new Quote(cents, false);
                } catch (Temporary failure) {
                    if (attempt == 2) throw failure;
                    long delay = jitter.getAsLong();
                    if ((clock.getAsLong() - start) / 1_000_000 + delay + 5 >= 150)
                        throw new Deadline();
                    pause.sleep(delay);
                }
            }
        } catch (Temporary | Deadline | CallNotPermittedException |
                 BulkheadFullException | RequestNotPermitted unavailable) {
            return new Quote(recentCents, true);
        }
    }
}
