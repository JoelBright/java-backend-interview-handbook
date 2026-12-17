package handbook.reservations;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Booking {
    private final Store store;

    public Booking(Store store) { this.store = store; }

    @Transactional
    public boolean reserve(String reference, int seats) {
        if (seats < 1 || seats > 6) throw new IllegalArgumentException("invalid party");
        return store.insert(reference, seats);
    }
}
