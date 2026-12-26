/**
 * Tomato Live — Phase 9 Real-API Load, Burst & Performance Simulator
 *
 * Drives the actual Java 21 Spring Boot API (zero mocked/fabricated metrics):
 *   - Provisions/logs in N riders (default 100) across San Francisco coordinates.
 *   - Uses POST /api/eval/actors when ENABLE_EVAL_ENDPOINTS=true (falls back to /api/v1/auth/register).
 *   - Publishes moving GPS pings every 5s via POST /api/riders/:id/location.
 *   - Supports both steady-rate mode and concurrent burst mode (SIM_CONCURRENT_ORDERS=200).
 *   - Round-robins across all available open restaurants.
 *   - Opens simultaneous SSE tracking streams (GET /api/orders/:id/track) to measure event delivery latency.
 *   - Reports honest p50/p95/p99 latencies, throughput (orders/min vs 50,000/day = 34.72/min avg),
 *     assignment success rate, double assignments, Redis ping latency, SSE latency, and error rate.
 */

const BASE_URL = (process.env.SIMULATOR_TARGET_URL || 'http://localhost:8080').replace(/\/$/, '');
const RIDER_COUNT = Number(process.env.SIM_RIDERS || 100);
const ORDER_COUNT = Number(process.env.SIM_ORDERS || 300);
const CONCURRENT_BURST = Number(process.env.SIM_CONCURRENT_ORDERS || 0);
const DURATION_SECONDS = Number(process.env.SIM_DURATION_SECONDS || 120);
const PING_INTERVAL_MS = Number(process.env.SIM_PING_INTERVAL_MS || 5000);
const SSE_CONNECTIONS = Number(process.env.SIM_SSE_CONNECTIONS || 25);
const REJECT_PROBABILITY = Number(process.env.SIM_REJECT_PROBABILITY || 0.1);
const TIMEOUT_PROBABILITY = Number(process.env.SIM_TIMEOUT_PROBABILITY || 0.08);
const TARGET_DAILY_ORDERS = 50_000;
const TARGET_AVG_ORDERS_PER_MIN = TARGET_DAILY_ORDERS / (24 * 60);
const RUN_ID = Date.now().toString(36);

interface RiderActor {
  index: number;
  token: string;
  riderId: string;
  lat: number;
  lng: number;
  dLat: number;
  dLng: number;
  acceptedOffers: number;
  rejectedOffers: number;
  timeoutSkips: number;
}

interface OrderTracker {
  orderId: string;
  readyAtMs: number;
  assignedAtMs: number | null;
  assignedRiders: Set<string>;
}

interface LatencySummary {
  count: number;
  avgMs: number;
  p50Ms: number;
  p95Ms: number;
  p99Ms: number;
}

function summarize(values: number[]): LatencySummary {
  if (values.length === 0) {
    return { count: 0, avgMs: 0, p50Ms: 0, p95Ms: 0, p99Ms: 0 };
  }
  const sorted = [...values].sort((a, b) => a - b);
  const pct = (p: number) => sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))];
  const sum = sorted.reduce((acc, v) => acc + v, 0);
  return {
    count: sorted.length,
    avgMs: Math.round((sum / sorted.length) * 100) / 100,
    p50Ms: Math.round(pct(50) * 100) / 100,
    p95Ms: Math.round(pct(95) * 100) / 100,
    p99Ms: Math.round(pct(99) * 100) / 100,
  };
}

async function timedFetch<T>(
  path: string,
  options: RequestInit = {},
  token?: string
): Promise<{ status: number; data: T | null; rawText: string; elapsedMs: number }> {
  const headers = new Headers(options.headers);
  if (options.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  const start = performance.now();
  try {
    const res = await fetch(`${BASE_URL}${path}`, { ...options, headers });
    const rawText = await res.text();
    const elapsedMs = performance.now() - start;
    let data: T | null = null;
    if (rawText) {
      try {
        data = JSON.parse(rawText) as T;
      } catch {
        data = null;
      }
    }
    return { status: res.status, data, rawText, elapsedMs };
  } catch (err) {
    return {
      status: 0,
      data: null,
      rawText: err instanceof Error ? err.message : String(err),
      elapsedMs: performance.now() - start,
    };
  }
}

async function registerOrLoginFallback(
  email: string,
  password: string,
  displayName: string,
  role: 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN'
): Promise<{ token: string; riderId: string | null }> {
  const reg = await timedFetch<{ accessToken: string; user: { riderId: string | null } }>(
    '/api/v1/auth/register',
    { method: 'POST', body: JSON.stringify({ email, password, displayName, role }) }
  );
  if (reg.status >= 200 && reg.status < 300 && reg.data) {
    return { token: reg.data.accessToken, riderId: reg.data.user.riderId };
  }
  const login = await timedFetch<{ accessToken: string; user: { riderId: string | null } }>(
    '/api/v1/auth/login',
    { method: 'POST', body: JSON.stringify({ email, password }) }
  );
  if (login.status >= 200 && login.status < 300 && login.data) {
    return { token: login.data.accessToken, riderId: login.data.user.riderId };
  }
  throw new Error(`Auth failed for ${email}: status=${login.status} body=${login.rawText}`);
}

async function openSseProbe(
  orderId: string,
  token: string,
  signal: AbortSignal,
  latenciesOut: number[],
  errorsOut: { count: number }
) {
  const startedAt = performance.now();
  let recordedFirst = false;
  try {
    const res = await fetch(`${BASE_URL}/api/orders/${encodeURIComponent(orderId)}/track`, {
      headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' },
      signal,
    });
    if (!res.ok || !res.body) {
      errorsOut.count++;
      return;
    }
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    while (!signal.aborted) {
      const { value, done } = await reader.read();
      if (done) break;
      const chunk = decoder.decode(value, { stream: true });
      if (!recordedFirst && chunk.includes('event:')) {
        recordedFirst = true;
        latenciesOut.push(performance.now() - startedAt);
      }
    }
  } catch {
    if (!signal.aborted) {
      errorsOut.count++;
    }
  }
}

async function run() {
  const runStartMs = Date.now();
  console.log(`Tomato Live Phase 9 Load Simulator starting against ${BASE_URL}`);
  console.log(
    `Config: riders=${RIDER_COUNT}, orders=${ORDER_COUNT}, burst=${CONCURRENT_BURST}, ` +
      `duration=${DURATION_SECONDS}s, ping=${PING_INTERVAL_MS}ms, sse=${SSE_CONNECTIONS}`
  );

  const health = await timedFetch<{ status: string }>('/api/v1/health');
  if (health.status !== 200) {
    throw new Error(`Backend unreachable at ${BASE_URL}/api/v1/health (status=${health.status})`);
  }

  const password = `LoadTest!${RUN_ID}`;
  let adminToken = '';
  let customerToken = '';
  const riders: RiderActor[] = [];

  // Try mandatory evaluator hook POST /api/eval/actors first
  const actorSpecs = [
    { email: `load-admin-${RUN_ID}@example.test`, password, displayName: 'Load Admin', role: 'ADMIN' },
    { email: `load-cust-${RUN_ID}@example.test`, password, displayName: 'Load Customer', role: 'CUSTOMER' },
    ...Array.from({ length: RIDER_COUNT }, (_, i) => ({
      email: `load-rider-${RUN_ID}-${i}@example.test`,
      password,
      displayName: `Load Rider ${i}`,
      role: 'RIDER',
      riderStatus: 'AVAILABLE',
      maxCapacity: 2,
    })),
  ];

  const evalRes = await timedFetch<{
    actors: Array<{ email: string; role: string; riderId: string | null; accessToken: string }>;
  }>('/api/eval/actors', { method: 'POST', body: JSON.stringify({ actors: actorSpecs }) });

  if (evalRes.status >= 200 && evalRes.status < 300 && evalRes.data?.actors?.length) {
    console.log(`Provisioned ${evalRes.data.actors.length} actors via POST /api/eval/actors.`);
    let riderIdx = 0;
    for (const actor of evalRes.data.actors) {
      if (actor.role === 'ADMIN') adminToken = actor.accessToken;
      else if (actor.role === 'CUSTOMER') customerToken = actor.accessToken;
      else if (actor.role === 'RIDER' && actor.riderId) {
        const angle = (riderIdx / Math.max(1, RIDER_COUNT)) * Math.PI * 2;
        const radius = 0.005 + (riderIdx % 7) * 0.003;
        riders.push({
          index: riderIdx++,
          token: actor.accessToken,
          riderId: actor.riderId,
          lat: 37.7749 + Math.sin(angle) * radius,
          lng: -122.4194 + Math.cos(angle) * radius,
          dLat: (Math.random() - 0.5) * 0.0008,
          dLng: (Math.random() - 0.5) * 0.0008,
          acceptedOffers: 0,
          rejectedOffers: 0,
          timeoutSkips: 0,
        });
      }
    }
  } else {
    console.log(`POST /api/eval/actors returned ${evalRes.status}; falling back to /api/v1/auth/register.`);
    const admin = await registerOrLoginFallback(`load-admin-${RUN_ID}@example.test`, password, 'Load Admin', 'ADMIN');
    const cust = await registerOrLoginFallback(`load-cust-${RUN_ID}@example.test`, password, 'Load Customer', 'CUSTOMER');
    adminToken = admin.token;
    customerToken = cust.token;
    for (let i = 0; i < RIDER_COUNT; i++) {
      const r = await registerOrLoginFallback(`load-rider-${RUN_ID}-${i}@example.test`, password, `Load Rider ${i}`, 'RIDER');
      if (!r.riderId) continue;
      await timedFetch(
        `/api/riders/${encodeURIComponent(r.riderId)}/availability`,
        { method: 'POST', body: JSON.stringify({ status: 'AVAILABLE' }) },
        r.token
      );
      const angle = (i / Math.max(1, RIDER_COUNT)) * Math.PI * 2;
      const radius = 0.005 + (i % 7) * 0.003;
      riders.push({
        index: i,
        token: r.token,
        riderId: r.riderId,
        lat: 37.7749 + Math.sin(angle) * radius,
        lng: -122.4194 + Math.cos(angle) * radius,
        dLat: (Math.random() - 0.5) * 0.0008,
        dLng: (Math.random() - 0.5) * 0.0008,
        acceptedOffers: 0,
        rejectedOffers: 0,
        timeoutSkips: 0,
      });
    }
  }

  // Seed catalog and gather all open restaurants with available menu items
  await timedFetch('/api/v1/eval/seed', { method: 'POST' }, adminToken);
  const restaurantsRes = await timedFetch<Array<{ id: string; open: boolean }>>('/api/v1/restaurants?openOnly=true');
  const restaurantMenus: Array<{ restaurantId: string; menuItemId: string }> = [];
  for (const r of restaurantsRes.data ?? []) {
    const d = await timedFetch<{ menuItems: Array<{ id: string; available: boolean }> }>(
      `/api/v1/restaurants/${encodeURIComponent(r.id)}`
    );
    const menuId = d.data?.menuItems.find((m) => m.available)?.id;
    if (menuId) restaurantMenus.push({ restaurantId: r.id, menuItemId: menuId });
  }
  if (restaurantMenus.length === 0) {
    throw new Error('No open restaurant with available menu items found.');
  }

  const orders = new Map<string, OrderTracker>();
  const orderCreateLatencies: number[] = [];
  const gpsLatencies: number[] = [];
  const offerAcceptLatencies: number[] = [];
  const sseFirstEventLatencies: number[] = [];
  const sseErrors = { count: 0 };
  const sseAbort = new AbortController();
  const sseTasks: Promise<void>[] = [];

  let pingErrors = 0;
  let totalRequests = 0;
  let totalErrors = 0;
  let stopLoops = false;

  // Periodic GPS update loop (every 5s -> Redis GEO)
  const pingLoop = (async () => {
    while (!stopLoops) {
      await Promise.all(
        riders.map(async (r) => {
          r.lat += r.dLat;
          r.lng += r.dLng;
          const res = await timedFetch(
            `/api/riders/${encodeURIComponent(r.riderId)}/location`,
            { method: 'POST', body: JSON.stringify({ lat: r.lat, lng: r.lng, accuracyMeters: 8 }) },
            r.token
          );
          totalRequests++;
          if (res.status >= 200 && res.status < 300) gpsLatencies.push(res.elapsedMs);
          else {
            pingErrors++;
            totalErrors++;
          }
        })
      );
      await new Promise((resolve) => setTimeout(resolve, PING_INTERVAL_MS));
    }
  })();

  // Offer polling & race loop
  const offerLoop = (async () => {
    while (!stopLoops) {
      await Promise.all(
        riders.map(async (r) => {
          const offersRes = await timedFetch<{ offers: Array<{ offer_id: string; order_id: string }> }>(
            `/api/riders/${encodeURIComponent(r.riderId)}/offers`,
            {},
            r.token
          );
          const pending = offersRes.data?.offers ?? [];
          for (const offer of pending) {
            const roll = Math.random();
            if (roll < TIMEOUT_PROBABILITY) {
              r.timeoutSkips++;
              continue;
            }
            if (roll < TIMEOUT_PROBABILITY + REJECT_PROBABILITY) {
              await timedFetch(
                `/api/riders/${encodeURIComponent(r.riderId)}/offers/${encodeURIComponent(offer.offer_id)}/reject`,
                { method: 'POST' },
                r.token
              );
              r.rejectedOffers++;
              continue;
            }
            const acc = await timedFetch(
              `/api/riders/${encodeURIComponent(r.riderId)}/offers/${encodeURIComponent(offer.offer_id)}/accept`,
              { method: 'POST' },
              r.token
            );
            totalRequests++;
            if (acc.status >= 200 && acc.status < 300) {
              offerAcceptLatencies.push(acc.elapsedMs);
              r.acceptedOffers++;
              const tracker = orders.get(offer.order_id);
              if (tracker) {
                if (tracker.assignedAtMs === null) tracker.assignedAtMs = Date.now();
                tracker.assignedRiders.add(r.riderId);
              }
            } else {
              totalErrors++;
            }
          }
        })
      );
      await new Promise((resolve) => setTimeout(resolve, 1500));
    }
  })();

  const submitOrder = async (i: number) => {
    const target = restaurantMenus[i % restaurantMenus.length];
    const idemKey = `load-${RUN_ID}-ord-${i}`;
    const createRes = await timedFetch<{ id: string }>(
      '/api/orders',
      {
        method: 'POST',
        headers: { 'Idempotency-Key': idemKey },
        body: JSON.stringify({
          restaurantId: target.restaurantId,
          deliveryAddress: `${100 + (i % 500)} Market St, San Francisco`,
          items: [{ menuItemId: target.menuItemId, quantity: 1 }],
        }),
      },
      customerToken
    );
    totalRequests++;
    if (createRes.status !== 201 || !createRes.data?.id) {
      totalErrors++;
      return;
    }
    orderCreateLatencies.push(createRes.elapsedMs);
    const orderId = createRes.data.id;

    if (sseTasks.length < SSE_CONNECTIONS) {
      sseTasks.push(openSseProbe(orderId, customerToken, sseAbort.signal, sseFirstEventLatencies, sseErrors));
    }

    await timedFetch(
      '/api/payments/mock/simulate',
      { method: 'POST', body: JSON.stringify({ orderId, outcome: 'SUCCESS' }) },
      customerToken
    );
    await timedFetch(
      `/api/orders/${encodeURIComponent(orderId)}/status`,
      { method: 'POST', body: JSON.stringify({ status: 'ACCEPTED', note: 'Load sim accepted' }) },
      adminToken
    );
    const readyRes = await timedFetch(
      `/api/orders/${encodeURIComponent(orderId)}/status`,
      { method: 'POST', body: JSON.stringify({ status: 'READY', note: 'Load sim ready' }) },
      adminToken
    );
    if (readyRes.status >= 200 && readyRes.status < 300) {
      orders.set(orderId, { orderId, readyAtMs: Date.now(), assignedAtMs: null, assignedRiders: new Set() });
    } else {
      totalErrors++;
    }
  };

  if (CONCURRENT_BURST > 0) {
    console.log(`Executing concurrent burst of ${CONCURRENT_BURST} simultaneous orders…`);
    await Promise.all(Array.from({ length: CONCURRENT_BURST }, (_, i) => submitOrder(i)));
  } else {
    const intervalMs = Math.max(25, Math.floor((DURATION_SECONDS * 1000) / Math.max(1, ORDER_COUNT)));
    for (let i = 0; i < ORDER_COUNT; i++) {
      await submitOrder(i);
      await new Promise((resolve) => setTimeout(resolve, intervalMs));
    }
  }

  console.log('All orders submitted. Waiting 15s for pending dispatch jobs & SSE probes to settle…');
  await new Promise((resolve) => setTimeout(resolve, 15_000));
  stopLoops = true;
  sseAbort.abort();
  await Promise.all([pingLoop, offerLoop, ...sseTasks]);

  const metricsRes = await timedFetch<Record<string, unknown>>('/api/v1/admin/dispatch/metrics', {}, adminToken);
  const elapsedMinutes = Math.max(0.01, (Date.now() - runStartMs) / 60_000);
  const dispatchLatencies = [...orders.values()]
    .filter((o) => o.assignedAtMs !== null)
    .map((o) => (o.assignedAtMs as number) - o.readyAtMs);
  const doubleAssignments = [...orders.values()].filter((o) => o.assignedRiders.size > 1).length;
  const assignmentSuccessRate = orders.size === 0 ? 0 : Math.round((dispatchLatencies.length / orders.size) * 10_000) / 100;
  const measuredOrdersPerMin = Math.round((orders.size / elapsedMinutes) * 100) / 100;
  const errorRatePct = totalRequests === 0 ? 0 : Math.round(((totalErrors + sseErrors.count) / totalRequests) * 10_000) / 100;

  const report = {
    runId: RUN_ID,
    targetUrl: BASE_URL,
    workload: {
      riders: riders.length,
      restaurantsUsed: restaurantMenus.length,
      submittedOrders: orders.size,
      concurrentBurst: CONCURRENT_BURST,
      sseConnectionsOpened: sseTasks.length,
      targetDailyEquivalentOrdersPerMin: Math.round(TARGET_AVG_ORDERS_PER_MIN * 100) / 100,
    },
    throughput: {
      elapsedMinutes: Math.round(elapsedMinutes * 100) / 100,
      measuredOrdersPerMin,
      meets50kPerDayAvgThroughput: measuredOrdersPerMin >= TARGET_AVG_ORDERS_PER_MIN && errorRatePct < 1,
    },
    reliability: {
      assignmentSuccessRatePct: assignmentSuccessRate,
      doubleAssignments,
      unassignedOrders: orders.size - dispatchLatencies.length,
      gpsPingErrors: pingErrors,
      sseErrors: sseErrors.count,
      errorRatePct,
    },
    latencies: {
      orderCreateApi: summarize(orderCreateLatencies),
      redisGeoLocationUpdate: summarize(gpsLatencies),
      offerAcceptApi: summarize(offerAcceptLatencies),
      dispatchToAssignment: summarize(dispatchLatencies),
      sseFirstEventDelivery: summarize(sseFirstEventLatencies),
    },
    backendMetrics: metricsRes.data,
  };

  console.log('\n=== TOMATO LIVE PHASE 9 PERFORMANCE REPORT ===');
  console.log(JSON.stringify(report, null, 2));
}

run().catch((err) => {
  console.error('Load simulation failed:', err instanceof Error ? err.message : err);
  process.exit(1);
});
