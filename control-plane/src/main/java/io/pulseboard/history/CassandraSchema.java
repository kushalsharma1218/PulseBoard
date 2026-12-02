package io.pulseboard.history;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.time.Duration;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Creates the keyspace/table on startup (idempotent). The session is built without a default keyspace,
 * so every statement uses fully-qualified names.
 *
 * <p>Partition = (monitor_id, day) bounds partition size (~2 regions x 2880 checks/day per monitor).
 * Clustering (ts DESC, region) puts newest first; including region in the key makes redelivery an upsert.
 */
@Component
public class CassandraSchema {

    static final String KEYSPACE = "pulseboard";
    static final String TABLE = KEYSPACE + ".check_results";

    private final CqlSession session;
    private final int replicationFactor;
    private final int ttlSeconds;

    public CassandraSchema(CqlSession session,
                           @Value("${pulseboard.cassandra.replication-factor:1}") int replicationFactor,
                           @Value("${pulseboard.cassandra.ttl-days:90}") int ttlDays) {
        this.session = session;
        this.replicationFactor = replicationFactor;
        this.ttlSeconds = ttlDays * 24 * 3600;
    }

    @PostConstruct
    void init() {
        ddl("CREATE KEYSPACE IF NOT EXISTS " + KEYSPACE
                + " WITH replication = {'class': 'SimpleStrategy', 'replication_factor': " + replicationFactor + "}");
        ddl("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                + "monitor_id uuid, day date, ts timestamp, region text, "
                + "up boolean, status_code int, latency_ms bigint, error text, "
                + "PRIMARY KEY ((monitor_id, day), ts, region)) "
                + "WITH CLUSTERING ORDER BY (ts DESC, region ASC) AND default_time_to_live = " + ttlSeconds);
    }

    /** Schema changes are slow (schema agreement); the driver's 2s default request timeout is too tight. */
    private void ddl(String cql) {
        session.execute(SimpleStatement.builder(cql).setTimeout(Duration.ofSeconds(60)).build());
    }
}
