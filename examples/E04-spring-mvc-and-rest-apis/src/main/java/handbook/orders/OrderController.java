package handbook.orders;

import java.net.URI;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/orders")
class OrderController {
    record Create(@NotNull @Pattern(regexp = "[A-Z0-9-]{1,32}") String reference,
                  @NotNull @Min(1) @Max(100) Integer quantity) {}

    private final OrderStore store;

    OrderController(OrderStore store) {
        this.store = store;
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    ResponseEntity<OrderStore.Order> create(@Valid @RequestBody Create input) {
        var order = store.create(input.reference(), input.quantity());
        return ResponseEntity.created(URI.create("/orders/" + order.id())).body(order);
    }

    @GetMapping(value = "/{id}", produces = "application/json")
    OrderStore.Order get(@PathVariable("id") @Positive long id) {
        return store.get(id);
    }

    @GetMapping(produces = "application/json")
    OrderStore.Page list(@RequestParam(name = "after", defaultValue = "0") @Min(0) long after,
                         @RequestParam(name = "limit", defaultValue = "10") @Min(1) @Max(50) int limit) {
        return store.page(after, limit);
    }
}
