import type { CheckResult } from '../types';

interface Props {
  /** Newest first, as the API returns them. */
  results: CheckResult[];
  slots?: number;
}

const BAR = 4;
const GAP = 2;
const HEIGHT = 32;

/**
 * One bar per recent check, oldest on the left. Failed checks are full height in red; successful ones are
 * as tall as they were slow, so a creeping response time is visible before anything fails.
 */
export function CheckStrip({ results, slots = 30 }: Props) {
  const recent = results.slice(0, slots).reverse();
  const slowest = Math.max(1, ...recent.filter((r) => r.up).map((r) => r.latencyMs));
  const empty = slots - recent.length;
  const failed = recent.filter((r) => !r.up).length;
  const label = recent.length === 0
    ? 'No checks yet'
    : `Last ${recent.length} checks: ${failed === 0 ? 'all passed' : `${failed} failed`}`;

  return (
    <svg className="strip" viewBox={`0 0 ${slots * (BAR + GAP) - GAP} ${HEIGHT}`} role="img" aria-label={label}>
      {Array.from({ length: empty }, (_, i) => (
        <rect key={`e${i}`} className="strip-empty" x={i * (BAR + GAP)} y={HEIGHT - 3} width={BAR} height={3} rx={1} />
      ))}
      {recent.map((r, i) => {
        const h = r.up ? Math.max(6, Math.round((r.latencyMs / slowest) * HEIGHT)) : HEIGHT;
        return (
          <rect key={r.checkedAt + r.region + i} className={r.up ? 'strip-up' : 'strip-down'}
            x={(empty + i) * (BAR + GAP)} y={HEIGHT - h} width={BAR} height={h} rx={1}>
            <title>{`${new Date(r.checkedAt).toLocaleString()} ${r.region}: ${r.up ? `${r.latencyMs} ms` : r.error || `status ${r.statusCode}`}`}</title>
          </rect>
        );
      })}
    </svg>
  );
}
