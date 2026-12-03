export interface AppConfig {
  oidcAuthority: string;
  clientId: string;
  regions: string[];
}

export interface Monitor {
  id: string;
  name: string;
  url: string;
  method: string;
  expectedStatus: number;
  intervalSeconds: number;
  regions: string[];
  enabled: boolean;
  createdAt: string;
  /** Names only: header values are never sent back. */
  headerNames?: string[];
  bodyContains?: string | null;
  slowAfterMs?: number | null;
}

export interface CheckResult {
  monitorId?: string;
  region: string;
  up: boolean;
  statusCode: number;
  latencyMs: number;
  error: string | null;
  checkedAt: string;
}

export interface Incident {
  id: string;
  status: 'OPEN' | 'RESOLVED';
  openedAt: string;
  resolvedAt: string | null;
}

export interface MonitorOverview extends Monitor {
  latestResult: CheckResult | null;
  incidents: Incident[];
}

export interface MonitorInput {
  name: string;
  url: string;
  method: string;
  expectedStatus: number;
  intervalSeconds: number;
  regions: string[];
  enabled: boolean;
  /** Replaces the saved headers; a null value keeps that header's saved value. */
  headers?: { name: string; value: string | null }[];
  /** Empty removes the check. */
  bodyContains?: string;
  /** 0 removes the limit. */
  slowAfterMs?: number;
}

/** On update, fields left out keep their saved values; name and url are always required. */
export type MonitorUpdate = Pick<MonitorInput, 'name' | 'url'> & Partial<MonitorInput>;

export interface StatusPageSummary {
  slug: string;
  title: string;
  url: string;
}

export type PublicState = 'UP' | 'DEGRADED' | 'DOWN' | 'UNKNOWN';

export interface PublicStatusView {
  slug: string;
  title: string;
  overall: PublicState;
  monitors: { name: string; state: PublicState; lastCheckedAt: string | null }[];
  generatedAt: string;
}

export interface Webhook {
  url: string;
  secret?: string;
  updatedAt: string;
}
