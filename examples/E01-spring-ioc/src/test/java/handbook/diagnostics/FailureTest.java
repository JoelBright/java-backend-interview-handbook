package handbook.diagnostics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Primary;

import static org.assertj.core.api.Assertions.assertThat;

class FailureTest {
    interface Gateway {}
    static class Bank implements Gateway {}
    static class Wallet implements Gateway {}
    record Checkout(Gateway gateway) {}
    record A(B b) {}
    record B(A a) {}

    static class Inventory {
        boolean available(int count) { return count > 0 && count <= 2; }
    }
    static class Pricing {
        long quote(int count) { return 500L * count; }
    }
    record QuoteService(Inventory inventory, Pricing pricing) {
        long total(int count) {
            if (!inventory.available(count)) throw new IllegalArgumentException("unavailable");
            return pricing.quote(count);
        }
    }

    @Test
    void coordinatorRemovesTheCycle() {
        runner.withBean(Inventory.class).withBean(Pricing.class).withBean(QuoteService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(QuoteService.class).total(2)).isEqualTo(1000L);
                });
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner();

    @Test
    void noCandidate() {
        runner.withBean(Checkout.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).isInstanceOf(UnsatisfiedDependencyException.class)
                    .hasRootCauseExactlyInstanceOf(NoSuchBeanDefinitionException.class);
        });
    }

    @Test
    void twoCandidates() {
        runner.withBean(Checkout.class).withBean(Bank.class).withBean(Wallet.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseExactlyInstanceOf(NoUniqueBeanDefinitionException.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class Defaults {
        @Bean @Fallback Gateway backup() { return new Wallet(); }
        @Bean Gateway regular() { return new Bank(); }
    }

    @Test
    void regularWinsOverFallback() {
        runner.withUserConfiguration(Defaults.class).withBean(Checkout.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Checkout.class).gateway()).isInstanceOf(Bank.class);
                    assertThat(context.getBeansOfType(Gateway.class)).hasSize(2);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoDefaults {
        @Bean @Primary Gateway bank() { return new Bank(); }
        @Bean @Primary Gateway wallet() { return new Wallet(); }
    }

    @Test
    void twoPrimaryBeansConflict() {
        runner.withUserConfiguration(TwoDefaults.class).withBean(Checkout.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseExactlyInstanceOf(NoUniqueBeanDefinitionException.class);
                });
    }

    @Test
    void constructorCycle() {
        runner.withBean(A.class).withBean(B.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseExactlyInstanceOf(BeanCurrentlyInCreationException.class);
        });
    }
}
