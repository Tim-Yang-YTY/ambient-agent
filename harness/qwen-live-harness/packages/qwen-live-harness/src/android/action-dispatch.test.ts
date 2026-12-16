import { expect, it, vi } from 'vitest';
import { AndroidMediaBridge } from './media-bridge.js';
import { prepareAndroidAction } from './action-dispatch.js';

it('grounds actions locally and refuses ambiguous, risky and stale targets', () => {
  const realtime = {
    pushAudio: vi.fn(() => true),
    pushImage: vi.fn(() => true),
    cancelResponse: vi.fn(() => true),
    clearInputAudio: vi.fn(() => true),
  };
  const bridge = new AndroidMediaBridge('s', realtime, () => {});
  bridge.audio(new Uint8Array(640));
  const observation = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 100,
    packageName: 'app',
    controls: [{ label: 'Display', bounds: '0 0 20 20' }],
  };
  bridge.frame(observation, '/9j/', 100);
  const command = prepareAndroidAction(
    { action: 'click', label: 'Display' },
    observation,
    bridge,
    101,
  );
  expect(command['bounds']).toBe('0 0 20 20');
  expect(() =>
    prepareAndroidAction(
      { action: 'click', label: 'Unknown' },
      observation,
      bridge,
      101,
    ),
  ).toThrow();
  expect(() =>
    prepareAndroidAction(
      { action: 'click', label: 'Delete' },
      { ...observation, controls: [{ label: 'Delete', bounds: '0 0 20 20' }] },
      bridge,
      101,
    ),
  ).toThrow();
  bridge.interrupt();
  expect(() =>
    prepareAndroidAction(
      { action: 'click', label: 'Display' },
      observation,
      bridge,
      102,
    ),
  ).toThrow();
});
