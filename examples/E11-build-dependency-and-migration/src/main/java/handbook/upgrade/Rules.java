package handbook.upgrade;

import jakarta.validation.constraints.*;
import java.util.Set;
import javax.crypto.Mac;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class Rules {
    public record Command(@NotBlank String code, @Min(1) int quantity) {}

    @Bean
    SecurityFilterChain routes(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/status").permitAll()
                .anyRequest().denyAll()).build();
    }

    public Set<Class<?>> apiTypes() {
        return Set.of(NotBlank.class, Mac.class);
    }
}
