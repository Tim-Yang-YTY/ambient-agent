import { once } from 'node:events';
import { WebSocket } from 'ws';
import { expect, it, vi } from 'vitest';
import { serveAndroidHost } from './transport.js';
import { AndroidMediaBridge } from './media-bridge.js';

it('authenticates a real socket and cleans up on disconnect', async () => {
  const realtime = {
    pushAudio: vi.fn(() => true),
    pushImage: vi.fn(() => true),
    cancelResponse: vi.fn(() => true),
    clearInputAudio: vi.fn(() => true),
  };
  const connect = vi.fn(
    async () => new AndroidMediaBridge('test', realtime, () => {}),
  );
  const token = 'x'.repeat(32);
  const server = serveAndroidHost({ port: 0, token, connect });
  await once(server, 'listening');
  const address = server.address();
  if (!address || typeof address === 'string')
    throw new Error('Missing address');
  const socket = new WebSocket(`ws://127.0.0.1:${address.port}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  try {
    const [ready] = await once(socket, 'message');
    expect(JSON.parse(String(ready))).toEqual({
      type: 'host.ready',
      protocol: 1,
    });
    const receipt = once(socket, 'message');
    socket.send(JSON.stringify({ type: 'host.interrupt' }));
    expect(JSON.parse(String((await receipt)[0])).generation).toBe(1);
    expect(realtime.cancelResponse).toHaveBeenCalledOnce();
    const closed = once(socket, 'close');
    socket.send(JSON.stringify({ type: 'host.stop' }));
    await closed;
    expect(connect).toHaveBeenCalledOnce();
  } finally {
    socket.terminate();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});
