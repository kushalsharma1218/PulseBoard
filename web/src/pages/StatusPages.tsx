import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { ApiError, api } from '../api';
import { ConfirmButton } from '../components/ConfirmButton';
import { SLUG_PATTERN, slugify } from '../lib/status';
import { useLoad } from '../lib/useLoad';

export function StatusPagesPage() {
  const { data, error, reload } = useLoad(async () => {
    const [pages, monitors] = await Promise.all([api.statusPages(), api.overview()]);
    return { pages, monitors };
  });
  const [title, setTitle] = useState('');
  const [slug, setSlug] = useState('');
  const [slugEdited, setSlugEdited] = useState(false);
  const [picked, setPicked] = useState<string[]>([]);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  if (error) return <p className="error" role="alert">{error}</p>;
  if (!data) return <p className="muted">Loading…</p>;
  const { pages, monitors } = data;
  const origin = window.location.origin;

  const create = async (e: FormEvent) => {
    e.preventDefault();
    if (!title.trim()) return setFormError('Give the page a title.');
    if (!SLUG_PATTERN.test(slug)) return setFormError('The address needs 3 to 63 lowercase letters, digits or dashes.');
    if (picked.length === 0) return setFormError('Pick at least one monitor to show.');
    setSaving(true);
    setFormError(null);
    try {
      await api.createStatusPage(slug, title.trim(), picked);
      setTitle('');
      setSlug('');
      setSlugEdited(false);
      setPicked([]);
      await reload();
    } catch (err) {
      setFormError(err instanceof ApiError ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Status pages</h1>
          <p className="lede">Public pages that show your customers whether your services are working. They
            show service names and states, never addresses.</p>
        </div>
      </div>

      {pages.length > 0 && (
        <ul className="plain-list">
          {pages.map((p) => (
            <li key={p.slug} className="list-row">
              <div>
                <strong>{p.title}</strong>
                <a className="monitor-url" href={p.url} target="_blank" rel="noreferrer">{origin}{p.url}</a>
              </div>
              <ConfirmButton label="Delete" confirmLabel="Delete page" question="Delete this page? Its link stops working."
                onConfirm={async () => {
                  await api.deleteStatusPage(p.slug);
                  await reload();
                }} />
            </li>
          ))}
        </ul>
      )}

      <section className="block">
        <h2>{pages.length ? 'Create another page' : 'Create a status page'}</h2>
        {monitors.length === 0 ? (
          <p className="muted"><Link to="/app/monitors/new">Add a monitor</Link> first, then choose which ones the page shows.</p>
        ) : (
          <form className="form" onSubmit={create} noValidate>
            <label className="field">
              <span className="field-label">Title</span>
              <input value={title} maxLength={100} placeholder="Acme Status" onChange={(e) => {
                setTitle(e.target.value);
                if (!slugEdited) setSlug(slugify(e.target.value));
              }} />
            </label>
            <label className="field">
              <span className="field-label">Address</span>
              <span className="prefixed">
                <span className="prefix">{origin}/status/</span>
                <input value={slug} maxLength={63} onChange={(e) => {
                  setSlug(e.target.value.toLowerCase());
                  setSlugEdited(true);
                }} />
              </span>
            </label>
            <fieldset className="field">
              <legend>Services to show</legend>
              <div className="choices">
                {monitors.map((m) => (
                  <label key={m.id} className="choice">
                    <input type="checkbox" checked={picked.includes(m.id)} onChange={(e) =>
                      setPicked(e.target.checked ? [...picked, m.id] : picked.filter((x) => x !== m.id))} />
                    {m.name}
                  </label>
                ))}
              </div>
            </fieldset>
            {formError && <p className="error" role="alert">{formError}</p>}
            <div className="actions">
              <button className="button" type="submit" disabled={saving}>{saving ? 'Creating…' : 'Create page'}</button>
            </div>
          </form>
        )}
      </section>
    </>
  );
}
