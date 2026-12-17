package handbook.dispatch;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
public class Quotes {
    @GetMapping("/quotes/{id}")
    public Mono<String> quote(@PathVariable("id") int id) {
        if (id <= 0) return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        return Mono.just("quote-" + id);
    }
}
