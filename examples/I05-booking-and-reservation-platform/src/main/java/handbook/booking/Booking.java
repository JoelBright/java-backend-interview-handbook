package handbook.booking;

import java.sql.*;
import java.time.OffsetDateTime;

final class Booking {
    private final String url;
    interface DecisionClock {
        OffsetDateTime now(Connection c) throws SQLException;
    }

    private final DecisionClock clock;

    Booking(String url) {
        this(url, c -> {
            try (var s = c.createStatement(); var rows = s.executeQuery("select clock_timestamp()")) {
                rows.next();
                return rows.getObject(1, OffsetDateTime.class);
            }
        });
    }

    Booking(String url, DecisionClock clock) {
        this.url = url;
        this.clock = clock;
    }

    boolean hold(String id, String room, OffsetDateTime from, OffsetDateTime until,
                 OffsetDateTime expires) throws SQLException {
        try (var c = DriverManager.getConnection(url);
             var insert = c.prepareStatement("""
                insert into booking(id, room, stay, expires, state)
                values (?, ?, tstzrange(?, ?, '[)'), ?, 'held')
                """)) {
            insert.setString(1, id);
            insert.setString(2, room);
            insert.setObject(3, from);
            insert.setObject(4, until);
            insert.setObject(5, expires);
            return insert.executeUpdate() == 1;
        } catch (SQLException conflict) {
            if ("23P01".equals(conflict.getSQLState())) return false;
            throw conflict;
        }
    }

    boolean confirm(String id) throws SQLException {
        return change(id, "update booking set state='confirmed' where id=? and state='held' and expires>?");
    }

    boolean expire(String id) throws SQLException {
        return change(id, "update booking set state='expired' where id=? and state='held' and expires<=?");
    }

    private boolean change(String id, String sql) throws SQLException {
        try (var c = DriverManager.getConnection(url)) {
            c.setAutoCommit(false);
            try (var lock = c.prepareStatement("select id from booking where id=? for update");
                 var update = c.prepareStatement(sql)) {
                lock.setQueryTimeout(10);
                lock.setString(1, id);
                try (var rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        c.rollback();
                        return false;
                    }
                }
                update.setString(1, id);
                update.setObject(2, clock.now(c));
                boolean changed = update.executeUpdate() == 1;
                c.commit();
                return changed;
            } catch (SQLException | RuntimeException failure) {
                try {
                    c.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }
}
