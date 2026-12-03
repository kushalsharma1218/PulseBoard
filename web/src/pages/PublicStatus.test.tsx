import { act, cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PublicStatusPage } from './PublicStatus';
import type { PublicStatusView } from '../types';

class FakeEventSource {
  static last: FakeEventSource;
  listeners: Record<string, ((e: MessageEvent<string>) => void)[]> = {};
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  closed = false;
  constructor(readonly url: string) { FakeEventSource.last = this; }
  addEventListener(type: string, fn: (e: MessageEvent<string>) => void) { (this.listeners[type] ??= []).push(fn); }
  close() { this.closed = true; }
  emit(type: string, data: unknown) {
    this.listeners[type]?.forEach((fn) => fn(new MessageEvent(type, { data: JSON.stringify(data) })));
  }
}

const view = (overall: PublicStatusView['overall'], checkout: PublicStatusView['overall']): PublicStatusView => ({
  slug: 'acme', title: 'Acme', overall, generatedAt: new Date().toISOString(),
  monitors: [
    { name: 'Website', state: 'UP', lastCheckedAt: new Date().toISOString() },
    { name: 'Checkout', state: checkout, lastCheckedAt: new Date().toISOString() },
  ],
});

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <Routes><Route path="/status/:slug" element={<PublicStatusPage />} /></Routes>
    </MemoryRouter>,
  );
}

describe('public status page', () => {
  beforeEach(() => {
    vi.stubGlobal('EventSource', FakeEventSource);
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it('shows the current state, then follows live updates', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify(view('UP', 'UP')), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);

    renderAt('/status/acme');

    expect(await screen.findByRole('heading', { name: 'Everything is working' })).toBeTruthy();
    expect(fetchMock).toHaveBeenCalledWith('/status/acme', { headers: { Accept: 'application/json' } });
    expect(FakeEventSource.last.url).toBe('/status/acme/stream');

    act(() => FakeEventSource.last.emit('status', view('DOWN', 'DOWN')));

    expect(await screen.findByRole('heading', { name: 'Checkout is down' })).toBeTruthy();
    expect(screen.getByText('Updating live')).toBeTruthy();
  });

  it('says plainly when the page does not exist', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 404 })));

    renderAt('/status/nope');

    expect(await screen.findByRole('heading', { name: 'Status page not found' })).toBeTruthy();
    expect(screen.getByText('This status page does not exist.')).toBeTruthy();
  });

  it('closes the live connection when the page is left', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify(view('UP', 'UP')), { status: 200 })));
    const { unmount } = renderAt('/status/acme');
    await screen.findByRole('heading', { name: 'Everything is working' });

    unmount();

    expect(FakeEventSource.last.closed).toBe(true);
  });
});
