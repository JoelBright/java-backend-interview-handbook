package handbook.ledger;

import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;

public class Relay {
    public record Event(UUID id, int wallet, long amount) {}
    private final JdbcTemplate db;

    public Relay(JdbcTemplate db) { this.db = db; }

    public void deliver(UUID id, Consumer<Event> send) {
        var rows = db.query("""
                select event_id, wallet_id, amount from outbox
                where event_id = ? and not sent
                """, (rs, row) -> new Event(rs.getObject(1, UUID.class),
                        rs.getInt(2), rs.getLong(3)), id);
        if (rows.isEmpty()) return;
        send.accept(rows.getFirst());
        db.update("update outbox set sent = true where event_id = ?", id);
    }
}
