import { describe, expect, it } from 'vitest';
import {
  healthyWhen,
  formatDuration, formatInterval, headline, medianLatency, monitorState, slugify, timeAgo, uptimePercent,
} from './status';
import type { CheckResult, PublicStatusView } from '../types';

const check = (up: boolean, latencyMs = 100): CheckResult => ({
  region: 'us-east', up, statusCode: up ? 200 : 500, latencyMs, error: up ? null : 'boom',
  checkedAt: '2026-12-03T10:00:00Z',
});

describe('monitorState', () => {
  const base = { enabled: true, latestResult: check(true), incidents: [] };

  it('is paused when disabled, whatever else is true', () => {
    expect(monitorState({ ...base, enabled: false, incidents: [{ id: '1', status: 'OPEN', openedAt: '', resolvedAt: null }] }))
      .toBe('paused');
  });

  it('is down while an incident is open, even if the latest check passed', () => {
    expect(monitorState({ ...base, incidents: [{ id: '1', status: 'OPEN', openedAt: '', resolvedAt: null }] })).toBe('down');
  });

  it('is failing when the latest check failed but no incident is open yet', () => {
    expect(monitorState({ ...base, latestResult: check(false) })).toBe('failing');
  });

  it('is waiting before the first check, and up after a good one', () => {
    expect(monitorState({ ...base, latestResult: null })).toBe('waiting');
    expect(monitorState(base)).toBe('up');
  });
});

describe('uptime and latency', () => {
  it('counts the share of checks that were up', () => {
    expect(uptimePercent([check(true), check(true), check(false)])).toBe(66.7);
    expect(uptimePercent([])).toBeNull();
  });

  it('takes the median of successful checks only', () => {
    expect(medianLatency([check(true, 100), check(true, 300), check(false, 9000)])).toBe(200);
    expect(medianLatency([check(true, 50), check(true, 70), check(true, 400)])).toBe(70);
    expect(medianLatency([check(false)])).toBeNull();
  });
});

describe('formatting', () => {
  const now = new Date('2026-12-03T10:00:00Z');

  it('describes how long ago something happened', () => {
    expect(timeAgo('2026-12-03T09:59:58Z', now)).toBe('just now');
    expect(timeAgo('2026-12-03T09:59:18Z', now)).toBe('42 seconds ago');
    expect(timeAgo('2026-12-03T09:59:00Z', now)).toBe('1 minute ago');
    expect(timeAgo('2026-12-03T07:00:00Z', now)).toBe('3 hours ago');
    expect(timeAgo(null, now)).toBe('never');
  });

  it('describes check intervals and incident durations', () => {
    expect(formatInterval(30)).toBe('every 30 seconds');
    expect(formatInterval(60)).toBe('every minute');
    expect(formatInterval(300)).toBe('every 5 minutes');
    expect(formatInterval(7200)).toBe('every 2 hours');
    expect(formatDuration('2026-12-03T08:00:00Z', '2026-12-03T09:25:00Z')).toBe('1 h 25 min');
    expect(formatDuration('2026-12-03T09:58:00Z', null, now)).toBe('2 min');
  });

  it('turns a title into a valid page address', () => {
    expect(slugify('Acme Status')).toBe('acme-status');
    expect(slugify('  Café & API (prod)! ')).toBe('cafe-api-prod');
  });
});

describe('public headline', () => {
  const view = (overall: PublicStatusView['overall'], states: PublicStatusView['overall'][]): PublicStatusView => ({
    slug: 's', title: 'T', overall, generatedAt: '',
    monitors: states.map((state, i) => ({ name: `Service ${i + 1}`, state, lastCheckedAt: null })),
  });

  it('names the service when exactly one is down', () => {
    expect(headline(view('DOWN', ['UP', 'DOWN']))).toBe('Service 2 is down');
  });

  it('counts services when several are down', () => {
    expect(headline(view('DOWN', ['DOWN', 'DOWN', 'UP']))).toBe('2 services are down');
    expect(headline(view('DOWN', ['DOWN', 'DOWN']))).toBe('All services are down');
  });

  it('says all is well, or that it is still waiting', () => {
    expect(headline(view('UP', ['UP']))).toBe('Everything is working');
    expect(headline(view('UNKNOWN', ['UNKNOWN']))).toBe('Waiting for the first checks');
  });
});

describe('healthyWhen', () => {
  it('names only the status when nothing else is set', () => {
    expect(healthyWhen({ expectedStatus: 200, bodyContains: null, slowAfterMs: null })).toBe('Status 200');
  });

  it('lists the body check and the time limit', () => {
    expect(healthyWhen({ expectedStatus: 204, bodyContains: 'ok', slowAfterMs: 1500 }))
      .toBe('Status 204, response contains “ok”, answers within 1500 ms');
  });
});
