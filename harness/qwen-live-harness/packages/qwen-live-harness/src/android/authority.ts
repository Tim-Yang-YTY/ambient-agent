/** Host observations and action tickets share a generation; interruption revokes all tickets. */
export interface Observation {
  sessionId: string;
  generation: number;
  sequence: number;
  capturedAt: number;
  packageName: string;
  controls?: readonly { label: string; bounds: string }[];
}
export interface ActionTicket {
  id: string;
  observation: Observation;
  expiresAt: number;
}
export class AndroidAuthority {
  private generation = 0;
  private latest: Observation | undefined;
  private consumed = new Set<string>();
  constructor(private readonly sessionId: string) {}
  interrupt(): number {
    this.latest = undefined;
    return ++this.generation;
  }
  observe(value: Observation, now: number): boolean {
    if (
      value.sessionId !== this.sessionId ||
      value.generation !== this.generation ||
      !Number.isSafeInteger(value.sequence) ||
      value.sequence < 0 ||
      !Number.isFinite(value.capturedAt) ||
      value.capturedAt > now ||
      now - value.capturedAt > 2000 ||
      !value.packageName ||
      (this.latest !== undefined && value.sequence <= this.latest.sequence)
    )
      return false;
    this.latest = { ...value };
    return true;
  }
  consume(ticket: ActionTicket, now: number): boolean {
    const current = this.latest;
    const observed = ticket.observation;
    if (
      !current ||
      !ticket.id ||
      this.consumed.has(ticket.id) ||
      !Number.isFinite(ticket.expiresAt) ||
      ticket.expiresAt <= now ||
      ticket.expiresAt > observed.capturedAt + 2000 ||
      now - observed.capturedAt > 2000 ||
      observed.sessionId !== current.sessionId ||
      observed.generation !== current.generation ||
      observed.sequence !== current.sequence ||
      observed.capturedAt !== current.capturedAt ||
      observed.packageName !== current.packageName
    )
      return false;
    this.consumed.add(ticket.id);
    return true;
  }
}
