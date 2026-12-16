export type SessionPhase =
  | 'connecting'
  | 'listening'
  | 'executing'
  | 'verifying'
  | 'needs_user'
  | 'takeover'
  | 'stopped';
export class AndroidSessionState {
  private phase: SessionPhase = 'connecting';
  private revision = 0;
  constructor(
    private readonly publish: (state: {
      type: 'session.state';
      phase: SessionPhase;
      revision: number;
    }) => void,
  ) {}
  set(phase: SessionPhase): boolean {
    if (
      this.phase === 'stopped' ||
      (this.phase === 'takeover' && !['listening', 'stopped'].includes(phase))
    )
      return false;
    this.phase = phase;
    this.publish({ type: 'session.state', phase, revision: ++this.revision });
    return true;
  }
  canAct(): boolean {
    return this.phase === 'listening';
  }
}
