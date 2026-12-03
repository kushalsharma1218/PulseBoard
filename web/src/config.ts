import type { AppConfig } from './types';

let config: AppConfig | null = null;

export async function loadConfig(): Promise<AppConfig> {
  if (config) return config;
  const res = await fetch('/config.json', { headers: { Accept: 'application/json' } });
  if (!res.ok) throw new Error(`Could not load settings (${res.status})`);
  config = (await res.json()) as AppConfig;
  return config;
}

export function getConfig(): AppConfig {
  if (!config) throw new Error('settings not loaded');
  return config;
}
