import type { CheckResult } from '../types';

const W = 640;
const H = 180;
const PAD = 8;

/** Response time over the loaded checks. Failed checks are marked along the bottom edge. */
export function LatencyChart({ results }: { results: CheckResult[] }) {
  const points = [...results].reverse();
  if (points.length < 2) {
    return <p className="muted chart-empty">The chart appears after a few checks have run.</p>;
  }
  const t0 = new Date(points[0].checkedAt).getTime();
  const t1 = new Date(points[points.length - 1].checkedAt).getTime();
  const span = Math.max(1, t1 - t0);
  const ups = points.filter((p) => p.up);
  const max = Math.max(1, ...ups.map((p) => p.latencyMs));
  const x = (p: CheckResult) => PAD + ((new Date(p.checkedAt).getTime() - t0) / span) * (W - 2 * PAD);
  const y = (ms: number) => H - PAD - (ms / max) * (H - 3 * PAD);
  const line = ups.map((p) => `${x(p).toFixed(1)},${y(p.latencyMs).toFixed(1)}`).join(' ');

  return (
    <figure className="chart">
      <div className="chart-scale" aria-hidden="true">
        {ups.length > 0 && <><span>{max} ms</span><span>0</span></>}
      </div>
      <svg viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" role="img"
        aria-label={ups.length ? `Response time chart, slowest ${max} ms` : 'All checks failed'}>
        <line className="chart-axis" x1={PAD} x2={W - PAD} y1={H - PAD} y2={H - PAD} />
        <polyline className="chart-line" points={line} />
        {points.filter((p) => !p.up).map((p, i) => (
          <rect key={i} className="chart-fail" x={x(p) - 2} y={H - PAD - 10} width={4} height={10}>
            <title>{`${new Date(p.checkedAt).toLocaleString()}: ${p.error || `status ${p.statusCode}`}`}</title>
          </rect>
        ))}
      </svg>
      {ups.length === 0 && <p className="chart-note">Every check in this period failed, so there is no response time to show.</p>}
      <figcaption className="chart-times">
        <span>{new Date(t0).toLocaleTimeString()}</span>
        <span>{new Date(t1).toLocaleTimeString()}</span>
      </figcaption>
    </figure>
  );
}
