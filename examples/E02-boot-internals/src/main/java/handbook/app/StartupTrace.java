package handbook.app;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class StartupTrace implements ApplicationRunner {
    private final List<String> steps = new CopyOnWriteArrayList<>();

    private void record(String step) {
        steps.add(step);
        System.out.println("E02 " + step);
    }

    @EventListener
    void server(ServletWebServerInitializedEvent event) {
        record("server " + event.getWebServer().getPort());
    }

    @EventListener
    void started(ApplicationStartedEvent event) { record("started"); }

    @Override public void run(ApplicationArguments args) { record("runner"); }

    @EventListener
    void ready(ApplicationReadyEvent event) { record("ready"); }

    List<String> steps() { return List.copyOf(steps); }
}
