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

    @Test void lockWaitCrossesExpiry() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-wait";
        try (var holder = DriverManager.getConnection(url);
             var s = holder.createStatement()) {
            schema(holder);
            var booking = new Booking(url);
            OffsetDateTime arrival;
            try (var rows = s.executeQuery("select clock_timestamp()")) {
                assertTrue(rows.next());
                arrival = rows.getObject(1, OffsetDateTime.class);
            }
            var deadline = arrival.plusSeconds(3);
            assertTrue(booking.hold("A","room1",start,end,deadline));
            holder.setAutoCommit(false);
            s.execute("select id from booking where id='A' for update");
            try (var pool = Executors.newSingleThreadExecutor()) {
                var pending = pool.submit(() -> booking.confirm("A"));
                try {
                    boolean blocked = false;
                    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                    while (true) {
                        assertTrue(System.nanoTime() < limit, "deadline observation timed out");
                        try (var rows = s.executeQuery("""
                            select clock_timestamp() >= expires, exists (
                              select from pg_locks a
                              where not a.granted and pg_backend_pid() = any(pg_blocking_pids(a.pid))
                            ) from booking where id='A'
                            """)) {
                            assertTrue(rows.next());
                            if (rows.getBoolean(1)) break;
                            blocked |= rows.getBoolean(2);
                        }
                        Thread.sleep(25);
                    }
                    assertTrue(blocked, "confirmation must wait before expiry");
                } finally {
                    holder.rollback();
                }
                assertFalse(pending.get(5, TimeUnit.SECONDS));
            }
            assertTrue(booking.expire("A"));
            assertTrue(booking.hold("B","room1",start,end,deadline.plusHours(1)));
            assertFalse(booking.confirm("A"));
            assertTrue(booking.confirm("B"));
        }
    }

    @Test void exactExpiryAndConfirmedHoldRules() throws Exception {
        String url = "jdbc:tc:postgresql:17-bookworm:///range-expiry";
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var booking = new Booking(url, c -> expiry);
            var before = new Booking(url, c -> expiry.minusSeconds(1));
            var later = new Booking(url, c -> expiry.plusHours(1));
            assertTrue(booking.hold("A","room1",start,end,expiry));
            assertFalse(booking.confirm("A"));
            assertFalse(before.expire("A"));
            assertFalse(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertTrue(booking.expire("A"));
            assertFalse(booking.expire("A"));
            assertTrue(booking.hold("B","room1",start,end,expiry.plusHours(1)));
            assertFalse(booking.confirm("A"));
            assertTrue(booking.confirm("B"));
            assertFalse(later.expire("B"));
            assertFalse(booking.hold("C","room1",start,end,expiry.plusHours(2)));
        }
    }
}
