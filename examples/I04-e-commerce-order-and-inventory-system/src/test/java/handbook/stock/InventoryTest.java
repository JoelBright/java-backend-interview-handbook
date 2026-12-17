package handbook.stock;

import java.sql.*;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InventoryTest {
    String isolatedUrl(String database) {
        return "jdbc:tc:postgresql:17-bookworm:///" + database;
    }

    void schema(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("create table sku_stock(sku text primary key, free integer not null check (free>=0))");
            s.execute("create table claim(id text primary key, sku text not null references sku_stock, state text not null)");
            s.execute("insert into sku_stock values ('P',1),('Q',1)");
        }
    }

    int free(Connection c) throws SQLException {
        try (var s = c.createStatement(); var rows = s.executeQuery("select free from sku_stock where sku='P'")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    @Test void competingClaimsAndIdempotentCompensation() throws Exception {
        String url = isolatedUrl("race");
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var store = new Inventory(url);
            var start = new CyclicBarrier(2);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var first = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return store.reserve("A","P"); });
                var second = executor.submit(() -> { start.await(5, TimeUnit.SECONDS); return store.reserve("B","P"); });
                String a = first.get(10, TimeUnit.SECONDS);
                String b = second.get(10, TimeUnit.SECONDS);
                assertEquals(Set.of("held","declined"), Set.of(a,b));
                String winner = a.equals("held") ? "A" : "B";
                String loser = a.equals("held") ? "B" : "A";
                assertEquals(0, free(keeper));
                assertEquals("held", store.reserve(winner,"P"));
                assertThrows(IllegalArgumentException.class, () -> store.reserve(winner,"Q"));
                assertFalse(store.release(loser));
                assertTrue(store.release(winner));
                assertFalse(store.release(winner));
                assertEquals(1, free(keeper));
                assertEquals("declined", store.reserve(loser,"P"));
                assertEquals("held", store.reserve("new-attempt","P"));
            }
        }
    }

    @Test void fulfilledReservationCannotBeReleased() throws Exception {
        String url = isolatedUrl("fulfill");
        try (var keeper = DriverManager.getConnection(url)) {
            schema(keeper);
            var store = new Inventory(url);
            assertEquals("held", store.reserve("M","P"));
            assertTrue(store.fulfill("M"));
            assertFalse(store.fulfill("M"));
            assertFalse(store.release("M"));
            assertEquals(0, free(keeper));
        }
    }
}
