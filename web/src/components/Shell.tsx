import { NavLink, Outlet } from 'react-router-dom';
import { signOut } from '../auth';

export function Shell({ name }: { name: string }) {
  return (
    <div className="shell">
      <header className="topbar">
        <a className="brand" href="/app">
          <img src="/favicon.svg" alt="" width={24} height={24} />
          Pulseboard
        </a>
        <nav aria-label="Main">
          <NavLink to="/app" end>Monitors</NavLink>
          <NavLink to="/app/status-pages">Status pages</NavLink>
          <NavLink to="/app/alerts">Alerts</NavLink>
        </nav>
        <div className="account">
          <span className="muted">{name}</span>
          <button type="button" className="button quiet" onClick={() => signOut()}>Sign out</button>
        </div>
      </header>
      <main className="content">
        <Outlet />
      </main>
    </div>
  );
}
