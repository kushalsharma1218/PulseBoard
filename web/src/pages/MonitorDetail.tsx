import { useEffect } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { api } from '../api';
import { ConfirmButton } from '../components/ConfirmButton';
import { LatencyChart } from '../components/LatencyChart';
import { StateMark } from '../components/StateMark';
import {
  formatDuration, formatInterval, healthyWhen, medianLatency, monitorState, timeAgo, uptimePercent,
} from '../lib/status';
import { useLoad } from '../lib/useLoad';

export function MonitorDetailPage() {
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const { data, error, reload } = useLoad(async () => {
    const [monitor, history, incidents] = await Promise.all([api.monitor(id), api.history(id, 100), api.incidents(id)]);
    return { monitor, history, incidents };
  }, [id]);

  useEffect(() => {
    const timer = window.setInterval(() => void reload(), 15_000);
    return () => window.clearInterval(timer);
  }, [reload]);

  if (error) return <p className="error" role="alert">{error}</p>;
  if (!data) return <p className="muted">Loading…</p>;

  const { monitor, history, incidents } = data;
  const state = monitorState({ enabled: monitor.enabled, latestResult: history[0] ?? null, incidents });
  const uptime = uptimePercent(history);
  const median = medianLatency(history);

  const togglePause = async () => {
    // fields left out keep their saved values
    await api.updateMonitor(monitor.id, { name: monitor.name, url: monitor.url, enabled: !monitor.enabled });
    await reload();
  };

  return (
    <>
      <p className="back"><Link to="/app">Monitors</Link></p>
      <div className="page-head">
        <div>
          <h1>{monitor.name}</h1>
          <p className="lede monitor-url">{monitor.method} {monitor.url}</p>
        </div>
        <div className="actions">
          <Link className="button quiet" to={`/app/monitors/${monitor.id}/edit`}>Edit</Link>
          <button type="button" className="button quiet" onClick={togglePause}>
            {monitor.enabled ? 'Pause' : 'Resume'}
          </button>
          <ConfirmButton label="Delete" confirmLabel="Delete monitor" question="Delete this monitor and its history?"
            onConfirm={async () => {
              await api.deleteMonitor(monitor.id);
              navigate('/app');
            }} />
        </div>
      </div>

      <dl className="facts">
        <div><dt>Status</dt><dd><StateMark state={state} /></dd></div>
        <div><dt>{history.length ? `Uptime, last ${history.length} checks` : 'Uptime'}</dt><dd>{uptime === null ? 'No checks yet' : `${uptime}%`}</dd></div>
        <div><dt>Typical response</dt><dd>{median === null ? 'No timing yet' : `${median} ms`}</dd></div>
        <div><dt>Last checked</dt><dd>{timeAgo(history[0]?.checkedAt)}</dd></div>
        <div><dt>Schedule</dt><dd>{formatInterval(monitor.intervalSeconds)} from {monitor.regions.join(', ')}</dd></div>
        <div><dt>Healthy when</dt><dd>{healthyWhen(monitor)}</dd></div>
        {!!monitor.headerNames?.length && (
          <div><dt>Sends headers</dt><dd>{monitor.headerNames.join(', ')}</dd></div>
        )}
      </dl>

      <section className="block">
        <h2>Response time</h2>
        <LatencyChart results={history} />
      </section>

      <section className="block">
        <h2>Incidents</h2>
        {incidents.length === 0 ? (
          <p className="muted">No incidents. One opens after 3 failed checks within 2 minutes.</p>
        ) : (
          <table className="table">
            <thead><tr><th>Started</th><th>Lasted</th><th>Status</th></tr></thead>
            <tbody>
              {incidents.map((i) => (
                <tr key={i.id}>
                  <td>{new Date(i.openedAt).toLocaleString()}</td>
                  <td>{formatDuration(i.openedAt, i.resolvedAt)}{i.resolvedAt ? '' : ' so far'}</td>
                  <td>{i.status === 'OPEN' ? <span className="state state-down"><span className="state-dot" />Ongoing</span> : 'Resolved'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>

      <section className="block">
        <h2>Recent checks</h2>
        {history.length === 0 ? <p className="muted">The first check runs within one interval.</p> : (
          <table className="table">
            <thead><tr><th>Time</th><th>Region</th><th>Result</th><th className="num">Response</th></tr></thead>
            <tbody>
              {history.slice(0, 20).map((r, i) => (
                <tr key={r.checkedAt + r.region + i}>
                  <td>{new Date(r.checkedAt).toLocaleString()}</td>
                  <td>{r.region}</td>
                  <td className={r.up ? '' : 'text-down'}>{r.up ? `${r.statusCode} OK` : r.error || `Status ${r.statusCode}`}</td>
                  <td className="num">{r.latencyMs} ms</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
    </>
  );
}
