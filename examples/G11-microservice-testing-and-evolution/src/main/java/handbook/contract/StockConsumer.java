package handbook.contract;

import java.util.OptionalInt;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.client.*;

final class StockConsumer {
    private final RestClient client;
    private final boolean checksStatus;

    StockConsumer(RestClient client, boolean checksStatus) {
        this.client = client;
        this.checksStatus = checksStatus;
    }

    OptionalInt available(String sku) {
        try {
            var json = client.get().uri("/stock/{sku}", sku).retrieve().body(JsonNode.class);
            if (json == null || !json.path("sku").asText("").equals(sku))
                throw new IllegalArgumentException("wrong identity");
            var quantity = json.path("available");
            if (!quantity.isIntegralNumber() || !quantity.canConvertToInt() || quantity.intValue() < 0)
                throw new IllegalArgumentException("invalid stock count");
            int units = quantity.intValue();
            if (checksStatus && json.has("status")
                    && !json.path("status").asText("").equals(units == 0 ? "SOLD_OUT" : "IN_STOCK"))
                throw new IllegalArgumentException("stock status disagrees");
            return OptionalInt.of(units);
        } catch (HttpClientErrorException.NotFound missing) {
            return OptionalInt.empty();
        }
    }
}
