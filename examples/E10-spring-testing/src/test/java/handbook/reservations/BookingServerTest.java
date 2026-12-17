package handbook.reservations;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingServerTest implements ReservationContract {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired Booking service;

    @Override
    public Reply post(String json) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/reservations"))
                .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var r = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Reply(r.statusCode(), r.headers().firstValue("Content-Type").orElse(""), r.body());
        }
    }

    private long count(String reference) {
        return db.queryForObject("select count(*) from reservations where reference = ?",
                Long.class, reference);
    }

    @AfterEach
    void cleanup() {
        if (TestTransaction.isActive()) {
            TestTransaction.flagForRollback();
            TestTransaction.end();
        }
        db.update("delete from reservations where reference in ('TEAM','BAD','LOCAL','HTTP')");
    }

    @Test
    @Transactional
    void differentTransactions() throws Exception {
        assertThat(service.reserve("LOCAL", 2)).isTrue();
        assertThat(count("LOCAL")).isOne();
        assertThat(post("""
                {"reference":"HTTP","seats":2}
                """).status()).isEqualTo(201);
        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertThat(count("LOCAL")).isZero();
        assertThat(count("HTTP")).isOne();
    }

    @Test
    void firstWriteWins() throws Exception {
        assertThat(service.reserve("TEAM", 2)).isTrue();
        assertThat(service.reserve("TEAM", 4)).isFalse();
        assertThat(count("TEAM")).isOne();
        assertThat(db.queryForObject("select seats from reservations where reference = 'TEAM'",
                Integer.class)).isEqualTo(2);
    }
}
