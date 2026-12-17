package handbook.stock;

import java.sql.*;

final class Inventory {
    private final String url;
    Inventory(String url) { this.url = url; }

    private Connection connection() throws SQLException { return DriverManager.getConnection(url); }

    String reserve(String id, String sku) throws SQLException {
        try (var c = connection()) {
            c.setAutoCommit(false);
            try {
                int inserted = update(c, "insert into claim values (?,?, 'creating') on conflict (id) do nothing",
                    id, sku);
                if (inserted == 0) {
                    try (var query = c.prepareStatement("select sku,state from claim where id=?")) {
                        query.setString(1, id);
                        try (var row = query.executeQuery()) {
                            if (!row.next() || !sku.equals(row.getString(1)))
                                throw new IllegalArgumentException("conflicting reservation identity");
                            String state = row.getString(2);
                            c.commit();
                            return state;
                        }
                    }
                }
                int changed = update(c, "update sku_stock set free=free-1 where sku=? and free>0", sku);
                String state = changed == 1 ? "held" : "declined";
                update(c, "update claim set state=? where id=?", state, id);
                c.commit();
                return state;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    boolean release(String id) throws SQLException {
        try (var c = connection()) {
            try (var update = c.prepareStatement("""
                with released as (
                  update claim set state='released' where id=? and state='held' returning sku
                )
                update sku_stock set free=free+1 from released where sku_stock.sku=released.sku
                """)) {
                update.setString(1, id);
                return update.executeUpdate() == 1;
            }
        }
    }

    boolean fulfill(String id) throws SQLException {
        try (var c = connection()) {
            return update(c, "update claim set state='fulfilled' where id=? and state='held'", id) == 1;
        }
    }

    private static int update(Connection c, String sql, String... parameters) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setString(i + 1, parameters[i]);
            return statement.executeUpdate();
        }
    }
}
