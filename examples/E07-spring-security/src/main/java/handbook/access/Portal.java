package handbook.access;

import org.springframework.web.bind.annotation.*;

@RestController
public class Portal {
    private final Receipts receipts;

    public Portal(Receipts receipts) { this.receipts = receipts; }

    @GetMapping("/api/receipts/{owner}")
    public String receipt(@PathVariable("owner") String owner) {
        return receipts.read(owner);
    }

    @PostMapping("/preferences")
    public String preferences() { return "accepted"; }
}
