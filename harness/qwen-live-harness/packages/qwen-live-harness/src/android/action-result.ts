import type { Observation } from './authority.js';

export type ActionState =
  'pending' | 'dispatched' | 'verified' | 'failed' | 'cancelled';
/** A dispatch receipt never means success. Only a newer observation can verify it. */
export class AndroidActionResult {
  state: ActionState = 'pending';
  constructor(
    readonly id: string,
    private readonly before: Observation,
  ) {}
  receipt(id: string, state: string): boolean {
    if (id !== this.id || this.state !== 'pending') return false;
    this.state = state === 'dispatched' ? 'dispatched' : 'failed';
    return true;
  }
  verify(after: Observation, postcondition: boolean): boolean {
    if (
      this.state !== 'dispatched' ||
      after.sessionId !== this.before.sessionId ||
      after.generation !== this.before.generation ||
      after.sequence <= this.before.sequence ||
      after.capturedAt <= this.before.capturedAt
    )
      return false;
    if (!postcondition) return false;
    this.state = 'verified';
    return true;
  }
  verifyNewLabel(after: Observation, label: string): boolean {
    if (
      !label ||
      this.before.controls?.some((control) => control.label === label)
    )
      return false;
    return this.verify(
      after,
      after.controls?.filter((control) => control.label === label).length === 1,
    );
  }
  cancel(): void {
    if (this.state === 'pending' || this.state === 'dispatched')
      this.state = 'cancelled';
  }
}
