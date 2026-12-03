import { accessToken, signIn } from './auth';
import type {
  CheckResult, Incident, Monitor, MonitorInput, MonitorOverview, MonitorUpdate, StatusPageSummary, Webhook,
} from './types';

export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly fields: Record<string, string> = {}) {
    super(message);
  }
}

/** Turns an error response into a sentence a person can act on. */
export async function readError(res: Response): Promise<ApiError> {
  let message = '';
  let fields: Record<string, string> = {};
  try {
    const body = await res.json();
    message = typeof body.error === 'string' ? body.error : '';
    fields = body.fields && typeof body.fields === 'object' ? body.fields : {};
  } catch {
    // not JSON; fall through to the status-based message
  }
  if (!message) {
    message = res.status === 404 ? 'Not found.'
      : res.status === 403 ? 'You do not have access to this.'
      : res.status >= 500 ? 'The server ran into a problem. Try again in a moment.'
      : `Request failed (${res.status}).`;
  }
  message = message.charAt(0).toUpperCase() + message.slice(1);
  return new ApiError(message, res.status, fields);
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = await accessToken();
  if (!token) {
    await signIn();
    throw new ApiError('Signing you in again.', 401);
  }
  const res = await fetch(path, {
    ...init,
    headers: {
      Accept: 'application/json',
      Authorization: `Bearer ${token}`,
      ...(init.body ? { 'Content-Type': 'application/json' } : {}),
      ...init.headers,
    },
  });
  if (res.status === 401) {
    await signIn();
    throw new ApiError('Your session ended. Signing you in again.', 401);
  }
  if (!res.ok) throw await readError(res);
  if (res.status === 204) return undefined as T;
  return (await res.json()) as T;
}

const json = (body: unknown) => JSON.stringify(body);

export const api = {
  overview: async (): Promise<MonitorOverview[]> => {
    const query = `{ monitors(limit: 100) { id name url method expectedStatus intervalSeconds regions enabled createdAt
        latestResult { region up statusCode latencyMs error checkedAt } incidents(limit: 1) { id status openedAt resolvedAt } } }`;
    const res = await request<{ data?: { monitors: MonitorOverview[] }; errors?: { message: string }[] }>(
      '/graphql', { method: 'POST', body: json({ query }) });
    if (res.errors?.length) throw new ApiError(res.errors[0].message, 400);
    return res.data?.monitors ?? [];
  },
  monitor: (id: string) => request<Monitor>(`/api/monitors/${id}`),
  createMonitor: (m: MonitorInput) => request<Monitor>('/api/monitors', { method: 'POST', body: json(m) }),
  updateMonitor: (id: string, m: MonitorUpdate) =>
    request<Monitor>(`/api/monitors/${id}`, { method: 'PUT', body: json(m) }),
  deleteMonitor: (id: string) => request<void>(`/api/monitors/${id}`, { method: 'DELETE' }),
  history: (id: string, limit = 60) => request<CheckResult[]>(`/api/monitors/${id}/history?limit=${limit}`),
  incidents: (id: string) => request<Incident[]>(`/api/monitors/${id}/incidents`),

  statusPages: () => request<StatusPageSummary[]>('/api/status-pages'),
  createStatusPage: (slug: string, title: string, monitorIds: string[]) =>
    request<StatusPageSummary>('/api/status-pages', { method: 'POST', body: json({ slug, title, monitorIds }) }),
  deleteStatusPage: (slug: string) => request<void>(`/api/status-pages/${slug}`, { method: 'DELETE' }),

  webhook: async (): Promise<Webhook | null> => {
    try {
      return await request<Webhook>('/api/alert-webhook');
    } catch (e) {
      if (e instanceof ApiError && e.status === 404) return null;
      throw e;
    }
  },
  saveWebhook: (url: string) => request<Webhook>('/api/alert-webhook', { method: 'PUT', body: json({ url }) }),
  rotateSecret: () => request<Webhook>('/api/alert-webhook/rotate-secret', { method: 'POST' }),
  deleteWebhook: () => request<void>('/api/alert-webhook', { method: 'DELETE' }),
};
