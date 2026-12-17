package handbook.readiness;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(DispatchSettings.class)
public class ReadinessApp {
    public static void main(String[] args) {
        SpringApplication.run(ReadinessApp.class, args);
    }
}
