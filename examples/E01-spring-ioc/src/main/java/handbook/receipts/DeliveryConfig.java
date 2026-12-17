package handbook.receipts;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;

@Configuration(proxyBeanMethods = false)
class DeliveryConfig {
    @FunctionalInterface
    interface Sender {
        String accept(String paymentId);
    }

    @Bean
    @Primary
    Sender email() { return id -> "email/" + id; }

    @Bean
    @Qualifier("urgent")
    Sender sms() { return id -> "sms/" + id; }

    @Bean
    AtomicInteger sequence() { return new AtomicInteger(); }

    record Draft(int number) {}

    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    Draft draft(AtomicInteger sequence) { return new Draft(sequence.incrementAndGet()); }
}
