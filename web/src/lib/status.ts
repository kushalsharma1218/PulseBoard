import type { CheckResult, Monitor, MonitorOverview, PublicState, PublicStatusView } from '../types';

export type MonitorState = 'up' | 'failing' | 'down' | 'paused' | 'waiting';

/** What a monitor's owner should know first: is there an incident, did the last check fail, or is all well. */
export function monitorState(m: Pick<MonitorOverview, 'enabled' | 'latestResult' | 'incidents'>): MonitorState {
  if (!m.enabled) return 'paused';
  if (m.incidents.some((i) => i.status === 'OPEN')) return 'down';
  if (!m.latestResult) return 'waiting';
  return m.latestResult.up ? 'up' : 'failing';
}

export const stateLabel: Record<MonitorState, string> = {
  up: 'Up',
  failing: 'Failing checks',
  down: 'Down',
  paused: 'Paused',
  waiting: 'Waiting for first check',
};

export const publicStateLabel: Record<PublicState, string> = {
  UP: 'Working',
  DEGRADED: 'Having trouble',
  DOWN: 'Down',
  UNKNOWN: 'No data yet',
};

/** Share of checks that were up, as a percentage with one decimal, or null with no checks. */
export function uptimePercent(results: CheckResult[]): number | null {
  if (results.length === 0) return null;
  const up = results.filter((r) => r.up).length;
  return Math.round((up / results.length) * 1000) / 10;
}

/** Median response time of successful checks, in ms. */
export function medianLatency(results: CheckResult[]): number | null {
  const ms = results.filter((r) => r.up).map((r) => r.latencyMs).sort((a, b) => a - b);
  if (ms.length === 0) return null;
  const mid = Math.floor(ms.length / 2);
  return ms.length % 2 ? ms[mid] : Math.round((ms[mid - 1] + ms[mid]) / 2);
}

/** "just now", "42 seconds ago", "5 minutes ago", "3 hours ago", "2 days ago". */
export function timeAgo(iso: string | null | undefined, now: Date = new Date()): string {
  if (!iso) return 'never';
  const seconds = Math.max(0, Math.round((now.getTime() - new Date(iso).getTime()) / 1000));
  if (seconds < 5) return 'just now';
  const units: [number, string][] = [[86400, 'day'], [3600, 'hour'], [60, 'minute'], [1, 'second']];
  for (const [size, name] of units) {
    if (seconds >= size) {
      const n = Math.floor(seconds / size);
      return `${n} ${name}${n === 1 ? '' : 's'} ago`;
    }
  }
  return 'just now';
}

export function formatInterval(seconds: number): string {
  if (seconds % 3600 === 0) return seconds === 3600 ? 'every hour' : `every ${seconds / 3600} hours`;
  if (seconds % 60 === 0) return seconds === 60 ? 'every minute' : `every ${seconds / 60} minutes`;
  return `every ${seconds} seconds`;
}

export function formatDuration(fromIso: string, toIso: string | null, now: Date = new Date()): string {
  const end = toIso ? new Date(toIso) : now;
  const minutes = Math.max(0, Math.round((end.getTime() - new Date(fromIso).getTime()) / 60000));
  if (minutes < 1) return 'under a minute';
  if (minutes < 60) return `${minutes} min`;
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return m ? `${h} h ${m} min` : `${h} h`;
}

/** The headline on a public status page. */
export function headline(view: PublicStatusView): string {
  const down = view.monitors.filter((m) => m.state === 'DOWN').map((m) => m.name);
  switch (view.overall) {
    case 'UP':
      return 'Everything is working';
    case 'DOWN':
      if (down.length === 1) return `${down[0]} is down`;
      if (down.length === view.monitors.length) return 'All services are down';
      return `${down.length} services are down`;
    case 'DEGRADED':
      return 'Some services are having trouble';
    default:
      return 'Waiting for the first checks';
  }
}

/** Turns a title into a status page address: "Acme Status" -> "acme-status". */
export function slugify(title: string): string {
  return title
    .toLowerCase()
    .normalize('NFKD')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 63)
    .replace(/-+$/, '');
}

export const SLUG_PATTERN = /^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$/;

/** "Status 200, contains "ok", under 2000 ms": what a check needs to count as up. */
export function healthyWhen(m: Pick<Monitor, 'expectedStatus' | 'bodyContains' | 'slowAfterMs'>): string {
  const parts = [`Status ${m.expectedStatus}`];
  if (m.bodyContains) parts.push(`response contains “${m.bodyContains}”`);
  if (m.slowAfterMs) parts.push(`answers within ${m.slowAfterMs} ms`);
  return parts.join(', ');
}
