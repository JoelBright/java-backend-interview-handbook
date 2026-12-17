package handbook.contract;

import java.util.OptionalInt;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes=InventoryApi.class, webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"server.address=127.0.0.1",
        "spring.datasource.url=jdbc:tc:postgresql:17-bookworm:///contract",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"})
class ProviderContractTest {
    @Autowired JdbcTemplate db;
    @LocalServerPort int port;

    @BeforeEach void fixture() {
        db.execute("create table inventory (sku text primary key, free integer not null check (free>=0))");
        db.update("insert into inventory values ('P',4),('Q',0)");
    }

    @Test void bothConsumersVerifyCurrentProvider() {
        var client = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
        for (boolean current : new boolean[]{false,true}) {
            var consumer = new StockConsumer(client, current);
            assertEquals(OptionalInt.of(4), consumer.available("P"));
            assertEquals(OptionalInt.of(0), consumer.available("Q"));
            assertEquals(OptionalInt.empty(), consumer.available("unknown"));
        }
    }
}
