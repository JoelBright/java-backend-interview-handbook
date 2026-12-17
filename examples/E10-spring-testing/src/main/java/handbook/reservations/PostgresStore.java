package handbook.reservations;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PostgresStore implements Store {
    private final JdbcTemplate db;

    public PostgresStore(JdbcTemplate db) { this.db = db; }

    @Override
    public boolean insert(String reference, int seats) {
        return db.update("""
                insert into reservations(reference, seats) values (?, ?)
                on conflict (reference) do nothing
                """, reference, seats) == 1;
    }
}
