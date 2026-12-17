package handbook.readiness;

import io.micrometer.core.instrument.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class Dispatch {
    private final Catalog catalog;
    private final Counter accepted;
    private final Counter unavailable;

    public Dispatch(Catalog catalog, MeterRegistry meters) {
        this.catalog = catalog;
        accepted = meters.counter("dispatch.requests", "outcome", "accepted");
        unavailable = meters.counter("dispatch.requests", "outcome", "unavailable");
    }

    @PostMapping("/dispatch")
    public ResponseEntity<Void> dispatch() {
        if (!catalog.health().getStatus().equals(org.springframework.boot.actuate.health.Status.UP)) {
            unavailable.increment();
            return ResponseEntity.status(503).build();
        }
        accepted.increment();
        return ResponseEntity.noContent().build();
    }
}
