package handbook.app;

import handbook.labels.Labeler;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LabelController {
    private final Optional<Labeler> labeler;

    LabelController(Optional<Labeler> labeler) {
        this.labeler = labeler;
    }

    @GetMapping("/labels/{id}")
    ResponseEntity<String> label(@PathVariable("id") long id) {
        if (id <= 0) return ResponseEntity.badRequest().body("positive ID required");
        return labeler.map(service -> ResponseEntity.ok(service.label(id)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("labels unavailable"));
    }
}
