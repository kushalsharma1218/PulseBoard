import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api';
import { CheckStrip } from '../components/CheckStrip';
import { StateMark } from '../components/StateMark';
import { formatInterval, medianLatency, monitorState, type MonitorState } from '../lib/status';
import { useLoad } from '../lib/useLoad';
import type { CheckResult, MonitorOverview } from '../types';

interface Row {
  monitor: MonitorOverview;
  state: MonitorState;
  history: CheckResult[];
}

const ORDER: MonitorState[] = ['down', 'failing', 'waiting', 'up', 'paused'];

async function loadRows(): Promise<Row[]> {
  const monitors = await api.overview();
  const histories = await Promise.all(monitors.map((m) => api.history(m.id, 30).catch(() => [])));
  return monitors
    .map((monitor, i) => ({ monitor, state: monitorState(monitor), history: histories[i] }))
    .sort((a, b) => ORDER.indexOf(a.state) - ORDER.indexOf(b.state) || a.monitor.name.localeCompare(b.monitor.name));
}

export function MonitorsPage() {
  const { data: rows, error, loading, reload } = useLoad(loadRows);

  useEffect(() => {
    const timer = window.setInterval(() => void reload(), 30_000);
    return () => window.clearInterval(timer);
  }, [reload]);

  const trouble = rows?.filter((r) => r.state === 'down' || r.state === 'failing').length ?? 0;

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Monitors</h1>
          {rows && rows.length > 0 && (
            <p className="lede">
              {trouble === 0 ? `All ${rows.filter((r) => r.state !== 'paused').length} active monitors are passing.`
                : `${trouble} of ${rows.length} need attention.`}
            </p>
          )}
        </div>
        <Link className="button" to="/app/monitors/new">Add monitor</Link>
      </div>

      {error && <p className="error" role="alert">{error}</p>}
      {loading && !rows && <p className="muted">Loading monitors…</p>}

      {rows && rows.length === 0 && (
        <section className="empty">
          <h2>Nothing is being watched yet</h2>
          <p>Add the address of a website or API endpoint. Pulseboard checks it on a schedule from each region you
            pick and tells you when it stops answering.</p>
          <Link className="button" to="/app/monitors/new">Add your first monitor</Link>
        </section>
      )}

      {rows && rows.length > 0 && (
        <ul className="monitor-list">
          {rows.map(({ monitor, state, history }) => {
            const median = medianLatency(history);
            return (
              <li key={monitor.id} className={`monitor-row row-${state}`}>
                <Link to={`/app/monitors/${monitor.id}`} className="monitor-link">
                  <span className="monitor-name">{monitor.name}</span>
                  <span className="monitor-url">{monitor.url}</span>
                </Link>
                <StateMark state={state} />
                <CheckStrip results={history} />
                <span className="monitor-meta">
                  <span>{median === null ? 'No timing yet' : `${median} ms typical`}</span>
                  <span className="muted">{formatInterval(monitor.intervalSeconds)}</span>
                </span>
              </li>
            );
          })}
        </ul>
      )}
    </>
  );
}
