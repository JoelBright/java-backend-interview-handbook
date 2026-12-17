package handbook.ledger;

import java.io.IOException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class Ledger {
    private final JdbcTemplate db;
    private final Audit audit;

    public Ledger(JdbcTemplate db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    private void debit(long amount) {
        if (amount <= 0) throw new IllegalArgumentException("positive amount required");
        int rows = db.update("""
                update wallet set balance = balance - ?
                where id = 1 and balance >= ?
                """, amount, amount);
        if (rows != 1) throw new IllegalStateException("debit rejected");
    }

    @Transactional
    public void pay(UUID eventId, long amount) {
        debit(amount);
        db.update("insert into outbox(event_id, wallet_id, amount) values (?, 1, ?)",
                eventId, amount);
    }

    @Transactional
    public void checked() throws IOException {
        debit(10);
        throw new IOException("receipt failed");
    }

    @Transactional(rollbackFor = IOException.class)
    public void strict() throws IOException {
        debit(10);
        throw new IOException("receipt failed");
    }

    @Transactional
    public void optionalAudit(boolean savepoint) {
        debit(10);
        try {
            if (savepoint) audit.nested();
            else audit.required();
        } catch (IllegalStateException rejected) {
            // Intentionally let the outer method return normally.
        }
    }

    @Transactional
    public void cancel(boolean selfCall) {
        debit(10);
        if (selfCall) localAttempt();
        else audit.independent();
        throw new IllegalStateException("cancelled");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void localAttempt() {
        db.update("insert into audit_log values ('attempt')");
    }
}
