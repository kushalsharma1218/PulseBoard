package io.pulseboard.history;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import io.pulseboard.scheduler.CheckResult;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

@Component
@DependsOn("cassandraSchema")
public class ResultStore {

    private final CqlSession session;
    private final PreparedStatement insert;
    private final PreparedStatement select;

    public ResultStore(CqlSession session) {
        this.session = session;
        this.insert = session.prepare("INSERT INTO " + CassandraSchema.TABLE
                + " (monitor_id, day, ts, region, up, status_code, latency_ms, error) VALUES (?,?,?,?,?,?,?,?)");
        this.select = session.prepare("SELECT ts, region, up, status_code, latency_ms, error FROM "
                + CassandraSchema.TABLE + " WHERE monitor_id = ? AND day = ? AND ts >= ? AND ts <= ? LIMIT ?");
    }

    /** Idempotent: the same (monitor, ts, region) always maps to the same row. */
    public void save(CheckResult r) {
        session.execute(insert.bind(r.monitorId(), day(r.checkedAt()), r.checkedAt(), r.region(),
                r.up(), r.statusCode(), r.latencyMs(), r.error() == null ? "" : r.error()));
    }

    /** Newest first, at most {@code limit} rows, from {@code from} to {@code to} inclusive. */
    public List<CheckResult> history(UUID monitorId, Instant from, Instant to, int limit) {
        List<CheckResult> out = new ArrayList<>();
        for (LocalDate d = day(to); !d.isBefore(day(from)) && out.size() < limit; d = d.minusDays(1)) {
            for (Row row : session.execute(select.bind(monitorId, d, from, to, limit - out.size()))) {
                out.add(new CheckResult(monitorId, row.getString("region"), row.getBoolean("up"),
                        row.getInt("status_code"), row.getLong("latency_ms"), row.getString("error"),
                        row.getInstant("ts")));
            }
        }
        return out;
    }

    private static LocalDate day(Instant t) { return t.atZone(ZoneOffset.UTC).toLocalDate(); }
}
