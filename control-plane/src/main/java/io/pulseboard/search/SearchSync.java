package io.pulseboard.search;

import io.pulseboard.monitor.MonitorRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Keeps the index in step with Postgres. Runs after commit and is best effort: an Elasticsearch outage must
 * never fail or roll back a monitor write. Drift is repaired by the startup reindex / MonitorIndexer.reindexAll().
 */
@Component
public class SearchSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SearchSync.class);

    private final MonitorIndexer indexer;
    private final MonitorRepository monitors;
    private final SearchProperties props;

    public SearchSync(MonitorIndexer indexer, MonitorRepository monitors, SearchProperties props) {
        this.indexer = indexer;
        this.monitors = monitors;
        this.props = props;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onChanged(MonitorChanged e) {
        try {
            monitors.findById(e.monitorId()).ifPresentOrElse(indexer::index, () -> indexer.delete(e.monitorId()));
        } catch (RuntimeException ex) {
            log.warn("search index not updated for monitor {} (will be repaired by reindex)", e.monitorId(), ex);
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            indexer.ensureIndex();
            if (props.reindexOnStartup()) log.info("reindexed {} monitors", indexer.reindexAll());
        } catch (RuntimeException ex) {
            log.warn("Elasticsearch unavailable at startup; search will be degraded until it is back", ex);
        }
    }

    @Configuration
    @EnableConfigurationProperties(SearchProperties.class)
    static class Props {}
}
