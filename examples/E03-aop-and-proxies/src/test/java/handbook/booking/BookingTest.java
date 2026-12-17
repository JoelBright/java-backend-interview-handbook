package handbook.booking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.*;

class BookingTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class))
            .withUserConfiguration(BookingConfig.class);

    private ApplicationContextRunner mode(boolean subclass) {
        return runner.withPropertyValues("spring.aop.proxy-target-class=" + subclass);
    }

    @Test
    void bootDefaultUsesSubclass() {
        runner.run(ctx -> assertThat(AopUtils.isCglibProxy(ctx.getBean(Seats.class))).isTrue());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalCall(boolean subclass) {
        mode(subclass).run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThat(AopUtils.isJdkDynamicProxy(seats)).isEqualTo(!subclass);
            assertThat(AopUtils.isCglibProxy(seats)).isEqualTo(subclass);
            assertThat(seats instanceof Inventory).isEqualTo(subclass);
            assertThat(seats.reserve(1)).isEqualTo(3);
            assertThat(seats.remaining()).isEqualTo(3);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot())
                    .containsExactly("enter", "return", "exit");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void selfCall(boolean subclass) {
        mode(subclass).run(ctx -> {
            assertThat(ctx.getBean(Seats.class).reservePair()).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void collaborator(boolean subclass) {
        mode(subclass).run(ctx -> {
            assertThat(ctx.getBean(PairBooking.class).book()).isEqualTo(2);
            assertThat(ctx.getBean(Seats.class).remaining()).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot())
                    .containsExactly("enter", "return", "exit");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failures(boolean subclass) {
        mode(subclass).run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThatThrownBy(() -> seats.reserve(0))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid count");
            assertThat(seats.reserve(4)).isZero();
            assertThatThrownBy(() -> seats.reserve(1))
                    .isInstanceOf(IllegalStateException.class).hasMessage("sold out");
            assertThat(seats.remaining()).isZero();
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).containsExactly(
                    "enter", "throw", "exit", "enter", "return", "exit",
                    "enter", "throw", "exit");
        });
    }

    @Test
    void disabledControl() {
        runner.withPropertyValues("spring.aop.auto=false").run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThat(AopUtils.isAopProxy(seats)).isFalse();
            assertThat(seats.reserve(2)).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).isEmpty();
        });
    }
}
