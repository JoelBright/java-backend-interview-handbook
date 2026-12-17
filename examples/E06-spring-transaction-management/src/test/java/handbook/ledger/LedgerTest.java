package handbook.ledger;

import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = LedgerTest.Config.class)
class LedgerTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({Ledger.class, Audit.class, Relay.class})
    static class Config {}

    @Autowired Ledger ledger;
    @Autowired Relay relay;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;

    @BeforeEach
    void seed() {
        db.execute("truncate outbox, audit_log, wallet");
        db.update("insert into wallet values (1, 100)");
    }

    private long balance() {
        return db.queryForObject("select balance from wallet where id=1", Long.class);
    }

    private long audits() {
        return db.queryForObject("select count(*) from audit_log", Long.class);
    }

    private long pending() {
        return db.queryForObject("select count(*) from outbox where not sent", Long.class);
    }

    @Test
    void checkedDefault() {
        assertThatThrownBy(ledger::checked).isInstanceOf(IOException.class);
        assertThat(balance()).isEqualTo(90);
    }

    @Test
    void explicitRule() {
        assertThatThrownBy(ledger::strict).isInstanceOf(IOException.class);
        assertThat(balance()).isEqualTo(100);
    }

    @Test
    void joinedFailure() {
        assertThatThrownBy(() -> ledger.optionalAudit(false))
                .isInstanceOf(UnexpectedRollbackException.class);
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isZero();
    }

    @Test
    void savepoint() {
        ledger.optionalAudit(true);
        assertThat(balance()).isEqualTo(90);
        assertThat(audits()).isZero();
    }

    @Test
    void independent() {
        assertThatThrownBy(() -> ledger.cancel(false)).hasMessage("cancelled");
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isOne();
    }

    @Test
    void selfCall() {
        assertThatThrownBy(() -> ledger.cancel(true)).hasMessage("cancelled");
        assertThat(balance()).isEqualTo(100);
        assertThat(audits()).isZero();
    }

    @Test
    void atomicOutbox() {
        UUID id = UUID.randomUUID();
        ledger.pay(id, 20);
        assertThat(balance()).isEqualTo(80);
        assertThat(pending()).isOne();
        assertThatThrownBy(() -> ledger.pay(id, 20)).isInstanceOf(DuplicateKeyException.class);
        assertThat(balance()).isEqualTo(80);
        assertThat(pending()).isOne();
    }

    @Test
    void invalidAmounts() {
        assertThatThrownBy(() -> ledger.pay(UUID.randomUUID(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.pay(UUID.randomUUID(), 101))
                .hasMessage("debit rejected");
        assertThat(balance()).isEqualTo(100);
        assertThat(pending()).isZero();
    }

    @Test
    void lostAcknowledgement() {
        UUID id = UUID.randomUUID();
        ledger.pay(id, 100);
        var attempts = new ArrayList<UUID>();
        var applied = new HashSet<UUID>();
        assertThatThrownBy(() -> relay.deliver(id, event -> {
            attempts.add(event.id());
            applied.add(event.id());
            throw new IllegalStateException("ack lost");
        })).hasMessage("ack lost");
        assertThat(pending()).isOne();
        relay.deliver(id, event -> {
            assertThat(event).isEqualTo(new Relay.Event(id, 1, 100));
            attempts.add(event.id());
            applied.add(event.id());
        });
        relay.deliver(id, event -> fail("already marked sent"));
        assertThat(attempts).containsExactly(id, id);
        assertThat(applied).containsExactly(id);
        assertThat(pending()).isZero();
        assertThat(balance()).isZero();
    }

    private void readTwice(int level, long expectedSecond) {
        var reader = new TransactionTemplate(manager);
        reader.setIsolationLevel(level);
        var writer = new TransactionTemplate(manager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reader.executeWithoutResult(outer -> {
            assertThat(balance()).isEqualTo(100);
            writer.executeWithoutResult(inner -> ledger.pay(UUID.randomUUID(), 10));
            assertThat(balance()).isEqualTo(expectedSecond);
        });
        assertThat(balance()).isEqualTo(90);
    }

    @Test
    void readCommitted() {
        readTwice(TransactionDefinition.ISOLATION_READ_COMMITTED, 90);
    }

    @Test
    void repeatableRead() {
        readTwice(TransactionDefinition.ISOLATION_REPEATABLE_READ, 100);
    }
}
