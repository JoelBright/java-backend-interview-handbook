package handbook.labels;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.servlet.DispatcherServlet;

import static org.assertj.core.api.Assertions.assertThat;

class LabelConditionsTest {
    private final AutoConfigurations config = AutoConfigurations.of(LabelAutoConfiguration.class);
    private final WebApplicationContextRunner web =
            new WebApplicationContextRunner().withConfiguration(config);

    @Test
    void absentFlagSelectsDefault() {
        web.run(ctx -> {
            assertThat(ctx).hasSingleBean(Labeler.class);
            assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("ORD-7");
        });
    }

    @Test
    void explicitEnableAndRelaxedBinding() {
        web.withPropertyValues("handbook.labels.enabled=true", "handbook.labels.prefix=OPS",
                "handbook.labels.include-version=true").run(ctx ->
                assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OPS-7-v1"));
    }

    @Test
    void disabledSkipsTheWholeConfiguration() {
        web.withPropertyValues("handbook.labels.enabled=false", "handbook.labels.prefix=bad")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class)
                            .doesNotHaveBean(LabelProperties.class);
                    var report = ConditionEvaluationReport.get(ctx.getBeanFactory());
                    var outcomes = report.getConditionAndOutcomesBySource()
                            .get(LabelAutoConfiguration.class.getName());
                    assertThat(outcomes).isNotNull();
                    assertThat(outcomes.isFullMatch()).isFalse();
                });
    }

    @Test
    void misspelledFlagValueDoesNotMatchTrue() {
        web.withPropertyValues("handbook.labels.enabled=treu")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }

    @Test
    void applicationBeanWinsEvenWithInvalidDefaultSettings() {
        web.withBean("custom", Labeler.class, () -> id -> "OWN-" + id)
                .withPropertyValues("handbook.labels.prefix=bad")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(Labeler.class)
                            .doesNotHaveBean("defaultLabeler").doesNotHaveBean(LabelProperties.class);
                    assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OWN-7");
                });
    }

    @Test
    void explicitDisableDoesNotRemoveAnApplicationBean() {
        web.withBean("custom", Labeler.class, () -> id -> "OWN-" + id)
                .withPropertyValues("handbook.labels.enabled=false")
                .run(ctx -> assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OWN-7"));
    }

    @Test
    void invalidPrefixFailsValidationWhenActive() {
        web.withPropertyValues("handbook.labels.prefix=bad").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class);
        });
    }

    @Test
    void nonWebContextBacksOff() {
        new ApplicationContextRunner().withConfiguration(config)
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }

    @Test
    void missingMvcClassBacksOff() {
        web.withClassLoader(new FilteredClassLoader(DispatcherServlet.class))
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }
}
