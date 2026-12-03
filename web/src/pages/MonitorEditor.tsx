import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { ApiError, api } from '../api';
import { getConfig } from '../config';
import type { MonitorInput } from '../types';

const INTERVALS: [number, string][] = [
  [10, 'Every 10 seconds'], [30, 'Every 30 seconds'], [60, 'Every minute'], [300, 'Every 5 minutes'],
  [900, 'Every 15 minutes'], [3600, 'Every hour'], [86400, 'Once a day'],
];

/** One header row in the form. A saved row has a value on the server that is never sent back. */
interface HeaderRow { key: number; name: string; value: string; saved: boolean }

let nextKey = 0;
const row = (name = '', saved = false): HeaderRow => ({ key: nextKey++, name, value: '', saved });

export function MonitorEditorPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const regions = getConfig().regions;
  const [form, setForm] = useState<MonitorInput>({
    name: '', url: 'https://', method: 'GET', expectedStatus: 200, intervalSeconds: 30,
    regions: regions.slice(0, 1), enabled: true,
  });
  const [headers, setHeaders] = useState<HeaderRow[]>([]);
  const [bodyContains, setBodyContains] = useState('');
  const [slowAfter, setSlowAfter] = useState('');
  const [moreOpen, setMoreOpen] = useState(false);
  const [fields, setFields] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [loaded, setLoaded] = useState(!id);

  useEffect(() => {
    if (!id) return;
    api.monitor(id).then((m) => {
      setForm({ name: m.name, url: m.url, method: m.method, expectedStatus: m.expectedStatus,
        intervalSeconds: m.intervalSeconds, regions: m.regions, enabled: m.enabled });
      setHeaders((m.headerNames ?? []).map((n) => row(n, true)));
      setBodyContains(m.bodyContains ?? '');
      setSlowAfter(m.slowAfterMs ? String(m.slowAfterMs) : '');
      setMoreOpen(!!(m.headerNames?.length || m.bodyContains || m.slowAfterMs));
      setLoaded(true);
    }).catch((e: Error) => setError(e.message));
  }, [id]);

  const set = <K extends keyof MonitorInput>(key: K, value: MonitorInput[K]) => setForm((f) => ({ ...f, [key]: value }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (form.regions.length === 0) {
      setFields({ regions: 'pick at least one region' });
      return;
    }
    setSaving(true);
    setError(null);
    setFields({});
    const input: MonitorInput = {
      ...form,
      headers: headers.filter((h) => h.name.trim() || h.value)
        .map((h) => ({ name: h.name.trim(), value: h.saved && h.value === '' ? null : h.value })),
      bodyContains,
      slowAfterMs: slowAfter.trim() === '' ? 0 : Number(slowAfter),
    };
    try {
      const saved = id ? await api.updateMonitor(id, input) : await api.createMonitor(input);
      navigate(`/app/monitors/${saved.id}`);
    } catch (err) {
      if (err instanceof ApiError) {
        // nested errors such as "headers[0].name" belong to the headers list
        const byField: Record<string, string> = {};
        for (const [k, v] of Object.entries(err.fields)) {
          const key = k.startsWith('headers') ? 'headers' : k;
          byField[key] ??= k === key ? v : `header ${k.endsWith('.name') ? 'name' : 'value'} ${v}`;
        }
        setFields(byField);
        if (['headers', 'bodyContains', 'slowAfterMs'].some((k) => k in byField)) setMoreOpen(true);
        setError(Object.keys(err.fields).length ? 'Check the highlighted fields.' : err.message);
      } else {
        setError(String(err));
      }
    } finally {
      setSaving(false);
    }
  };

  const intervals = INTERVALS.some(([s]) => s === form.intervalSeconds)
    ? INTERVALS : [...INTERVALS, [form.intervalSeconds, `Every ${form.intervalSeconds} seconds`] as [number, string]];

  if (!loaded) return error ? <p className="error" role="alert">{error}</p> : <p className="muted">Loading…</p>;

  return (
    <>
      <p className="back"><Link to={id ? `/app/monitors/${id}` : '/app'}>{id ? form.name || 'Monitor' : 'Monitors'}</Link></p>
      <h1>{id ? 'Edit monitor' : 'Add a monitor'}</h1>
      <form className="form" onSubmit={submit} noValidate>
        <Field label="Name" hint="Shown on your status pages." error={fields.name}>
          <input value={form.name} onChange={(e) => set('name', e.target.value)} maxLength={200} required
            placeholder="Checkout API" />
        </Field>
        <Field label="Address to check" hint="A public http or https address." error={fields.url}>
          <input type="url" value={form.url} onChange={(e) => set('url', e.target.value)} required
            placeholder="https://api.example.com/health" />
        </Field>
        <div className="form-row">
          <Field label="Request" error={fields.method}>
            <select value={form.method} onChange={(e) => set('method', e.target.value)}>
              {['GET', 'HEAD', 'POST', 'PUT'].map((m) => <option key={m}>{m}</option>)}
            </select>
          </Field>
          <Field label="Healthy status code" error={fields.expectedStatus}>
            <input type="number" min={100} max={599} value={form.expectedStatus}
              onChange={(e) => set('expectedStatus', Number(e.target.value))} />
          </Field>
          <Field label="How often" error={fields.intervalSeconds}>
            <select value={form.intervalSeconds} onChange={(e) => set('intervalSeconds', Number(e.target.value))}>
              {intervals.map(([s, label]) => <option key={s} value={s}>{label}</option>)}
            </select>
          </Field>
        </div>
        <fieldset className="field">
          <legend>Check from</legend>
          <div className="choices">
            {regions.map((r) => (
              <label key={r} className="choice">
                <input type="checkbox" checked={form.regions.includes(r)} onChange={(e) =>
                  set('regions', e.target.checked ? [...form.regions, r] : form.regions.filter((x) => x !== r))} />
                {r}
              </label>
            ))}
          </div>
          {fields.regions && <span className="field-error">{capitalize(fields.regions)}</span>}
        </fieldset>
        <details className="more" open={moreOpen} onToggle={(e) => setMoreOpen(e.currentTarget.open)}>
          <summary>Response checks and request headers</summary>
          <div className="more-body">
            <Field label="Response must contain" error={fields.bodyContains}
              hint="Optional. The check fails unless this text appears in the first 1 MB of the response.">
              <input value={bodyContains} onChange={(e) => setBodyContains(e.target.value)} maxLength={500}
                placeholder={'"status":"ok"'} />
            </Field>
            <Field label="Slow after (milliseconds)" error={fields.slowAfterMs}
              hint="Optional. A response slower than this counts as down. Up to 10000, the check timeout.">
              <input type="number" min={1} max={10000} value={slowAfter} onChange={(e) => setSlowAfter(e.target.value)}
                placeholder="2000" />
            </Field>
            <fieldset className={`field${fields.headers ? ' has-error' : ''}`}>
              <legend>Request headers</legend>
              <span className="field-hint">
                Optional, for addresses that need an API key or token. Values are stored encrypted and never shown
                again. A check with headers does not follow redirects, so they are never sent to another address.
              </span>
              {headers.map((h, i) => (
                <div className="header-row" key={h.key}>
                  <input aria-label={`Header ${i + 1} name`} value={h.name} placeholder="Authorization" maxLength={100}
                    onChange={(e) => setHeaders(headers.map((x) => x.key === h.key ? { ...x, name: e.target.value } : x))} />
                  <input aria-label={`Header ${i + 1} value`} value={h.value} type="password" autoComplete="off"
                    placeholder={h.saved ? 'Saved; leave empty to keep it' : 'Value'}
                    onChange={(e) => setHeaders(headers.map((x) => x.key === h.key ? { ...x, value: e.target.value } : x))} />
                  <button type="button" className="button quiet" aria-label={`Remove header ${h.name || i + 1}`}
                    onClick={() => setHeaders(headers.filter((x) => x.key !== h.key))}>Remove</button>
                </div>
              ))}
              {headers.length < 10 && (
                <div className="actions">
                  <button type="button" className="button quiet" onClick={() => setHeaders([...headers, row()])}>
                    Add header
                  </button>
                </div>
              )}
              {fields.headers && <span className="field-error">{capitalize(fields.headers)}</span>}
            </fieldset>
          </div>
        </details>
        {error && <p className="error" role="alert">{error}</p>}
        <div className="actions">
          <button className="button" type="submit" disabled={saving}>{saving ? 'Saving…' : id ? 'Save changes' : 'Add monitor'}</button>
          <Link className="button quiet" to={id ? `/app/monitors/${id}` : '/app'}>Cancel</Link>
        </div>
      </form>
    </>
  );
}

function Field({ label, hint, error, children }: { label: string; hint?: string; error?: string; children: ReactNode }) {
  return (
    <label className={`field${error ? ' has-error' : ''}`}>
      <span className="field-label">{label}</span>
      {children}
      {error ? <span className="field-error">{capitalize(error)}</span> : hint && <span className="field-hint">{hint}</span>}
    </label>
  );
}

const capitalize = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
