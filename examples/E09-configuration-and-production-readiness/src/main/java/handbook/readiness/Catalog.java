package handbook.readiness;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.actuate.health.*;
import org.springframework.stereotype.Component;

@Component("catalog")
public class Catalog implements HealthIndicator {
    private final AtomicBoolean loaded = new AtomicBoolean();

    void setLoaded(boolean value) { loaded.set(value); }

    @Override
    public Health health() {
        return loaded.get() ? Health.up().build() : Health.outOfService().build();
    }
}
