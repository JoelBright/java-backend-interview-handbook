package handbook.wire;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class Reservations {
    public record Request(@Min(1) @Max(5) int seats) {}
    public record Receipt(UUID id, int seats, String state, int schemaVersion) {}

    public interface AfterDecision {
        void beforeResponse(UUID key);
    }

    private final Map<UUID, Receipt> receipts = new HashMap<>();
    private final AfterDecision hook;
    private int available = 5;

    public Reservations(AfterDecision hook) { this.hook = hook; }

    private synchronized Receipt decide(UUID key, int seats) {
        var existing = receipts.get(key);
        if (existing != null) return existing;
        if (available < seats) return null;
        available -= seats;
        var receipt = new Receipt(key, seats, "held", 2);
        receipts.put(key, receipt);
        return receipt;
    }

    @PostMapping("/v1/reservations")
    public ResponseEntity<?> reserve(@RequestHeader("Idempotency-Key") UUID key,
            @RequestHeader("X-Correlation-Id") UUID correlation, @Valid @RequestBody Request request) {
        var receipt = decide(key, request.seats());
        if (receipt == null || receipt.seats() != request.seats()) {
            var problem = ProblemDetail.forStatus(HttpStatus.CONFLICT);
            problem.setProperty("code", receipt == null ? "insufficient" : "key_reused");
            return ResponseEntity.status(409).header("X-Correlation-Id", correlation.toString())
                    .body(problem);
        }
        hook.beforeResponse(key);
        return ResponseEntity.created(URI.create("/v1/reservations/" + key))
                .header("X-Correlation-Id", correlation.toString()).body(receipt);
    }

    @GetMapping("/v1/reservations/{id}")
    public synchronized ResponseEntity<Receipt> get(@PathVariable("id") UUID id) {
        return ResponseEntity.ofNullable(receipts.get(id));
    }

    synchronized int available() { return available; }

    synchronized void resetFixture() {
        receipts.clear();
        available = 5;
    }
}
