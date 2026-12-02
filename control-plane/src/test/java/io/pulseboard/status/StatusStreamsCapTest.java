package io.pulseboard.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** The per-page cap alone does not bound an instance: many pages x per-page cap. A total cap must. */
class StatusStreamsCapTest {

    private StatusStreams streams(int perPage, int total) {
        StatusService service = mock(StatusService.class);
        when(service.view(anyString())).thenAnswer(inv -> Optional.of(new StatusPageView(inv.getArgument(0), "t",
                StatusPageView.State.UNKNOWN, List.of(), Instant.now())));
        return new StatusStreams(service, new StatusProperties(5, perPage, total, 20, 15000));
    }

    @Test
    void totalCapAcrossPagesRejectsWith503() {
        StatusStreams s = streams(10, 3);
        s.subscribe("a");
        s.subscribe("b");
        s.subscribe("c");
        assertThatThrownBy(() -> s.subscribe("d"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
        assertThat(s.totalSubscribers()).isEqualTo(3);
    }

    @Test
    void perPageCapStillApplies() {
        StatusStreams s = streams(1, 100);
        s.subscribe("a");
        assertThatThrownBy(() -> s.subscribe("a")).isInstanceOf(ResponseStatusException.class);
        s.subscribe("b");
        assertThat(s.totalSubscribers()).isEqualTo(2);
    }
}
