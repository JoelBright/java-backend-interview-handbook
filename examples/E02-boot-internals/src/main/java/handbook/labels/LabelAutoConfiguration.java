package handbook.labels;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.DispatcherServlet;

@AutoConfiguration
@ConditionalOnClass(DispatcherServlet.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "handbook.labels", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@ConditionalOnMissingBean(Labeler.class)
@EnableConfigurationProperties(LabelProperties.class)
public class LabelAutoConfiguration {
    @Bean
    Labeler defaultLabeler(LabelProperties properties) {
        String suffix = properties.includeVersion() ? "-v1" : "";
        return id -> properties.prefix() + "-" + id + suffix;
    }
}
