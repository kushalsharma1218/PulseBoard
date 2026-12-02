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

/**
 * The per-page cap alone does not bound an instance (many pages x per-page cap), and a total cap alone lets one
 * owner's pages starve everyone else. Pages are owned by "owner-" + the slug's first character.
 */
class StatusStreamsCapTest {

    private StatusStreams streams(int perPage, int perOwner, int total) {
        StatusService service = mock(StatusService.class);
        when(service.view(anyString())).thenAnswer(inv -> Optional.of(new StatusPageView(inv.getArgument(0), "t",
                StatusPageView.State.UNKNOWN, List.of(), Instant.now())));
        when(service.ownerOf(anyString())).thenAnswer(inv -> Optional.of("owner-" + inv.<String>getArgument(0).charAt(0)));
        return new StatusStreams(service, new StatusProperties(5, perPage, perOwner, total, 20, 10, 15000));
    }

    private static void assert503(Runnable r) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
    }

    @Test
    void totalCapAcrossOwnersRejectsWith503() {
        StatusStreams s = streams(10, 10, 3);
        s.subscribe("a1");
        s.subscribe("b1");
        s.subscribe("c1");
        assert503(() -> s.subscribe("d1"));
        assertThat(s.totalSubscribers()).isEqualTo(3);
    }

    @Test
    void oneOwnerCannotUseTheWholeBudget() {
        StatusStreams s = streams(10, 2, 100);
        s.subscribe("a1");
        s.subscribe("a2");             // owner-a now at its share
        assert503(() -> s.subscribe("a3"));
        s.subscribe("b1");             // other owners are unaffected
        assertThat(s.totalSubscribers()).isEqualTo(3);
    }

    @Test
    void perPageCapStillApplies() {
        StatusStreams s = streams(1, 100, 100);
        s.subscribe("a1");
        assert503(() -> s.subscribe("a1"));
        s.subscribe("a2");
        assertThat(s.totalSubscribers()).isEqualTo(2);
    }
}
