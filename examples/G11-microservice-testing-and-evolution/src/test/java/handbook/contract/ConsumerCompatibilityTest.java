package handbook.contract;

import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ConsumerCompatibilityTest {
    @Test void currentConsumerWorksWithPreviousProvider() {
        var builder = RestClient.builder().baseUrl("https://stock.example.invalid");
        var mock = MockRestServiceServer.bindTo(builder).build();
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withSuccess("{\"sku\":\"P\",\"available\":4}", MediaType.APPLICATION_JSON));
        assertEquals(OptionalInt.of(4), new StockConsumer(builder.build(), true).available("P"));
        mock.verify();
    }

    @Test void incompatibleDataAndServiceFailureRemainVisible() {
        var builder = RestClient.builder().baseUrl("https://stock.example.invalid");
        var mock = MockRestServiceServer.bindTo(builder).build();
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withSuccess("{\"sku\":\"P\",\"available\":\"4\"}", MediaType.APPLICATION_JSON));
        mock.expect(requestTo("https://stock.example.invalid/stock/P"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var consumer = new StockConsumer(builder.build(), true);
        assertThrows(IllegalArgumentException.class, () -> consumer.available("P"));
        assertThrows(HttpServerErrorException.ServiceUnavailable.class, () -> consumer.available("P"));
        mock.verify();
    }
}
