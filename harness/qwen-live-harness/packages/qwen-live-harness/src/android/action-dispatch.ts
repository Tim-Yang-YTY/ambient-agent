import { randomUUID } from 'node:crypto';
import type { Observation } from './authority.js';
import type { AndroidMediaBridge } from './media-bridge.js';

export function prepareAndroidAction(
  args: Record<string, unknown>,
  observation: Observation | undefined,
  bridge: AndroidMediaBridge,
  now: number,
): Record<string, unknown> {
  const action = args['action'];
  const label = args['label'];
  if (
    !observation ||
    typeof label !== 'string' ||
    !label ||
    !['click', 'scroll_forward', 'scroll_backward', 'input'].includes(
      String(action),
    )
  )
    throw new Error('Target unavailable');
  const matches =
    observation.controls?.filter((control) => control.label === label) ?? [];
  if (matches.length !== 1) throw new Error('Ask user: target is ambiguous');
  if (
    /发送|提交|删除|支付|转账|购买|允许|授权|密码|send|submit|delete|pay|purchase|allow|password/iu.test(
      label,
    )
  )
    throw new Error('Ask user: review required');
  const text = args['text'];
  if (action === 'input' && (typeof text !== 'string' || text.length > 1000))
    throw new Error('Invalid text');
  const id = randomUUID();
  const expiresAt = observation.capturedAt + 2000;
  if (!bridge.authorize({ id, observation, expiresAt }, now))
    throw new Error('Observe again: target is stale');
  return {
    type: 'host.action',
    id,
    ...observation,
    action,
    label,
    bounds: matches[0]!.bounds,
    text,
    expiresAt,
  };
}
