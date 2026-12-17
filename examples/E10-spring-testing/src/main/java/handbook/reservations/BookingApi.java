package handbook.reservations;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class BookingApi {
    public record Request(@NotNull @Pattern(regexp = "[A-Z0-9-]{1,32}") String reference,
                          @Min(1) @Max(6) int seats) {}
    public record Result(String reference, String outcome) {}
    private final Booking service;

    public BookingApi(Booking service) { this.service = service; }

    @PostMapping(value = "/reservations", consumes = "application/json")
    public ResponseEntity<Result> create(@Valid @RequestBody Request input) {
        boolean created = service.reserve(input.reference(), input.seats());
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.CONFLICT)
                .body(new Result(input.reference(), created ? "reserved" : "duplicate"));
    }
}
