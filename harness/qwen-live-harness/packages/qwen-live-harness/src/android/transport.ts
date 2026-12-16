import { WebSocketServer, WebSocket } from 'ws';
import { timingSafeEqual } from 'node:crypto';
import { AndroidMediaBridge } from './media-bridge.js';
import type { Observation } from './authority.js';

export interface HostConnection {
  send: (event: Record<string, unknown>) => void;
  close: () => void;
}

/** Local ADB-forwarded transport. Authentication precedes model session creation. */
export function serveAndroidHost(options: {
  port: number;
  token: string;
  connect: (host: HostConnection) => Promise<AndroidMediaBridge>;
}) {
  if (options.token.length < 32)
    throw new Error('Host token must contain at least 32 characters');
  const server = new WebSocketServer({
    host: '127.0.0.1',
    port: options.port,
    maxPayload: 350000,
  });
  server.on('connection', (socket, request) => {
    const supplied = Buffer.from(request.headers.authorization ?? '');
    const expected = Buffer.from(`Bearer ${options.token}`);
    if (
      supplied.length !== expected.length ||
      !timingSafeEqual(supplied, expected)
    ) {
      socket.close(1008, 'Unauthorized');
      return;
    }
    let bridge: AndroidMediaBridge | undefined;
    let closed = false;
    const host: HostConnection = {
      send: (event) => {
        if (socket.readyState === WebSocket.OPEN)
          socket.send(JSON.stringify(event));
      },
      close: () => socket.close(),
    };
    socket.on('close', () => {
      closed = true;
      bridge?.stop();
    });
    socket.on('error', () => socket.close());
    void options
      .connect(host)
      .then((connected) => {
        if (closed) {
          connected.stop();
          return;
        }
        bridge = connected;
        host.send({ type: 'host.ready', protocol: 1 });
      })
      .catch(() => socket.close(1011, 'Session unavailable'));
    socket.on('message', (data, binary) => {
      if (!bridge || closed) return;
      if (binary) {
        bridge.audio(new Uint8Array(data as Buffer));
        return;
      }
      try {
        const event = JSON.parse(data.toString()) as Record<string, unknown>;
        switch (event['type']) {
          case 'action.receipt':
            bridge.receipt(event);
            break;
          case 'host.goal':
            if (typeof event['text'] !== 'string')
              throw new Error('Invalid goal');
            bridge.goal(event['text']);
            break;
          case 'host.interrupt':
            host.send({
              type: 'host.generation',
              generation: bridge.interrupt(),
            });
            break;
          case 'host.stop':
            bridge.stop();
            socket.close();
            break;
          case 'host.frame': {
            const observation = event['observation'] as Observation | undefined;
            if (!observation || typeof event['jpeg'] !== 'string')
              throw new Error('Invalid frame');
            // capturedAt must already use this daemon's clock, negotiated by the Host.
            host.send({
              type: 'host.frame.receipt',
              sequence: observation.sequence,
              accepted: bridge.frame(observation, event['jpeg'], Date.now()),
            });
            break;
          }
          default:
            throw new Error('Unknown event');
        }
      } catch {
        socket.close(1008, 'Invalid Host event');
      }
    });
  });
  return server;
}
