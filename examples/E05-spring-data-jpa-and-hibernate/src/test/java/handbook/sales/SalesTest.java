package handbook.sales;

import jakarta.persistence.*;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;
import org.hibernate.LazyInitializationException;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = SalesTest.Config.class)
class SalesTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Config {}

    @Autowired Sales sales;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory factory;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    private Statistics stats;

    private <T> T tx(Supplier<T> action) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> action.get());
    }

    @BeforeEach
    void reset() {
        jdbc.execute("truncate table sale_line, sale");
        stats = factory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
    }

    private long seed() {
        return tx(() -> {
            var a = new Sale("Pune");
            a.add("A");
            a.add("B");
            var b = new Sale("Delhi");
            b.add("C");
            sales.saveAll(List.of(a, b, new Sale("Goa")));
            return a.id();
        });
    }

    @Test
    void identityAndDirtyChecking() {
        long id = seed();
        tx(() -> {
            var sale = em.find(Sale.class, id);
            assertThat(em.find(Sale.class, id)).isSameAs(sale);
            long before = sale.version();
            sale.redirect("Mumbai");
            em.flush();
            assertThat(sale.version()).isEqualTo(before + 1);
            em.clear();
            assertThat(em.contains(sale)).isFalse();
            return null;
        });
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Mumbai");
    }

    @Test
    void mergeReturnsManagedCopy() {
        long id = seed();
        Sale detached = tx(() -> em.find(Sale.class, id));
        detached.redirect("Kochi");
        tx(() -> {
            Sale managed = sales.save(detached);
            assertThat(managed).isNotSameAs(detached);
            assertThat(em.contains(managed)).isTrue();
            assertThat(em.contains(detached)).isFalse();
            return null;
        });
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Kochi");
    }

    @Test
    void rollbackAfterFlush() {
        long id = seed();
        assertThatThrownBy(() -> tx(() -> {
            em.find(Sale.class, id).redirect("Mumbai");
            em.flush();
            throw new IllegalStateException("cancel");
        })).isInstanceOf(IllegalStateException.class).hasMessage("cancel");
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Pune");
    }

    @Test
    void orphanAndCascade() {
        long id = seed();
        tx(() -> {
            em.find(Sale.class, id).removeFirst();
            return null;
        });
        assertThat(jdbc.queryForObject("select count(*) from sale_line", Long.class)).isEqualTo(2);
        tx(() -> {
            sales.deleteById(id);
            return null;
        });
        assertThat(jdbc.queryForObject("select count(*) from sale_line", Long.class)).isOne();
    }

    @Test
    void lazyOutsideContext() {
        long id = seed();
        Sale detached = tx(() -> em.find(Sale.class, id));
        assertThatThrownBy(detached::lineCount).isInstanceOf(LazyInitializationException.class);
    }

    private List<Integer> counts(List<Sale> rows) {
        return rows.stream().map(Sale::lineCount).toList();
    }

    @Test
    void compareReads() {
        seed();
        stats.clear();
        assertThat(tx(() -> counts(sales.roots()))).containsExactly(2, 1, 0);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(4);
        stats.clear();
        assertThat(tx(() -> counts(sales.details()))).containsExactly(2, 1, 0);
        assertThat(stats.getPrepareStatementCount()).isOne();
        stats.clear();
        var result = tx(sales::summaries);
        assertThat(result).extracting(Summary::lineCount).containsExactly(2L, 1L, 0L);
        assertThat(stats.getPrepareStatementCount()).isOne();
        assertThat(stats.getEntityLoadCount()).isZero();
    }

    @Test
    void staleWriter() {
        long id = seed();
        assertThatThrownBy(() -> tx(() -> {
            var stale = em.find(Sale.class, id);
            tx(() -> {
                em.find(Sale.class, id).redirect("Chennai");
                return null;
            });
            stale.redirect("Surat");
            em.flush();
            return null;
        })).isInstanceOf(OptimisticLockException.class);
        assertThat(tx(() -> em.find(Sale.class, id).destination())).isEqualTo("Chennai");
    }

    @Test
    void conflictingLock() {
        long id = seed();
        String sql = "select id from sale where id = ? for update nowait";
        tx(() -> {
            sales.forUpdate(id).orElseThrow();
            assertThatThrownBy(() -> tx(() -> jdbc.queryForObject(sql, Long.class, id)))
                    .isInstanceOf(DataAccessException.class)
                    .rootCause().isInstanceOfSatisfying(SQLException.class,
                            ex -> assertThat(ex.getSQLState()).isEqualTo("55P03"));
            return null;
        });
        assertThat(tx(() -> jdbc.queryForObject(sql, Long.class, id))).isEqualTo(id);
    }

    @Test
    void chunkedInsert() {
        tx(() -> {
            for (int i = 1; i <= 35; i++) {
                em.persist(new Sale("Depot-" + i));
                if (i % 16 == 0) {
                    em.flush();
                    em.clear();
                }
            }
            em.flush();
            em.clear();
            return null;
        });
        assertThat(stats.getEntityInsertCount()).isEqualTo(35);
        assertThat(sales.count()).isEqualTo(35);
    }
}
