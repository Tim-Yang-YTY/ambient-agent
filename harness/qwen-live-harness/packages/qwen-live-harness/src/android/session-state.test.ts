import { expect, it } from 'vitest';
import { AndroidSessionState } from './session-state.js';
it('serializes state updates and blocks execution during takeover or after stop', () => {
  const revisions: number[] = [];
  const state = new AndroidSessionState((value) =>
    revisions.push(value.revision),
  );
  expect(state.canAct()).toBe(false);
  state.set('listening');
  expect(state.canAct()).toBe(true);
  state.set('executing');
  expect(state.canAct()).toBe(false);
  state.set('verifying');
  state.set('takeover');
  expect(state.set('executing')).toBe(false);
  state.set('listening');
  state.set('stopped');
  expect(state.set('listening')).toBe(false);
  expect(revisions).toEqual([1, 2, 3, 4, 5, 6]);
});
