package handbook.dispatch;

import java.util.concurrent.CompletableFuture;
import org.springframework.scheduling.annotation.Async;

public class Worker {
    @Async("dispatchPool")
    public CompletableFuture<String> dispatch(Runnable work) {
        work.run();
        return CompletableFuture.completedFuture(Thread.currentThread().getName());
    }
}
