import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { finishSignIn } from '../auth';

export function CallbackPage({ onSignedIn }: { onSignedIn: () => Promise<void> }) {
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let done = false;
    finishSignIn()
      .then(async (target) => {
        if (done) return;
        await onSignedIn();
        navigate(target, { replace: true });
      })
      .catch((e: Error) => setError(e.message));
    return () => { done = true; };
  }, [navigate, onSignedIn]);

  return (
    <main className="welcome">
      {error ? (
        <>
          <h1>Sign-in did not finish</h1>
          <p className="error" role="alert">{error}</p>
          <a className="button" href="/app">Try again</a>
        </>
      ) : <p className="muted">Signing you in…</p>}
    </main>
  );
}
