package handbook.reservations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingTest {
    @Mock Store store;

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 7})
    void invalid(int seats) {
        assertThatThrownBy(() -> new Booking(store).reserve("TEAM", seats))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store);
    }

    @Test
    void forwardsResult() {
        when(store.insert("TEAM", 6)).thenReturn(true, false);
        var service = new Booking(store);
        assertThat(service.reserve("TEAM", 6)).isTrue();
        assertThat(service.reserve("TEAM", 6)).isFalse();
        verify(store, times(2)).insert("TEAM", 6);
    }
}
