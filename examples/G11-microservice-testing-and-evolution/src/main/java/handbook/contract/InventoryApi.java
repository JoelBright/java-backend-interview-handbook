package handbook.contract;

import java.util.Map;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication
class InventoryApi {}

@RestController
class InventoryController {
    private final JdbcTemplate db;
    InventoryController(JdbcTemplate db) { this.db = db; }

    @GetMapping("/stock/{sku}")
    ResponseEntity<Map<String,Object>> stock(@PathVariable String sku) {
        return db.query("select free from inventory where sku=?", (rs, n) -> rs.getInt(1), sku)
            .stream().findFirst()
            .map(free -> ResponseEntity.ok(Map.<String,Object>of("sku", sku,
                "available", free, "status", free > 0 ? "IN_STOCK" : "SOLD_OUT")))
            .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
