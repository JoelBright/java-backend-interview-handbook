package handbook.ledger;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class Audit {
    private final JdbcTemplate db;

    public Audit(JdbcTemplate db) { this.db = db; }

    @Transactional
    public void required() {
        writeThenFail();
    }

    @Transactional(propagation = Propagation.NESTED)
    public void nested() {
        writeThenFail();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void independent() {
        db.update("insert into audit_log values ('attempt')");
    }

    private void writeThenFail() {
        db.update("insert into audit_log values ('discard')");
        throw new IllegalStateException("audit rejected");
    }
}
