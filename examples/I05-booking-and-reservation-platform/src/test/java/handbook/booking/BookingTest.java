package handbook.booking;

import java.sql.*;
import java.time.OffsetDateTime;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BookingTest {
    static void schema(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("create extension btree_gist");
            s.execute("""
                create table booking (
                  id text primary key,
                  room text not null,
                  stay tstzrange not null check (not isempty(stay) and not lower_inf(stay) and not upper_inf(stay)),
                  expires timestamptz not null,
                  state text not null check (state in ('held','confirmed','expired')),
                  exclude using gist (room with =, stay with &&) where (state in ('held','confirmed'))
                )
                """);
        }
    }

    final OffsetDateTime start = OffsetDateTime.parse("2030-01-02T12:00:00Z");
    final OffsetDateTime end = start.plusHours(2);
    final OffsetDateTime expiry = start.minusDays(1);

    @Test void overlappingHoldsCompeteButAdjacentOrOtherRoomFits() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-race";
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var booking = new Booking(url);
            var barrier = new CyclicBarrier(2);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var a = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS);
                    return booking.hold("A","room1",start,end,expiry); });
                var b = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS);
                    return booking.hold("B","room1",start.plusMinutes(30),end,expiry); });
                assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            }
            assertTrue(booking.hold("C","room1",end,end.plusHours(1),expiry));
            assertTrue(booking.hold("D","room2",start,end,expiry));
            assertThrows(SQLException.class, () -> booking.hold("E","room2",start,start,expiry));
        }
    }

    @Test void exactExpiryAndConfirmedHoldRules() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-expiry";
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var booking = new Booking(url);
            assertTrue(booking.hold("A","room1",start,end,expiry));
            assertFalse(booking.confirm("A",expiry));
            assertFalse(booking.expire("A",expiry.minusSeconds(1)));
            assertFalse(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertTrue(booking.expire("A",expiry));
            assertFalse(booking.expire("A",expiry));
            assertTrue(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertFalse(booking.confirm("A",expiry));
            assertTrue(booking.confirm("B",expiry));
            assertFalse(booking.expire("B",expiry.plusHours(1)));
            assertFalse(booking.hold("C","room1",start,end,expiry.plusHours(2)));
        }
    }
}
