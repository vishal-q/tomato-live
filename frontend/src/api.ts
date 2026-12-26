import type {
  AdminOverview,
  AssistantReply,
  AuthResponse,
  DelayClassificationItem,
  DispatchMetricsResponse,
  DispatchOfferRecord,
  MenuItemRecord,
  OfferPreview,
  OfferRecord,
  OrderDetailResponse,
  OrderPaymentDetails,
  OrderSummary,
  Phase2OrderResponse,
  RestaurantDetail,
  RestaurantRecord,
  RiderLocationUpdateResponse,
  RiderOfferApiItem,
  RiderRecord,
  RiderStatus,
  SupportAskResponse,
  TrackingSnapshot,
  UserProfileRecord,
  UserRole,
} from './types';

const API_BASE = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, '') || '';

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(handler: (() => void) | null) {
  unauthorizedHandler = handler;
}

async function request<T>(
  path: string,
  options: RequestInit = {},
  accessToken?: string | null
): Promise<T> {
  const headers = new Headers(options.headers);
  if (options.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (accessToken) {
    headers.set('Authorization', `Bearer ${accessToken}`);
  }
  const response = await fetch(`${API_BASE}${path}`, { ...options, headers });
  if (!response.ok) {
    if (response.status === 401 && accessToken && unauthorizedHandler) {
      unauthorizedHandler();
    }
    let message = `Request failed (${response.status})`;
    try {
      const text = await response.text();
      if (text) {
        try {
          const parsed = JSON.parse(text) as { message?: string; error?: string };
          message = parsed.message || parsed.error || message;
        } catch {
          message = text;
        }
      }
    } catch {
      // keep default status message
    }
    throw new Error(message);
  }
  return (await response.json()) as T;
}

export const api = {
  login(email: string, password: string) {
    return request<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
  },
  register(email: string, password: string, displayName: string, role: UserRole) {
    return request<AuthResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ email, password, displayName, role }),
    });
  },
  getProfile(token: string) {
    return request<UserProfileRecord>('/api/v1/auth/profile', {}, token);
  },
  updateProfile(token: string, payload: { displayName: string; phone?: string; defaultAddress?: string }) {
    return request<UserProfileRecord>(
      '/api/v1/auth/profile',
      { method: 'PUT', body: JSON.stringify(payload) },
      token
    );
  },
  changePassword(token: string, currentPassword: string, newPassword: string) {
    return request<{ changed: boolean }>(
      '/api/v1/auth/change-password',
      { method: 'POST', body: JSON.stringify({ currentPassword, newPassword }) },
      token
    );
  },
  createPhase2Order(
    token: string,
    payload: {
      restaurantId: string;
      deliveryAddress: string;
      items: Array<{ menuItemId: string; quantity: number }>;
    },
    idempotencyKey: string
  ) {
    return request<Phase2OrderResponse>(
      '/api/orders',
      {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify(payload),
      },
      token
    );
  },
  listPhase2Orders(token: string) {
    return request<Phase2OrderResponse[]>('/api/orders', {}, token);
  },
  getPhase2Order(token: string, orderId: string) {
    return request<Phase2OrderResponse>(`/api/orders/${encodeURIComponent(orderId)}`, {}, token);
  },
  updatePhase2OrderStatus(token: string, orderId: string, status: string, note?: string) {
    return request<Phase2OrderResponse>(
      `/api/orders/${encodeURIComponent(orderId)}/status`,
      { method: 'POST', body: JSON.stringify({ status, note }) },
      token
    );
  },
  listAdminUsers(token: string) {
    return request<UserProfileRecord[]>('/api/v1/admin/users', {}, token);
  },
  initiatePayment(token: string, orderId: string) {
    return request<{ paymentId: string; orderId: string; amount: number; currency: string; status: string; providerReference: string }>(
      '/api/payments/initiate',
      { method: 'POST', body: JSON.stringify({ orderId }) },
      token
    );
  },
  simulateMockPayment(token: string, orderId: string, outcome: 'SUCCESS' | 'FAILED') {
    return request<{ received: boolean; eventId: string; paymentId: string; paymentStatus: string; providerReference: string }>(
      '/api/payments/mock/simulate',
      { method: 'POST', body: JSON.stringify({ orderId, outcome }) },
      token
    );
  },
  getOrderPayment(token: string, orderId: string) {
    return request<OrderPaymentDetails>(`/api/payments/order/${encodeURIComponent(orderId)}`, {}, token);
  },
  getPaymentHistory(token: string) {
    return request<Array<{
      id: string;
      order_id: string;
      provider_payment_id: string | null;
      amount_cents: number;
      currency: string;
      status: string;
      updated_at: string;
    }>>('/api/payments/history', {}, token);
  },
  listRestaurants(openOnly = false) {
    return request<RestaurantRecord[]>(`/api/v1/restaurants?openOnly=${openOnly}`);
  },
  getRestaurant(id: string) {
    return request<RestaurantDetail>(`/api/v1/restaurants/${encodeURIComponent(id)}`);
  },
  searchMenu(q: string, vegetarian: boolean) {
    const params = new URLSearchParams();
    if (q.trim()) params.set('q', q.trim());
    if (vegetarian) params.set('vegetarian', 'true');
    return request<MenuItemRecord[]>(`/api/v1/restaurants/search/menu?${params.toString()}`);
  },
  listOffers() {
    return request<OfferRecord[]>('/api/v1/offers');
  },
  previewOffer(code: string, subtotalCents: number) {
    return request<OfferPreview>(
      `/api/v1/offers/${encodeURIComponent(code)}/preview?subtotalCents=${subtotalCents}`
    );
  },
  createOrder(
    token: string,
    payload: {
      restaurantId: string;
      deliveryAddress: string;
      offerCode?: string;
      items: Array<{ menuItemId: string; quantity: number }>;
    },
    idempotencyKey: string
  ) {
    return request<{ orderId: string; status: string; totalCents: number }>(
      '/api/v1/orders',
      {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
        body: JSON.stringify(payload),
      },
      token
    );
  },
  listOrders(token: string) {
    return request<OrderSummary[]>('/api/v1/orders', {}, token);
  },
  getOrder(token: string, orderId: string) {
    return request<OrderDetailResponse>(`/api/v1/orders/${encodeURIComponent(orderId)}`, {}, token);
  },
  getOrderEta(token: string, orderId: string) {
    return request<{ etaAvailable: boolean; distanceKm?: number; etaMinutes?: number }>(
      `/api/v1/orders/${encodeURIComponent(orderId)}/eta`,
      {},
      token
    );
  },
  openOrderStream(token: string, orderId: string) {
    const url = `${API_BASE}/api/v1/orders/${encodeURIComponent(orderId)}/stream?access_token=${encodeURIComponent(token)}`;
    return new EventSource(url);
  },
  getTrackingSnapshot(token: string, orderId: string) {
    return request<TrackingSnapshot>(
      `/api/orders/${encodeURIComponent(orderId)}/tracking-snapshot`,
      {},
      token
    );
  },
  openOrderTrackStream(token: string, orderId: string) {
    const url = `${API_BASE}/api/orders/${encodeURIComponent(orderId)}/track?access_token=${encodeURIComponent(token)}`;
    return new EventSource(url);
  },
  saveDeliveryCoordinates(token: string, orderId: string, lat: number, lng: number) {
    return request<{ orderId: string; lat: number; lng: number; updatedAt: string }>(
      `/api/orders/${encodeURIComponent(orderId)}/delivery-coordinates`,
      { method: 'POST', body: JSON.stringify({ lat, lng }) },
      token
    );
  },
  askSupport(token: string, question: string, orderId?: string | null) {
    return request<SupportAskResponse>(
      '/api/support/ask',
      {
        method: 'POST',
        body: JSON.stringify({ question, ...(orderId ? { orderId } : {}) }),
      },
      token
    );
  },
  listAdminDelays(token: string, limit = 50) {
    return request<DelayClassificationItem[]>(`/api/v1/admin/delays?limit=${limit}`, {}, token);
  },
  classifyAdminOrderDelay(token: string, orderId: string) {
    return request<{ id: string; orderId: string; category: string; confidence: number; summary: string }>(
      `/api/v1/admin/delays/${encodeURIComponent(orderId)}/classify`,
      { method: 'POST' },
      token
    );
  },
  getRiderProfile(token: string) {
    return request<RiderRecord>('/api/v1/riders/me', {}, token);
  },
  updateRiderStatus(token: string, status: RiderStatus) {
    return request<RiderRecord>(
      '/api/v1/riders/status',
      { method: 'POST', body: JSON.stringify({ status }) },
      token
    );
  },
  pingRiderLocation(token: string, latitude: number, longitude: number) {
    return request<{ storedIn: string; broadcastOrders: number }>(
      '/api/v1/riders/location',
      { method: 'POST', body: JSON.stringify({ latitude, longitude }) },
      token
    );
  },
  postRiderLocationById(
    token: string,
    riderId: string,
    lat: number,
    lng: number,
    accuracyMeters?: number
  ) {
    return request<RiderLocationUpdateResponse>(
      `/api/riders/${encodeURIComponent(riderId)}/location`,
      {
        method: 'POST',
        body: JSON.stringify({ lat, lng, ...(accuracyMeters !== undefined ? { accuracyMeters } : {}) }),
      },
      token
    );
  },
  setRiderAvailabilityById(token: string, riderId: string, status: RiderStatus) {
    return request<RiderRecord>(
      `/api/riders/${encodeURIComponent(riderId)}/availability`,
      { method: 'POST', body: JSON.stringify({ status }) },
      token
    );
  },
  getRiderOffersById(token: string, riderId: string) {
    return request<{ offers: RiderOfferApiItem[] }>(
      `/api/riders/${encodeURIComponent(riderId)}/offers`,
      {},
      token
    );
  },
  acceptRiderOfferById(token: string, riderId: string, offerId: string) {
    return request<{
      accepted: boolean;
      offer_id: string;
      order_id: string;
      rider_id: string;
      assignment_id: string;
      order_status: string;
      idempotent_replay: boolean;
    }>(
      `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/accept`,
      { method: 'POST' },
      token
    );
  },
  rejectRiderOfferById(token: string, riderId: string, offerId: string) {
    return request<{ rejected: boolean; offer_id: string; status: string }>(
      `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/reject`,
      { method: 'POST' },
      token
    );
  },
  getPendingOffers(token: string) {
    return request<DispatchOfferRecord[]>('/api/v1/dispatch/offers/pending', {}, token);
  },
  acceptDispatchOffer(token: string, offerId: string) {
    return request<{ accepted: boolean; orderId: string; status: string }>(
      `/api/v1/dispatch/offers/${encodeURIComponent(offerId)}/accept`,
      { method: 'POST' },
      token
    );
  },
  rejectDispatchOffer(token: string, offerId: string) {
    return request<{ rejected: boolean; status: string }>(
      `/api/v1/dispatch/offers/${encodeURIComponent(offerId)}/reject`,
      { method: 'POST' },
      token
    );
  },
  pickupOrder(token: string, orderId: string) {
    return request<{ orderId: string; status: string }>(
      `/api/v1/riders/orders/${encodeURIComponent(orderId)}/pickup`,
      { method: 'POST' },
      token
    );
  },
  deliverOrder(token: string, orderId: string) {
    return request<{ orderId: string; status: string }>(
      `/api/v1/riders/orders/${encodeURIComponent(orderId)}/deliver`,
      { method: 'POST' },
      token
    );
  },
  getRestaurantOrders(token: string) {
    return request<Array<{
      id: string;
      status: string;
      total_cents: number;
      currency: string;
      delivery_address: string;
      created_at: string;
    }>>('/api/v1/restaurant-portal/orders', {}, token);
  },
  markOrderPreparing(token: string, orderId: string) {
    return request<{ orderId: string; status: string }>(
      `/api/v1/restaurant-portal/orders/${encodeURIComponent(orderId)}/preparing`,
      { method: 'POST' },
      token
    );
  },
  markOrderReady(token: string, orderId: string) {
    return request<{ orderId: string; status: string }>(
      `/api/v1/restaurant-portal/orders/${encodeURIComponent(orderId)}/ready`,
      { method: 'POST' },
      token
    );
  },
  getAdminOverview(token: string) {
    return request<AdminOverview>('/api/v1/admin/overview', {}, token);
  },
  getDispatchMetrics(token: string) {
    return request<DispatchMetricsResponse>('/api/v1/admin/dispatch/metrics', {}, token);
  },
  seedEvalCatalog(token: string) {
    return request<{ seeded: boolean }>('/api/v1/eval/seed', { method: 'POST' }, token);
  },
  chatAssistant(token: string, message: string) {
    return request<AssistantReply>(
      '/api/v1/assistant/chat',
      { method: 'POST', body: JSON.stringify({ message }) },
      token
    );
  },
};

export function formatMoney(cents: number, currency = 'USD'): string {
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency,
  }).format(cents / 100);
}
