package handbook.reservations;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

interface ReservationContract {
    record Reply(int status, String contentType, String body) {}
    Reply post(String json) throws Exception;

    private void check(Reply response, int status, String outcome) throws Exception {
        assertThat(response.status()).isEqualTo(status);
        assertThat(response.contentType()).startsWith("application/json");
        var json = new ObjectMapper().readTree(response.body());
        assertThat(json.path("reference").asText()).isEqualTo("TEAM");
        assertThat(json.path("outcome").asText()).isEqualTo(outcome);
    }

    @Test
    default void createThenDuplicate() throws Exception {
        String request = """
                {"reference":"TEAM","seats":1}
                """;
        check(post(request), 201, "reserved");
        check(post(request), 409, "duplicate");
    }

    @Test
    default void rejectInvalid() throws Exception {
        assertThat(post("""
                {"reference":"BAD","seats":7}
                """).status()).isEqualTo(400);
    }
}
