package handbook.labels;

import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("handbook.labels")
public record LabelProperties(
        @DefaultValue("ORD") @Pattern(regexp = "[A-Z]{2,8}") String prefix,
        @DefaultValue("false") boolean includeVersion) {}
