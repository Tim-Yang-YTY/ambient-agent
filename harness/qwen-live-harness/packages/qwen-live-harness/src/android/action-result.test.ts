import { expect, it } from 'vitest';
import { AndroidActionResult } from './action-result.js';
it('does not count an already-visible label as a new result', () => {
  const before = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 10,
    packageName: 'app',
    controls: [{ label: 'Old', bounds: '0 0 10 10' }],
  };
  const action = new AndroidActionResult('a', before);
  action.receipt('a', 'dispatched');
  const after = {
    ...before,
    sequence: 2,
    capturedAt: 11,
    controls: [...before.controls, { label: 'New', bounds: '0 10 10 20' }],
  };
  expect(action.verifyNewLabel(after, 'Old')).toBe(false);
  expect(action.verifyNewLabel(after, 'New')).toBe(true);
});
it('requires a newer observation and explicit postcondition after dispatch', () => {
  const before = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 10,
    packageName: 'app',
  };
  const action = new AndroidActionResult('a', before);
  expect(action.receipt('other', 'dispatched')).toBe(false);
  expect(action.receipt('a', 'dispatched')).toBe(true);
  expect(action.state).toBe('dispatched');
  expect(action.verify(before, true)).toBe(false);
  const after = { ...before, sequence: 2, capturedAt: 11 };
  expect(action.verify(after, false)).toBe(false);
  expect(action.verify(after, true)).toBe(true);
  expect(action.state).toBe('verified');
});
it('cannot verify cancelled work', () => {
  const before = {
    sessionId: 's',
    generation: 0,
    sequence: 1,
    capturedAt: 10,
    packageName: 'app',
  };
  const action = new AndroidActionResult('a', before);
  action.receipt('a', 'dispatched');
  action.cancel();
  expect(action.verify({ ...before, sequence: 2, capturedAt: 11 }, true)).toBe(
    false,
  );
});
