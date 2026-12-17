package handbook.reservations;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@WebMvcTest(BookingApi.class)
class BookingSliceTest implements ReservationContract {
    @Autowired MockMvc mvc;
    @MockitoBean Booking service;

    @Override
    public Reply post(String json) throws Exception {
        var r = mvc.perform(MockMvcRequestBuilders.post("/reservations")
                .contentType("application/json").content(json)).andReturn().getResponse();
        return new Reply(r.getStatus(), r.getContentType(), r.getContentAsString());
    }

    @Override
    @Test
    public void createThenDuplicate() throws Exception {
        when(service.reserve("TEAM", 1)).thenReturn(true, false);
        ReservationContract.super.createThenDuplicate();
        verify(service, times(2)).reserve("TEAM", 1);
    }

    @Test
    void malformedNeverReachesService() throws Exception {
        assertThat(post("{").status()).isEqualTo(400);
        verifyNoInteractions(service);
    }
}
