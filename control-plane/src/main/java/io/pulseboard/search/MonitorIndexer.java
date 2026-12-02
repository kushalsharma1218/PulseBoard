package io.pulseboard.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.search.Hit;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * Elasticsearch side of monitor search. The index is a derived, rebuildable view: it only supplies candidate
 * ids; callers re-read those ids from Postgres, which stays the source of truth.
 */
@Component
public class MonitorIndexer {

    static final String INDEX = "monitors";
    private static final Logger log = LoggerFactory.getLogger(MonitorIndexer.class);

    public record MonitorDoc(String id, String ownerId, String name, String url, List<String> regions, boolean enabled) {
        static MonitorDoc of(Monitor m) {
            return new MonitorDoc(m.getId().toString(), m.getOwnerId(), m.getName(), m.getUrl(), m.regionList(), m.isEnabled());
        }
    }

    private final ElasticsearchClient es;
    private final MonitorRepository monitors;
    private final SearchProperties props;

    public MonitorIndexer(ElasticsearchClient es, MonitorRepository monitors, SearchProperties props) {
        this.es = es;
        this.monitors = monitors;
        this.props = props;
    }

    private Refresh refresh() { return props.refreshOnWrite() ? Refresh.WaitFor : Refresh.False; }

    public void ensureIndex() {
        try {
            if (es.indices().exists(e -> e.index(INDEX)).value()) return;
            es.indices().create(c -> c.index(INDEX).mappings(m -> m
                    .properties("ownerId", p -> p.keyword(k -> k))
                    .properties("name", p -> p.text(t -> t))
                    .properties("url", p -> p.text(t -> t))
                    .properties("regions", p -> p.keyword(k -> k))
                    .properties("enabled", p -> p.boolean_(b -> b))));
        } catch (ElasticsearchException e) {
            if (e.status() != 400) throw e;   // 400 = another instance created it first (resource_already_exists)
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void index(Monitor m) {
        try {
            es.index(i -> i.index(INDEX).id(m.getId().toString()).document(MonitorDoc.of(m)).refresh(refresh()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void delete(UUID id) {
        try {
            es.delete(d -> d.index(INDEX).id(id.toString()).refresh(refresh()));
        } catch (ElasticsearchException e) {
            if (e.status() != 404) throw e;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Rebuilds the index from Postgres (idempotent: documents are keyed by monitor id). */
    public int reindexAll() {
        ensureIndex();
        int total = 0;
        Page<Monitor> page;
        int n = 0;
        do {
            page = monitors.findAll(PageRequest.of(n++, 500));
            if (page.isEmpty()) break;
            BulkRequest.Builder bulk = new BulkRequest.Builder().refresh(refresh());
            for (Monitor m : page) {
                bulk.operations(op -> op.index(i -> i.index(INDEX).id(m.getId().toString()).document(MonitorDoc.of(m))));
            }
            try {
                var resp = es.bulk(bulk.build());
                if (resp.errors()) log.warn("some monitors failed to index during reindex");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            total += page.getNumberOfElements();
        } while (page.hasNext());
        return total;
    }

    /**
     * @return candidate monitor ids of this owner, best match first. The user's text is only ever used as
     *         match input (never parsed as query syntax).
     */
    public List<UUID> search(String ownerId, String text, int limit) {
        Query textQuery = Query.of(q -> q.bool(b -> b
                .should(s -> s.multiMatch(mm -> mm.query(text).fields("name^3", "url").fuzziness("AUTO")))
                .should(s -> s.matchPhrasePrefix(mp -> mp.field("name").query(text)))
                .minimumShouldMatch("1")));
        try {
            var resp = es.search(s -> s.index(INDEX).size(limit).query(q -> q.bool(b -> b
                    .filter(f -> f.term(t -> t.field("ownerId").value(ownerId)))
                    .must(textQuery))), MonitorDoc.class);
            return resp.hits().hits().stream().map(Hit::id).map(UUID::fromString).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
