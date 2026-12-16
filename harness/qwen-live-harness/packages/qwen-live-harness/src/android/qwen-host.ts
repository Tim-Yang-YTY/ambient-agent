import { randomUUID } from 'node:crypto';
import {
  openQwenRealtimeSession,
  type QwenRealtimeConfig,
} from '../realtime/realtime-session.js';
import { AndroidMediaBridge } from './media-bridge.js';
import { serveAndroidHost } from './transport.js';
import { prepareAndroidAction } from './action-dispatch.js';
import type { Observation } from './authority.js';
import type { RealtimeFunctionCall } from '../realtime/realtime-session.js';
import { AndroidActionResult } from './action-result.js';
import { AndroidSessionState } from './session-state.js';

/** Real model transport; Android remains responsible for microphone and playback. */
export function serveQwenAndroidHost(options: {
  port: number;
  token: string;
  model: Omit<QwenRealtimeConfig, 'callEpoch' | 'tools'>;
}) {
  return serveAndroidHost({
    port: options.port,
    token: options.token,
    connect: async (host) => {
      const sessionId = randomUUID();
      const state = new AndroidSessionState((value) =>
        host.send({ ...value, sessionId }),
      );
      let generation = 0;
      let bridge: AndroidMediaBridge | undefined;
      let observation: Observation | undefined;
      const pending = new Map<
        string,
        {
          call: RealtimeFunctionCall;
          result: AndroidActionResult;
          expectedLabel: string;
          timer: ReturnType<typeof setTimeout>;
        }
      >();
      const finish = (id: string, resultState: string, verified: boolean) => {
        const entry = pending.get(id);
        if (!entry) return;
        clearTimeout(entry.timer);
        pending.delete(id);
        if (pending.size === 0)
          state.set(verified ? 'listening' : 'needs_user');
        realtime.submitFunctionOutput(
          entry.call,
          JSON.stringify({ state: resultState, verified }),
        );
      };
      const cancelPending = () => {
        for (const [id, entry] of pending) {
          entry.result.cancel();
          finish(id, 'cancelled', false);
        }
      };
      const realtime = await openQwenRealtimeSession(
        {
          ...options.model,
          callEpoch: sessionId,
          tools: [
            {
              type: 'function',
              function: {
                name: 'android_action',
                description:
                  'Act on an exact visible control label. Ask the user if ambiguous. A dispatched receipt is not verified success.',
                parameters: {
                  type: 'object',
                  properties: {
                    action: {
                      type: 'string',
                      enum: [
                        'click',
                        'scroll_forward',
                        'scroll_backward',
                        'input',
                      ],
                    },
                    label: { type: 'string' },
                    text: { type: 'string' },
                    expectedVisibleLabel: {
                      type: 'string',
                      description:
                        'Exact label expected on the resulting screen; omit when unknown. Never invent a successful outcome.',
                    },
                  },
                  required: ['action', 'label'],
                },
              },
            },
          ],
        },
        {
          onFunctionCall: (call) => {
            try {
              if (!bridge || call.name !== 'android_action')
                throw new Error('Tool unavailable');
              if (!state.canAct())
                throw new Error('Session not ready for action');
              const args = JSON.parse(call.arguments) as Record<
                string,
                unknown
              >;
              const command = prepareAndroidAction(
                args,
                observation,
                bridge,
                Date.now(),
              );
              const id = String(command['id']);
              if (!observation) throw new Error('Observation unavailable');
              const expectedLabel =
                typeof args['expectedVisibleLabel'] === 'string'
                  ? args['expectedVisibleLabel']
                  : '';
              pending.set(id, {
                call,
                result: new AndroidActionResult(id, observation),
                expectedLabel,
                timer: setTimeout(
                  () => finish(id, 'unverified_timeout', false),
                  6000,
                ),
              });
              state.set('executing');
              host.send(command);
            } catch {
              state.set('needs_user');
              realtime.submitFunctionOutput(
                call,
                JSON.stringify({
                  state: 'needs_user',
                  message:
                    'Target uncertain, stale or requires review. Ask the user; no action executed.',
                }),
              );
            }
          },
          onOutputAudioDelta: (event) =>
            host.send({
              type: 'model.audio',
              sessionId,
              generation,
              responseId: event.responseId,
              pcm: Buffer.from(event.audio).toString('base64'),
            }),
          onOutputTextDelta: (event) =>
            host.send({
              type: 'model.text',
              sessionId,
              generation,
              responseId: event.responseId,
              text: event.text,
            }),
          onSpeechStarted: () => {
            cancelPending();
            state.set('listening');
            if (bridge) generation = bridge.interrupt(true);
            host.send({ type: 'host.generation', sessionId, generation });
          },
          onError: () => {
            host.send({ type: 'model.error', sessionId });
            host.close();
          },
          onClose: () => host.close(),
        },
      );
      bridge = new AndroidMediaBridge(
        sessionId,
        realtime,
        () => {
          cancelPending();
          host.send({ type: 'playback.clear', sessionId });
        },
        () => {
          cancelPending();
          realtime.close();
        },
        (text) => {
          state.set('listening');
          realtime.resumeUserText?.({ itemId: randomUUID(), text });
        },
        (receipt) => {
          const id = String(receipt['id']);
          const entry = pending.get(id);
          if (!entry || !entry.result.receipt(id, String(receipt['state'])))
            return;
          if (entry.result.state === 'failed') finish(id, 'failed', false);
          else if (!entry.expectedLabel)
            finish(id, 'dispatched_unverified', false);
          else state.set('verifying');
        },
        (latest) => {
          observation = latest;
          for (const [id, entry] of pending) {
            if (entry.result.verifyNewLabel(latest, entry.expectedLabel))
              finish(id, 'verified_label_visible', true);
          }
          realtime.sendBackendContext(
            JSON.stringify({
              type: 'android.observation',
              observation: latest,
            }),
          );
        },
      );
      host.send({
        type: 'session.identity',
        sessionId,
        generation,
        serverTime: Date.now(),
        audioInputHz: 16000,
        audioOutputHz: 24000,
      });
      state.set('listening');
      return bridge;
    },
  });
}
