import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Monitor } from '../types';

const updateMonitor = vi.fn();

vi.mock('../config', () => ({ getConfig: () => ({ regions: ['us-east'] }) }));
vi.mock('../api', () => ({
  ApiError: class extends Error {},
  api: {
    monitor: async (): Promise<Monitor> => ({
      id: 'm1', name: 'API', url: 'https://api.example.com/health', method: 'GET', expectedStatus: 200,
      intervalSeconds: 30, regions: ['us-east'], enabled: true, createdAt: '2026-12-01T00:00:00Z',
      headerNames: ['X-Api-Key'], bodyContains: 'ok', slowAfterMs: 2000,
    }),
    updateMonitor: (...args: unknown[]) => updateMonitor(...args),
  },
}));

const { MonitorEditorPage } = await import('./MonitorEditor');

function renderEditor() {
  return render(
    <MemoryRouter initialEntries={['/app/monitors/m1/edit']} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <Routes>
        <Route path="/app/monitors/:id/edit" element={<MonitorEditorPage />} />
        <Route path="/app/monitors/:id" element={<p>detail</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('MonitorEditor request options', () => {
  afterEach(() => {
    cleanup();
    updateMonitor.mockReset();
  });

  it('keeps a saved header value when its field is left empty, and sends new ones as typed', async () => {
    updateMonitor.mockResolvedValue({ id: 'm1' });
    renderEditor();

    const savedValue = await screen.findByLabelText('Header 1 value');
    expect(savedValue).toHaveProperty('placeholder', 'Saved; leave empty to keep it');
    expect(screen.getByDisplayValue('ok')).toBeTruthy();
    expect(screen.getByDisplayValue('2000')).toBeTruthy();

    fireEvent.click(screen.getByText('Add header'));
    fireEvent.change(screen.getByLabelText('Header 2 name'), { target: { value: 'X-Env' } });
    fireEvent.change(screen.getByLabelText('Header 2 value'), { target: { value: 'prod' } });
    fireEvent.change(screen.getByDisplayValue('2000'), { target: { value: '' } });
    fireEvent.click(screen.getByText('Save changes'));

    await waitFor(() => expect(updateMonitor).toHaveBeenCalled());
    const [, input] = updateMonitor.mock.calls[0];
    expect(input.headers).toEqual([{ name: 'X-Api-Key', value: null }, { name: 'X-Env', value: 'prod' }]);
    expect(input.bodyContains).toBe('ok');
    expect(input.slowAfterMs).toBe(0); // cleared
  });

  it('removing every header sends an empty list, which removes them', async () => {
    updateMonitor.mockResolvedValue({ id: 'm1' });
    renderEditor();
    fireEvent.click(await screen.findByLabelText('Remove header X-Api-Key'));
    fireEvent.click(screen.getByText('Save changes'));
    await waitFor(() => expect(updateMonitor).toHaveBeenCalled());
    expect(updateMonitor.mock.calls[0][1].headers).toEqual([]);
  });
});
