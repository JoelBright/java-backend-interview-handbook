package handbook.booking;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BookingConfig {
    @Bean
    Inventory inventory() {
        return new Inventory();
    }

    @Bean
    PairBooking pairs(Seats seats) {
        return new PairBooking(seats);
    }

    @Bean
    ReservationTrace trace() {
        return new ReservationTrace();
    }
}
