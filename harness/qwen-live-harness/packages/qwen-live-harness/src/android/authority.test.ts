import { describe, expect, it } from 'vitest';
import { AndroidAuthority, type Observation } from './authority.js';

describe('Android action authority', () => {
  const observation: Observation = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 100,
    packageName: 'test.app',
  };
  it('consumes each action once', () => {
    const authority = new AndroidAuthority('s');
    expect(authority.observe(observation, 100)).toBe(true);
    const ticket = { id: 'a', observation, expiresAt: 200 };
    expect(authority.consume(ticket, 101)).toBe(true);
    expect(authority.consume(ticket, 102)).toBe(false);
  });
  it('revokes actions after interruption or a newer screen', () => {
    const authority = new AndroidAuthority('s');
    authority.observe(observation, 100);
    authority.observe({ ...observation, sequence: 2 }, 101);
    expect(
      authority.consume({ id: 'a', observation, expiresAt: 200 }, 102),
    ).toBe(false);
    authority.interrupt();
    expect(authority.observe(observation, 103)).toBe(false);
  });
  it('rejects stale, future and foreign observations', () => {
    const authority = new AndroidAuthority('s');
    expect(authority.observe(observation, 2200)).toBe(false);
    expect(authority.observe(observation, 99)).toBe(false);
    expect(authority.observe({ ...observation, sessionId: 'other' }, 100)).toBe(
      false,
    );
  });
});
