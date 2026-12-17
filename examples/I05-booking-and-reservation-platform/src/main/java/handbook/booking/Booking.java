package handbook.booking;

import java.sql.*;
import java.time.OffsetDateTime;

final class Booking {
    private final String url;
    Booking(String url) { this.url = url; }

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

    boolean confirm(String id, OffsetDateTime time) throws SQLException {
        return change(id, time, "update booking set state='confirmed' where id=? and state='held' and expires>?");
    }

    boolean expire(String id, OffsetDateTime time) throws SQLException {
        return change(id, time, "update booking set state='expired' where id=? and state='held' and expires<=?");
    }

    private boolean change(String id, OffsetDateTime time, String sql) throws SQLException {
        try (var c = DriverManager.getConnection(url); var update = c.prepareStatement(sql)) {
            update.setString(1, id);
            update.setObject(2, time);
            return update.executeUpdate() == 1;
        }
    }
}
