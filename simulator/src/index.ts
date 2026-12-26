import { randomBytes, randomUUID } from 'node:crypto';

const TARGET_URL = (process.env.SIMULATOR_TARGET_URL ?? 'http://localhost:8080').replace(/\/+$/, '');
const RUN_ID = randomUUID().slice(0, 8);
const ADMIN_EMAIL = process.env.SIMULATOR_ADMIN_EMAIL ?? '';
const ADMIN_PASSWORD = process.env.SIMULATOR_ADMIN_PASSWORD ?? '';
const GPS_INTERVAL_MS = Number(process.env.SIMULATOR_GPS_INTERVAL_MS ?? '750');

interface AuthResponse {
  accessToken: string;
  user: {
    id: string;
    email: string;
    role: string;
    customerId?: string | null;
    restaurantId?: string | null;
    riderId?: string | null;
  };
}

interface RestaurantSummary {
  id: string;
  name: string;
  pickupLatitude: number;
  pickupLongitude: number;
  menuItems?: Array<{ id: string; name: string; priceCents: number }>;
}

interface DispatchOffer {
  id: string;
  orderId: string;
  riderId: string;
  distanceKm: number;
  status: string;
  expiresAt: string;
}

async function api<T>(
  path: string,
  options: RequestInit & { token?: string; rawBody?: string } = {},
): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...(options.headers as Record<string, string> | undefined),
  };
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`;
  }
  const body = options.rawBody ?? options.body;
  if (body && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json';
  }

  const res = await fetch(`${TARGET_URL}${path}`, {
    ...options,
    headers,
    body,
  });
  const text = await res.text();
  if (!res.ok) {
    throw new Error(`${options.method ?? 'GET'} ${path} failed (${res.status}): ${text}`);
  }
  return text ? (JSON.parse(text) as T) : (undefined as T);
}

function ephemeralPassword(): string {
  return `Sim!${randomBytes(12).toString('base64url')}`;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function registerActor(role: 'CUSTOMER' | 'RESTAURANT' | 'RIDER', label: string): Promise<AuthResponse> {
  return api<AuthResponse>('/api/v1/auth/register', {
    method: 'POST',
    body: JSON.stringify({
      email: `${role.toLowerCase()}-${RUN_ID}@simulator.local`,
      password: ephemeralPassword(),
      displayName: label,
      role,
    }),
  });
}

async function streamWaypoints(
  riderToken: string,
  waypoints: Array<{ lat: number; lon: number }>,
): Promise<void> {
  for (const pt of waypoints) {
    await api('/api/v1/riders/location', {
      method: 'POST',
      token: riderToken,
      body: JSON.stringify({ latitude: pt.lat, longitude: pt.lon }),
    });
    console.log(`[rider] GPS ping -> (${pt.lat.toFixed(4)}, ${pt.lon.toFixed(4)})`);
    await sleep(GPS_INTERVAL_MS);
  }
}

async function run(): Promise<void> {
  console.log(`Tomato Live simulator starting against ${TARGET_URL} (run ${RUN_ID})`);

  const health = await api<{ status: string }>('/api/v1/health');
  console.log(`[health] backend status=${health.status}`);

  // 1. Optional admin seed when admin credentials are provided via env
  let adminToken: string | null = null;
  if (ADMIN_EMAIL && ADMIN_PASSWORD) {
    const adminAuth = await api<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email: ADMIN_EMAIL, password: ADMIN_PASSWORD }),
    });
    adminToken = adminAuth.accessToken;
    await api('/api/v1/eval/seed', { method: 'POST', token: adminToken });
    console.log('[eval] seeded restaurants, menus, and active offers');
  }

  // 2. Register simulator actors (ephemeral random passwords, zero hardcoded credentials)
  const customer = await registerActor('CUSTOMER', `Sim Customer ${RUN_ID}`);
  const rider = await registerActor('RIDER', `Sim Rider ${RUN_ID}`);
  console.log(`[auth] registered customer=${customer.user.customerId} rider=${rider.user.riderId}`);

  // 3. Mark rider AVAILABLE and push initial Redis GEO coordinates near downtown SF
  await api('/api/v1/riders/status', {
    method: 'POST',
    token: rider.accessToken,
    body: JSON.stringify({ status: 'AVAILABLE' }),
  });

  const approachWaypoints = [
    { lat: 37.7849, lon: -122.4094 },
    { lat: 37.7875, lon: -122.4045 },
    { lat: 37.7898, lon: -122.4012 },
  ];
  await streamWaypoints(rider.accessToken, approachWaypoints);

  // 4. Pick first open restaurant and menu item
  const restaurants = await api<RestaurantSummary[]>('/api/v1/restaurants');
  if (restaurants.length === 0) {
    throw new Error('No restaurants available. Seed data first via POST /api/v1/eval/seed.');
  }
  const detail = await api<RestaurantSummary>(`/api/v1/restaurants/${restaurants[0].id}`);
  const item = detail.menuItems?.[0];
  if (!item) {
    throw new Error(`Restaurant ${detail.name} has no menu items.`);
  }

  // 5. Place idempotent order (and verify replay returns same orderId)
  const idemKey = `sim-order-${RUN_ID}`;
  const orderPayload = JSON.stringify({
    restaurantId: detail.id,
    deliveryAddress: '500 Market St, San Francisco, CA',
    items: [{ menuItemId: item.id, quantity: 1 }],
  });

  const created = await api<{ orderId: string; totalCents: number; status: string }>('/api/v1/orders', {
    method: 'POST',
    token: customer.accessToken,
    headers: { 'Idempotency-Key': idemKey },
    rawBody: orderPayload,
  });
  const replayed = await api<{ orderId: string }>('/api/v1/orders', {
    method: 'POST',
    token: customer.accessToken,
    headers: { 'Idempotency-Key': idemKey },
    rawBody: orderPayload,
  });
  if (created.orderId !== replayed.orderId) {
    throw new Error(`Idempotency check failed: ${created.orderId} !== ${replayed.orderId}`);
  }
  console.log(`[order] created=${created.orderId} totalCents=${created.totalCents} (idempotency verified)`);

  // 6. Trigger HMAC-signed payment webhook if admin token is available to sign via eval endpoint
  if (!adminToken) {
    console.log('[webhook] skipped automatic signing (set SIMULATOR_ADMIN_EMAIL / SIMULATOR_ADMIN_PASSWORD to run full webhook + dispatch flow).');
    return;
  }

  const webhookBody = JSON.stringify({
    eventId: `sim-evt-${RUN_ID}`,
    orderId: created.orderId,
    providerPaymentId: `sim-pay-${RUN_ID}`,
    status: 'SUCCEEDED',
  });
  const signed = await api<{ signature: string }>('/api/v1/eval/sign-webhook', {
    method: 'POST',
    token: adminToken,
    rawBody: webhookBody,
  });
  await api('/api/v1/payments/webhook', {
    method: 'POST',
    headers: { 'X-Tomato-Signature': signed.signature },
    rawBody: webhookBody,
  });
  console.log(`[webhook] payment SUCCEEDED delivered for order=${created.orderId}`);

  // 7. Poll for 30s dispatch offer and accept
  let acceptedOrder = false;
  for (let attempt = 1; attempt <= 15; attempt++) {
    const offers = await api<DispatchOffer[]>('/api/v1/dispatch/offers/pending', {
      token: rider.accessToken,
    });
    const match = offers.find((o) => o.orderId === created.orderId);
    if (match) {
      await api(`/api/v1/dispatch/offers/${match.id}/accept`, {
        method: 'POST',
        token: rider.accessToken,
      });
      console.log(`[dispatch] rider accepted 30s offer=${match.id} for order=${created.orderId}`);
      acceptedOrder = true;
      break;
    }
    await sleep(1000);
  }

  if (!acceptedOrder) {
    console.log('[dispatch] no pending offer received within 15s (verify RabbitMQ consumer & Redis GEO are running).');
    return;
  }

  // 8. Check live ETA endpoint, pick up, stream delivery waypoints, and deliver
  const eta = await api<{ etaAvailable: boolean; distanceKm?: number; etaMinutes?: number }>(
    `/api/v1/orders/${created.orderId}/eta`,
    { token: customer.accessToken },
  );
  console.log(`[eta] available=${eta.etaAvailable} distanceKm=${eta.distanceKm ?? 'n/a'} etaMinutes=${eta.etaMinutes ?? 'n/a'}`);

  await api(`/api/v1/riders/orders/${created.orderId}/pickup`, {
    method: 'POST',
    token: rider.accessToken,
  });
  console.log(`[rider] order ${created.orderId} PICKED_UP`);

  await streamWaypoints(rider.accessToken, [
    { lat: 37.7915, lon: -122.3982 },
    { lat: 37.7931, lon: -122.3958 },
  ]);

  await api(`/api/v1/riders/orders/${created.orderId}/deliver`, {
    method: 'POST',
    token: rider.accessToken,
  });
  console.log(`[rider] order ${created.orderId} DELIVERED (capacity released)`);
}

run().catch((err: unknown) => {
  console.error('[simulator] failed:', err instanceof Error ? err.message : err);
  process.exit(1);
});
