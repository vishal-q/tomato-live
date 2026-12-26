export type UserRole = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN';

export type OrderStatus =
  | 'CREATED'
  | 'PENDING_ASSIGNMENT'
  | 'PREPARING'
  | 'READY_FOR_PICKUP'
  | 'ASSIGNED'
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED';

export type RiderStatus = 'OFFLINE' | 'AVAILABLE' | 'BUSY' | 'UNAVAILABLE' | 'SUSPENDED';

export interface UserSummary {
  id: string;
  email: string;
  displayName: string;
  role: UserRole;
  customerId: string | null;
  restaurantId: string | null;
  riderId: string | null;
}

export interface UserProfileRecord extends UserSummary {
  phone: string | null;
  defaultAddress: string | null;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Phase2OrderResponse {
  id: string;
  status: OrderStatus;
  total: number;
  subtotal: number;
  deliveryFee: number;
  currency: string;
  customerId: string;
  restaurantId: string;
  assignedRiderId: string | null;
  deliveryAddress: string;
  items: Array<{
    id: string;
    menuItemId: string;
    name: string;
    quantity: number;
    unitPriceCents: number;
    lineTotalCents: number;
  }>;
  history: OrderStatusHistoryRecord[];
  createdAt: string;
  updatedAt: string;
}

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
  user: UserSummary;
}

export interface RestaurantRecord {
  id: string;
  name: string;
  cuisine: string;
  address: string;
  open: boolean;
  pickupLatitude: number;
  pickupLongitude: number;
}

export interface MenuItemRecord {
  id: string;
  restaurantId: string;
  name: string;
  category: string;
  description: string;
  priceCents: number;
  currency: string;
  vegetarian: boolean;
  available: boolean;
}

export interface RestaurantDetail {
  restaurant: RestaurantRecord;
  menuItems: MenuItemRecord[];
}

export interface OfferRecord {
  id: string;
  code: string;
  title: string;
  description: string;
  discountType: 'PERCENT' | 'FIXED_CENTS';
  discountValue: number;
  minOrderCents: number;
  maxDiscountCents: number | null;
  usageLimit: number | null;
  usedCount: number;
  active: boolean;
  validUntil: string;
}

export interface OfferPreview {
  code: string;
  title: string;
  applicable: boolean;
  subtotalCents: number;
  discountCents: number;
  totalCents: number;
}

export interface OrderSummary {
  id: string;
  restaurantId: string;
  assignedRiderId: string | null;
  status: OrderStatus;
  totalCents: number;
  currency: string;
  deliveryAddress: string;
  createdAt: string;
  updatedAt: string;
}

export interface OrderStatusHistoryRecord {
  id: string;
  orderId: string;
  fromStatus: string | null;
  toStatus: OrderStatus;
  actorRole: string;
  actorId: string | null;
  note: string;
  createdAt: string;
}

export interface PaymentRecord {
  id: string;
  orderId: string;
  amountCents: number;
  currency: string;
  status: 'PENDING' | 'SUCCESS' | 'SUCCEEDED' | 'FAILED' | 'REFUNDED' | 'UNPAID';
  providerPaymentId?: string | null;
  webhookEventId?: string | null;
  updatedAt: string;
}

export interface PaymentTransactionRecord {
  id: string;
  payment_id: string;
  order_id: string;
  provider_reference: string | null;
  webhook_event_id: string | null;
  event_type: string;
  amount_cents: number;
  currency: string;
  status: string;
  raw_summary: string;
  created_at: string;
  processed_at: string | null;
}

export interface OrderPaymentDetails {
  orderId: string;
  orderTotalCents: number;
  currency: string;
  payment: {
    id?: string;
    status: string;
    provider_payment_id?: string | null;
    webhook_event_id?: string | null;
    amount_cents?: number;
    currency?: string;
    updated_at?: string;
    processed_at?: string | null;
  };
  transactions: PaymentTransactionRecord[];
}

export interface OrderDetailResponse {
  order: {
    id: string;
    customerId: string;
    restaurantId: string;
    assignedRiderId: string | null;
    status: OrderStatus;
    totalCents: number;
    currency: string;
    deliveryAddress: string;
    version: number;
    createdAt: string;
    updatedAt: string;
  };
  payment: PaymentRecord | null;
  history: OrderStatusHistoryRecord[];
}

export interface RiderRecord {
  id: string;
  displayName: string;
  status: RiderStatus;
  activeOrders: number;
  maxCapacity: number;
  version: number;
}

export interface DispatchOfferRecord {
  id: string;
  orderId: string;
  riderId: string;
  reservationId: string | null;
  distanceKm: number;
  status: 'PENDING' | 'ACCEPTED' | 'REJECTED' | 'EXPIRED' | 'CANCELLED';
  expiresAt: string;
  createdAt: string;
}

export interface RiderOfferApiItem {
  offer_id: string;
  order_id: string;
  rider_id: string;
  distance_km: number;
  status: 'PENDING' | 'ACCEPTED' | 'REJECTED' | 'EXPIRED' | 'CANCELLED';
  expires_at: string;
  created_at: string;
}

export interface RiderLocationUpdateResponse {
  rider_id: string;
  lat: number;
  lng: number;
  accuracy_meters: number | null;
  status: RiderStatus;
  eligible_for_dispatch: boolean;
  stored_in: string;
  history_recorded: boolean;
  broadcast_orders: number;
  timestamp: string;
}

export interface DispatchMetricsResponse {
  totalDispatchJobs: number;
  pendingDispatchJobs: number;
  publishedDispatchJobs: number;
  assignedDispatchJobs: number;
  failedDispatchJobs: number;
  successfulAssignments: number;
  failedAssignments: number;
  activeOffers: number;
  expiredOffers: number;
  rejectedOffers: number;
  cancelledOffers: number;
  avgDispatchTimeMs: number;
  unassignedReadyOrders: number;
  availableRiders: number;
  busyRiders: number;
  unavailableRiders: number;
  offlineRiders: number;
  totalActiveOrders: number;
  totalRiderCapacity: number;
  capacityUtilizationPercent: number;
  redisTrackedRiders: number;
  redisFreshRiders: number;
  redisAvailable: boolean;
  generatedAt: string;
}

export interface AdminOverview {
  ordersByStatus: Array<{ status: string; count: number }>;
  riders: Array<{
    id: string;
    display_name: string;
    status: string;
    active_orders: number;
    max_capacity: number;
    updated_at: string;
  }>;
  pendingDispatchOffers: DispatchOfferRecord[];
  pendingOutboxEvents: number;
  databaseDialect: string;
  timestamp: string;
}

export interface ToolInvocation {
  toolName: string;
  result: unknown;
}

export interface AssistantReply {
  provider: string;
  reply: string;
  toolCalls: ToolInvocation[];
}

export interface LiveRiderLocation {
  riderId: string;
  latitude: number;
  longitude: number;
  distanceKm?: number;
  etaMinutes?: number;
  timestamp: string;
}

export interface TrackingEtaResult {
  available: boolean;
  minutes: number | null;
  distanceKm: number | null;
  distanceType: string;
  reason: string;
  calculatedAt: string;
  locationUpdatedAt: string | null;
  staleLocation: boolean;
  trafficDataIncluded: boolean;
}

export interface TrackingSnapshot {
  orderId: string;
  status: OrderStatus;
  deliveryAddress: string;
  assignedRiderId: string | null;
  riderStatus: RiderStatus | null;
  riderOffline: boolean;
  redisAvailable: boolean;
  paymentStatus: string;
  paymentUpdatedAt: string | null;
  restaurant: {
    id: string;
    name: string;
    address: string;
    lat: number;
    lng: number;
  } | null;
  deliveryLocation: {
    lat: number;
    lng: number;
  } | null;
  riderLocation: {
    lat: number;
    lng: number;
    updatedAt: string | null;
    stale: boolean;
  } | null;
  eta: TrackingEtaResult;
  timeline: OrderStatusHistoryRecord[];
  generatedAt: string;
}

export interface SupportToolCallRecord {
  toolName: string;
  result: Record<string, unknown>;
}

export interface SupportAskResponse {
  reply: string;
  provider: string;
  grounded: boolean;
  llmGenerated: boolean;
  orderId: string | null;
  toolCalls: SupportToolCallRecord[];
  delayCategory: string | null;
  rateLimitRemaining: number;
  timestamp: string;
}

export interface DelayClassificationItem {
  id: string;
  order_id: string;
  category: string;
  confidence: number;
  evidence_json: string;
  summary: string;
  source: string;
  classified_at: string;
}
