package io.pulseboard.status;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Registry of live SSE connections on this instance.
 *
 * <p>Each subscriber has its own "latest wins" slot and a serial drain task, so a slow or stalled client
 * only delays itself (and skips intermediate snapshots) and can never block other clients or reorder
 * its own updates.
 */
@Component
public class StatusStreams {

    private static final Logger log = LoggerFactory.getLogger(StatusStreams.class);
    private final class Subscriber {
        final String slug;
        final String owner;
        final SseEmitter emitter = new SseEmitter(props.maxStreamMinutes() * 60_000L);
        final AtomicReference<StatusPageView> pending = new AtomicReference<>();
        final AtomicBoolean draining = new AtomicBoolean();

        Subscriber(String slug, String owner) { this.slug = slug; this.owner = owner; }
    }

    private final StatusService service;
    private final StatusProperties props;
    private final Map<String, Set<Subscriber>> subs = new ConcurrentHashMap<>();
    /** Live connections per page owner. Guarded by {@code synchronized (subs)}. */
    private final Map<String, Integer> perOwner = new java.util.HashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public StatusStreams(StatusService service, StatusProperties props) {
        this.service = service;
        this.props = props;
    }

    public SseEmitter subscribe(String slug) {
        StatusPageView snapshot = service.view(slug)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String owner = service.ownerOf(slug).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Subscriber s = new Subscriber(slug, owner);
        var set = subs.computeIfAbsent(slug, k -> new CopyOnWriteArraySet<>());
        synchronized (subs) {   // cap checks + add must be atomic
            if (set.size() >= props.maxSubscribersPerPage()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "too many viewers on this page");
            }
            if (perOwner.getOrDefault(owner, 0) >= props.maxSubscribersPerOwner()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "too many viewers on these pages");
            }
            if (totalSubscribers() >= props.maxSubscribersTotal()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "too many live viewers");
            }
            set.add(s);
            perOwner.merge(owner, 1, Integer::sum);
        }
        Runnable cleanup = () -> remove(s);
        s.emitter.onCompletion(cleanup);
        s.emitter.onTimeout(cleanup);
        s.emitter.onError(t -> cleanup.run());
        push(s, snapshot);
        return s.emitter;
    }

    /** Called (on every instance) when a monitor's incident state changed. */
    public void onMonitorChanged(UUID monitorId) {
        for (String slug : service.slugsShowing(monitorId)) {
            var set = subs.get(slug);
            if (set == null || set.isEmpty()) continue;
            service.invalidate(slug);
            service.view(slug).ifPresent(view -> set.forEach(s -> push(s, view)));
        }
    }

    @Scheduled(fixedDelayString = "${pulseboard.status.heartbeat-millis:15000}")
    public void heartbeat() {
        subs.values().forEach(set -> set.forEach(s -> executor.execute(() -> {
            try {
                s.emitter.send(SseEmitter.event().comment("hb"));
            } catch (IOException | IllegalStateException e) {
                remove(s);
            }
        })));
    }

    public int subscriberCount(String slug) {
        var set = subs.get(slug);
        return set == null ? 0 : set.size();
    }

    public int totalSubscribers() {
        return subs.values().stream().mapToInt(Set::size).sum();
    }

    private void push(Subscriber s, StatusPageView view) {
        s.pending.set(view);
        if (s.draining.compareAndSet(false, true)) executor.execute(() -> drain(s));
    }

    private void drain(Subscriber s) {
        try {
            StatusPageView v;
            while ((v = s.pending.getAndSet(null)) != null) {
                s.emitter.send(SseEmitter.event().name("status").data(v, MediaType.APPLICATION_JSON));
            }
        } catch (IOException | IllegalStateException e) {
            remove(s);
        } finally {
            s.draining.set(false);
            if (s.pending.get() != null && s.draining.compareAndSet(false, true)) {
                executor.execute(() -> drain(s));
            }
        }
    }

    /**
     * Deregister only. The servlet container owns the connection's lifecycle: once it reported an error or
     * completion, touching the emitter from our threads is illegal (and unnecessary).
     */
    private void remove(Subscriber s) {
        var set = subs.get(s.slug);
        if (set != null && set.remove(s)) {   // remove() may run more than once per subscriber; count it once
            synchronized (subs) {
                perOwner.computeIfPresent(s.owner, (k, n) -> n <= 1 ? null : n - 1);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
        subs.values().forEach(set -> set.forEach(s -> {
            try {
                s.emitter.complete();
            } catch (IllegalStateException ignored) {
                // connection already finished
            }
        }));
    }
}
