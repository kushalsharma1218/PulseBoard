import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { readError } from '../api';
import { headline, publicStateLabel, timeAgo } from '../lib/status';
import type { PublicStatusView } from '../types';

type Live = 'connecting' | 'live' | 'reconnecting';

/** The page a monitor owner's customers see. No sign-in; updates arrive over Server-Sent Events. */
export function PublicStatusPage() {
  const { slug = '' } = useParams();
  const [view, setView] = useState<PublicStatusView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [live, setLive] = useState<Live>('connecting');
  const [, tick] = useState(0);

  useEffect(() => {
    let cancelled = false;
    fetch(`/status/${encodeURIComponent(slug)}`, { headers: { Accept: 'application/json' } })
      .then(async (res) => {
        if (!res.ok) throw res.status === 404 ? new Error('This status page does not exist.') : await readError(res);
        return res.json() as Promise<PublicStatusView>;
      })
      .then((v) => { if (!cancelled) { setView(v); document.title = v.title; } })
      .catch((e: Error) => { if (!cancelled) setError(e.message); });

    const stream = new EventSource(`/status/${encodeURIComponent(slug)}/stream`);
    stream.addEventListener('status', (e) => {
      setView(JSON.parse((e as MessageEvent<string>).data) as PublicStatusView);
      setLive('live');
    });
    stream.onopen = () => setLive('live');
    stream.onerror = () => setLive('reconnecting');

    const clock = window.setInterval(() => tick((n) => n + 1), 15_000);   // keeps "checked … ago" current
    return () => {
      cancelled = true;
      stream.close();
      window.clearInterval(clock);
    };
  }, [slug]);

  if (error) {
    return (
      <main className="public">
        <h1 className="public-title">Status page not found</h1>
        <p className="lede">{error}</p>
      </main>
    );
  }
  if (!view) return <main className="public"><p className="muted">Loading status…</p></main>;

  return (
    <main className={`public overall-${view.overall.toLowerCase()}`}>
      <p className="public-title">{view.title}</p>
      <h1 className="public-headline">{headline(view)}</h1>
      <ul className="public-list">
        {view.monitors.map((m) => (
          <li key={m.name} className={`public-row pstate-${m.state.toLowerCase()}`}>
            <span className="public-name">{m.name}</span>
            <span className="public-state">
              <span className="state-dot" aria-hidden="true" />
              {publicStateLabel[m.state]}
            </span>
            <span className="public-checked muted">{m.lastCheckedAt ? `checked ${timeAgo(m.lastCheckedAt)}` : ''}</span>
          </li>
        ))}
      </ul>
      <footer className="public-foot muted">
        <span className={`live live-${live}`}>
          {live === 'live' ? 'Updating live' : live === 'connecting' ? 'Connecting for live updates' : 'Reconnecting'}
        </span>
        <span>Monitored by Pulseboard</span>
      </footer>
    </main>
  );
}
