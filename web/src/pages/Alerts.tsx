import { useState, type FormEvent } from 'react';
import { ApiError, api } from '../api';
import { ConfirmButton } from '../components/ConfirmButton';
import { useLoad } from '../lib/useLoad';

export function AlertsPage() {
  const { data: webhook, error, loading, reload, setData } = useLoad(api.webhook);
  const [url, setUrl] = useState('');
  const [editing, setEditing] = useState(false);
  const [secret, setSecret] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [copied, setCopied] = useState(false);

  const save = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setFormError(null);
    try {
      const saved = await api.saveWebhook(url.trim());
      if (saved.secret) setSecret(saved.secret);
      setData({ url: saved.url, updatedAt: saved.updatedAt });
      setEditing(false);
    } catch (err) {
      setFormError(err instanceof ApiError ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  const copy = async () => {
    if (!secret) return;
    await navigator.clipboard.writeText(secret);
    setCopied(true);
  };

  if (error) return <p className="error" role="alert">{error}</p>;
  if (loading && webhook === null && !editing) return <p className="muted">Loading…</p>;

  const form = (
    <form className="form" onSubmit={save} noValidate>
      <label className="field">
        <span className="field-label">Send alerts to</span>
        <input type="url" value={url} onChange={(e) => setUrl(e.target.value)} required
          placeholder="https://hooks.example.com/pulseboard" />
        <span className="field-hint">An https address that accepts a JSON POST: your own endpoint, or a bridge to
          Slack, Teams or an on-call tool.</span>
      </label>
      {formError && <p className="error" role="alert">{formError}</p>}
      <div className="actions">
        <button className="button" type="submit" disabled={saving}>{saving ? 'Saving…' : webhook ? 'Save address' : 'Turn on alerts'}</button>
        {webhook && <button type="button" className="button quiet" onClick={() => setEditing(false)}>Cancel</button>}
      </div>
    </form>
  );

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Alerts</h1>
          <p className="lede">When one of your monitors goes down or comes back, Pulseboard sends a signed POST to
            the address below. Failed deliveries are retried for a while.</p>
        </div>
      </div>

      {secret && (
        <section className="secret" aria-live="polite">
          <h2>Your signing secret</h2>
          <p>Copy it now. It will not be shown again; if you lose it, issue a new one.</p>
          <div className="secret-row">
            <code>{secret}</code>
            <button type="button" className="button quiet" onClick={copy}>{copied ? 'Copied' : 'Copy'}</button>
          </div>
          <p className="muted">Each request carries <code>X-Pulseboard-Signature: sha256=…</code>, the HMAC-SHA256 of
            the raw body with this secret. Compute it yourself and compare before trusting a request. The
            <code>Idempotency-Key</code> header repeats on retries, so you can ignore ones you have seen.</p>
          <button type="button" className="button quiet" onClick={() => { setSecret(null); setCopied(false); }}>I have saved it</button>
        </section>
      )}

      {!webhook && form}

      {webhook && !editing && (
        <section className="block">
          <dl className="facts">
            <div><dt>Alerts go to</dt><dd className="monitor-url">{webhook.url}</dd></div>
            <div><dt>Last changed</dt><dd>{new Date(webhook.updatedAt).toLocaleString()}</dd></div>
          </dl>
          <div className="actions">
            <button type="button" className="button quiet" onClick={() => { setUrl(webhook.url); setEditing(true); }}>Change address</button>
            <ConfirmButton label="Issue new secret" confirmLabel="Issue new secret"
              question="The old secret stops working at once. Continue?"
              onConfirm={async () => {
                const rotated = await api.rotateSecret();
                if (rotated.secret) setSecret(rotated.secret);
              }} />
            <ConfirmButton label="Turn off alerts" confirmLabel="Turn off" question="Stop sending alerts?"
              onConfirm={async () => {
                await api.deleteWebhook();
                setSecret(null);
                await reload();
              }} />
          </div>
        </section>
      )}

      {webhook && editing && form}
    </>
  );
}
