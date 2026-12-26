import { createHmac, randomUUID } from 'node:crypto';

const TARGET_URL = (process.env.SIMULATOR_TARGET_URL ?? 'http://localhost:8080').replace(/\/+$/, '');
const WEBHOOK_SECRET = process.env.PAYMENT_WEBHOOK_SECRET ?? '';
const ORDER_ID = process.env.SIMULATOR_ORDER_ID ?? '';
const AMOUNT = Number(process.env.SIMULATOR_AMOUNT ?? '0');
const EVENT_TYPE = process.env.SIMULATOR_EVENT_TYPE ?? 'payment.succeeded';

function signTimestamped(unixSeconds: number, rawBody: string, secret: string): string {
  const v1 = createHmac('sha256', secret).update(`${unixSeconds}.${rawBody}`, 'utf8').digest('hex');
  return `t=${unixSeconds},v1=${v1}`;
}

async function sendWebhook(rawBody: string, signatureHeader: string): Promise<{ status: number; body: string }> {
  const res = await fetch(`${TARGET_URL}/api/payments/webhook`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Signature': signatureHeader,
    },
    body: rawBody,
  });
  return { status: res.status, body: await res.text() };
}

async function main(): Promise<void> {
  if (!WEBHOOK_SECRET) {
    throw new Error('PAYMENT_WEBHOOK_SECRET must be provided via environment variable (never hardcoded).');
  }
  if (!ORDER_ID || !Number.isInteger(AMOUNT) || AMOUNT <= 0) {
    throw new Error('Set SIMULATOR_ORDER_ID and integer positive SIMULATOR_AMOUNT (cents).');
  }

  const eventId = `sim-pay-evt-${randomUUID()}`;
  const rawBody = JSON.stringify({
    id: eventId,
    type: EVENT_TYPE,
    data: {
      order_id: ORDER_ID,
      amount: AMOUNT,
    },
  });

  const nowSec = Math.floor(Date.now() / 1000);

  // 1. Test forged signature (expect 401)
  const forged = await sendWebhook(rawBody, `t=${nowSec},v1=${'0'.repeat(64)}`);
  console.log(`[forged] HTTP ${forged.status} -> ${forged.body}`);

  // 2. Test expired timestamp (expect 401)
  const expiredSec = nowSec - 600;
  const expired = await sendWebhook(rawBody, signTimestamped(expiredSec, rawBody, WEBHOOK_SECRET));
  console.log(`[expired] HTTP ${expired.status} -> ${expired.body}`);

  // 3. Send valid signed webhook (expect 200)
  const validHeader = signTimestamped(nowSec, rawBody, WEBHOOK_SECRET);
  const valid = await sendWebhook(rawBody, validHeader);
  console.log(`[valid] HTTP ${valid.status} -> ${valid.body}`);

  // 4. Replay the exact same signed webhook (expect 409)
  const replay = await sendWebhook(rawBody, validHeader);
  console.log(`[replay] HTTP ${replay.status} -> ${replay.body}`);
}

main().catch((err: unknown) => {
  console.error('[webhook-simulator] failed:', err instanceof Error ? err.message : err);
  process.exit(1);
});
