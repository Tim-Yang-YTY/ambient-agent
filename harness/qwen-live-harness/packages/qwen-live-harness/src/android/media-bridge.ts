import type { QwenRealtimeSession } from '../realtime/realtime-session.js';
import {
  AndroidAuthority,
  type Observation,
  type ActionTicket,
} from './authority.js';

/** Native Host owns capture/playback. The existing Harness owns model protocol. */
export class AndroidMediaBridge {
  readonly authority: AndroidAuthority;
  private stopped = false;
  private audioStarted = false;
  constructor(
    sessionId: string,
    private readonly realtime: Pick<
      QwenRealtimeSession,
      'pushAudio' | 'pushImage' | 'cancelResponse' | 'clearInputAudio'
    >,
    private readonly stopPlayback: () => void,
    private readonly closeSession: () => void = () => {},
    private readonly onGoal: (text: string) => void = () => {},
    private readonly onReceipt: (
      event: Record<string, unknown>,
    ) => void = () => {},
    private readonly onObservation: (
      observation: Observation,
    ) => void = () => {},
  ) {
    this.authority = new AndroidAuthority(sessionId);
  }
  audio(pcm: Uint8Array): boolean {
    if (
      this.stopped ||
      pcm.length === 0 ||
      pcm.length > 32000 ||
      pcm.length % 2 !== 0
    )
      return false;
    const sent = this.realtime.pushAudio(pcm);
    this.audioStarted ||= sent;
    return sent;
  }
  goal(text: string): void {
    if (!this.stopped && text.trim().length > 0 && text.length <= 240)
      this.onGoal(text);
  }
  receipt(event: Record<string, unknown>): void {
    if (!this.stopped) this.onReceipt(event);
  }
  frame(observation: Observation, jpegBase64: string, now: number): boolean {
    if (
      this.stopped ||
      !this.audioStarted ||
      jpegBase64.length === 0 ||
      jpegBase64.length > 250000 ||
      !/^[A-Za-z0-9+/]+={0,2}$/u.test(jpegBase64)
    )
      return false;
    if (!this.authority.observe(observation, now)) return false;
    const sent = this.realtime.pushImage(jpegBase64);
    if (sent) this.onObservation(observation);
    return sent;
  }
  authorize(ticket: ActionTicket, now: number): boolean {
    return !this.stopped && this.authority.consume(ticket, now);
  }
  interrupt(preserveInput = false): number {
    const generation = this.authority.interrupt();
    this.stopPlayback();
    this.realtime.cancelResponse();
    if (!preserveInput) {
      this.realtime.clearInputAudio();
      this.audioStarted = false;
    }
    return generation;
  }
  stop(): void {
    if (this.stopped) return;
    this.stopped = true;
    this.interrupt();
    this.closeSession();
  }
}
