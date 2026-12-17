package handbook.readiness;

import org.springframework.boot.*;
import org.springframework.stereotype.Component;

@Component
public class LoadCatalog implements ApplicationRunner {
    private final Catalog catalog;

    public LoadCatalog(Catalog catalog) { this.catalog = catalog; }

    @Override
    public void run(ApplicationArguments args) {
        // Simulate completion of a required local warm-up.
        catalog.setLoaded(true);
    }
}
