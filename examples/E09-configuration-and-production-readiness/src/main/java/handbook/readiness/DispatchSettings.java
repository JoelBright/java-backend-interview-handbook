package handbook.readiness;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("dispatch")
@Validated
public record DispatchSettings(@Min(1) @Max(64) int capacity, @NotBlank String zone) {}
