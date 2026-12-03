import { useCallback, useEffect, useState } from 'react';
import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import type { User } from 'oidc-client-ts';
import { currentUser, signIn } from './auth';
import { Shell } from './components/Shell';
import { AlertsPage } from './pages/Alerts';
import { CallbackPage } from './pages/Callback';
import { MonitorDetailPage } from './pages/MonitorDetail';
import { MonitorEditorPage } from './pages/MonitorEditor';
import { MonitorsPage } from './pages/Monitors';
import { PublicStatusPage } from './pages/PublicStatus';
import { StatusPagesPage } from './pages/StatusPages';
import { WelcomePage } from './pages/Welcome';

export function App() {
  const [user, setUser] = useState<User | null | undefined>(undefined);
  const refresh = useCallback(async () => setUser(await currentUser()), []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const location = useLocation();
  const atFrontPage = location.pathname === '/app' || location.pathname === '/app/';

  // A deep link (a bookmark, or a link opened in a new tab) goes straight to Keycloak, which signs the person
  // back in without a password while their session there is alive. The front page explains itself first.
  useEffect(() => {
    if (user === null && !atFrontPage && location.pathname.startsWith('/app/') && location.pathname !== '/app/callback') {
      void signIn(location.pathname);
    }
  }, [user, atFrontPage, location.pathname]);

  const signedIn = (page: JSX.Element) => {
    if (user === undefined) return <p className="muted pad">Loading…</p>;
    if (user) return page;
    return atFrontPage ? <WelcomePage /> : <p className="muted pad">Signing you in…</p>;
  };
  const name = user?.profile.preferred_username ?? user?.profile.email ?? '';

  return (
    <Routes>
      <Route path="/status/:slug" element={<PublicStatusPage />} />
      <Route path="/app/callback" element={<CallbackPage onSignedIn={refresh} />} />
      <Route path="/app" element={signedIn(<Shell name={name} />)}>
        <Route index element={<MonitorsPage />} />
        <Route path="monitors/new" element={<MonitorEditorPage />} />
        <Route path="monitors/:id" element={<MonitorDetailPage />} />
        <Route path="monitors/:id/edit" element={<MonitorEditorPage />} />
        <Route path="status-pages" element={<StatusPagesPage />} />
        <Route path="alerts" element={<AlertsPage />} />
        <Route path="*" element={<p>That page does not exist. <a href="/app">Go to your monitors</a>.</p>} />
      </Route>
      <Route path="*" element={<Navigate to="/app" replace />} />
    </Routes>
  );
}
