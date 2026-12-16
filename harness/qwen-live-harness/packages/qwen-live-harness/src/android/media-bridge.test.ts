import { expect, it, vi } from 'vitest';
import { AndroidMediaBridge } from './media-bridge.js';
it('preserves microphone input when speech interrupts output', () => {
  const realtime = {
    pushAudio: vi.fn(() => true),
    pushImage: vi.fn(() => true),
    cancelResponse: vi.fn(() => true),
    clearInputAudio: vi.fn(() => true),
  };
  const bridge = new AndroidMediaBridge('s', realtime, () => {});
  bridge.audio(new Uint8Array(640));
  expect(bridge.interrupt(true)).toBe(1);
  expect(realtime.clearInputAudio).not.toHaveBeenCalled();
  expect(realtime.cancelResponse).toHaveBeenCalledOnce();
  expect(
    bridge.frame(
      {
        sessionId: 's',
        generation: 1,
        sequence: 2,
        capturedAt: 100,
        packageName: 'app',
      },
      '/9j/',
      100,
    ),
  ).toBe(true);
});

it('streams frames without waiting for inference and revokes actions on takeover', () => {
  const realtime = {
    pushAudio: vi.fn(() => true),
    pushImage: vi.fn(() => true),
    cancelResponse: vi.fn(() => true),
    clearInputAudio: vi.fn(() => true),
  };
  const playback = vi.fn();
  const bridge = new AndroidMediaBridge('s', realtime, playback);
  const observation = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 10,
    packageName: 'app',
  };
  expect(bridge.frame(observation, '/9j/', 10)).toBe(false);
  expect(bridge.audio(new Uint8Array(640))).toBe(true);
  expect(bridge.frame(observation, '/9j/', 10)).toBe(true);
  expect(bridge.frame({ ...observation, sequence: 2 }, '/9j/', 11)).toBe(true);
  expect(realtime.pushImage).toHaveBeenCalledTimes(2);
  expect(bridge.interrupt()).toBe(1);
  expect(playback).toHaveBeenCalledOnce();
  expect(bridge.authorize({ id: 'old', observation, expiresAt: 100 }, 12)).toBe(
    false,
  );
  bridge.stop();
  expect(bridge.audio(new Uint8Array(640))).toBe(false);
});
