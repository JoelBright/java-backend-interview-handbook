package handbook.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QuotesTest {
    long ms;
    final Quotes q = new Quotes(() -> ms * 1_000_000, d -> ms += d, () -> 15);
    final AtomicInteger calls = new AtomicInteger();
    final Quotes.Client down = t -> {
        calls.incrementAndGet();
        throw new Quotes.Temporary();
    };
    final Quotes.Quote cached = new Quotes.Quote(900, true);

    @Test void secondAttemptReceivesOnlyResidualBudget() throws Exception {
        assertEquals(new Quotes.Quote(975, false), q.display(t -> {
            if (calls.incrementAndGet() == 1) {
                assertEquals(80, t);
                ms += 80;
                throw new Quotes.Temporary();
            }
            assertEquals(50, t);
            return 975;
        }, 900));
        assertEquals(2, calls.get());
        assertEquals(1, q.breaker.getMetrics().getNumberOfSuccessfulCalls());
    }

    @Test void oversleepPreventsSecondDispatch() throws Exception {
        Quotes delayed = new Quotes(() -> ms * 1_000_000, d -> ms += 160, () -> 10);
        assertEquals(cached, delayed.display(down, 900));
        assertEquals(1, calls.get());
        assertEquals(1, delayed.breaker.getMetrics().getNumberOfFailedCalls());
    }

    @Test void opensThenRecoversOnTwoProbes() throws Exception {
        assertEquals(cached, q.display(down, 900));
        assertEquals(cached, q.display(down, 900));
        assertEquals(State.OPEN, q.breaker.getState());
        assertEquals(cached, q.display(down, 900));
        assertEquals(4, calls.get());
        q.breaker.transitionToHalfOpenState();
        for (int i = 0; i < 2; i++) {
            if (i == 1) assertEquals(State.HALF_OPEN, q.breaker.getState());
            assertEquals(950, q.breaker.executeSupplier(() -> 950).intValue());
        }
        assertEquals(State.CLOSED, q.breaker.getState());
    }

    @Test void fullBulkheadIsNotADependencyFailure() throws Exception {
        assertTrue(q.slots.tryAcquirePermission());
        assertTrue(q.slots.tryAcquirePermission());
        try {
            assertEquals(cached, q.display(down, 900));
            assertEquals(0, calls.get());
            assertEquals(0, q.breaker.getMetrics().getNumberOfBufferedCalls());
        } finally {
            q.slots.releasePermission();
            q.slots.releasePermission();
        }
    }

    @Test void invalidRequestIsNeitherRetriedNorHidden() {
        assertThrows(IllegalArgumentException.class, () -> q.display(t -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException();
        }, 900));
        assertEquals(1, calls.get());
        assertEquals(0, q.breaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test void noPermitSkipsTheClient() throws Exception {
        Quotes capped = new Quotes(() -> 0, d -> {}, () -> 0,
            java.time.Duration.ofHours(1));
        for (int i = 0; i < 6; i++) assertTrue(capped.rate.acquirePermission());
        assertEquals(cached, capped.display(down, 900));
        assertEquals(0, calls.get());
        assertEquals(0, capped.breaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test void interruptionPropagatesOutsidePermit() {
        Quotes stopping = new Quotes(() -> 0, d -> {
            throw new InterruptedException();
        }, () -> 10);
        assertThrows(InterruptedException.class, () -> stopping.display(down, 900));
        assertEquals(2, stopping.slots.getMetrics().getAvailableConcurrentCalls());
        assertEquals(1, calls.get());
    }
}
