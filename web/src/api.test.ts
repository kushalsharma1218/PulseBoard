import { describe, expect, it } from 'vitest';
import { readError } from './api';

const res = (status: number, body: string) => new Response(body, { status });

describe('readError', () => {
  it('uses the server message and field errors when there are some', async () => {
    const e = await readError(res(400, JSON.stringify({ error: 'url must be a public https address', fields: { url: 'bad' } })));
    expect(e.message).toBe('Url must be a public https address');
    expect(e.status).toBe(400);
    expect(e.fields).toEqual({ url: 'bad' });
  });

  it('falls back to a plain sentence when the body says nothing useful', async () => {
    expect((await readError(res(404, ''))).message).toBe('Not found.');
    expect((await readError(res(502, '<html>bad gateway</html>'))).message)
      .toBe('The server ran into a problem. Try again in a moment.');
  });
});
