package handbook.dispatch;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;

public class Poller {
    private final AtomicInteger ticks = new AtomicInteger();

    @Scheduled(fixedDelayString = "${poll.delay.ms:1000}")
    public void poll() {
        ticks.incrementAndGet();
    }

    public int count() { return ticks.get(); }
}
