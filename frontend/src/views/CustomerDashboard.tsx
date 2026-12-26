import { FormEvent, useMemo } from 'react';
import {
  ArrowRight, ChefHat, Clock, Leaf, MapPin,
  Minus, Package, Plus, Search, ShoppingBag, Tag, Ticket,
} from 'lucide-react';
import { formatMoney } from '../api';
import type {
  MenuItemRecord, OfferPreview, OfferRecord, OrderDetailResponse,
  OrderPaymentDetails, OrderSummary, Phase2OrderResponse,
  RestaurantDetail, RestaurantRecord, UserSummary,
} from '../types';
import { LiveTrackingPanel } from '../components/LiveTrackingPanel';
import { SupportChatPanel } from '../components/SupportChatPanel';
import { Button } from '../components/ui/Button';
import { Card, CardHeader } from '../components/ui/Card';
import { Badge, StatusBadge } from '../components/ui/Badge';
import { EmptyState, ErrorState } from '../components/ui/EmptyState';
import { SkeletonCard } from '../components/ui/Spinner';

interface CartEntry { item: MenuItemRecord; quantity: number; }
const DELIVERY_FEE_CENTS = 399;
const PHASE2_STEPS = ['PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED'] as const;
const ORDER_STEPS  = ['CREATED','PENDING_ASSIGNMENT','PREPARING','READY_FOR_PICKUP','ASSIGNED','PICKED_UP','DELIVERED'] as const;

interface Props {
  user: UserSummary | null; accessToken: string | null;
  restaurants: RestaurantRecord[]; selectedRestaurant: RestaurantDetail | null;
  offers: OfferRecord[]; catalogLoading: boolean; catalogError: string | null;
  cart: Record<string, CartEntry>; deliveryAddress: string;
  offerCode: string; offerPreview: OfferPreview | null; checkoutBusy: boolean;
  orders: OrderSummary[]; selectedOrderId: string | null;
  orderDetail: OrderDetailResponse | null; selectedOrderPayment: OrderPaymentDetails | null;
  paymentHistory: Array<{ id:string; order_id:string; provider_payment_id:string|null; amount_cents:number; currency:string; status:string; updated_at:string }>;
  paymentBusy: boolean; phase2Orders: Phase2OrderResponse[];
  sseState: 'idle'|'connected'|'reconnecting'; searchQuery: string; vegOnly: boolean;
  onSelectRestaurant:(id:string)=>void; onAdjustCart:(item:MenuItemRecord,delta:number)=>void;
  onSetDeliveryAddress:(v:string)=>void; onSetOfferCode:(v:string)=>void;
  onPreviewOffer:()=>void; onPlaceOrder:(e:FormEvent)=>void;
  onSelectOrderId:(id:string)=>void;
  onPaymentAction:(orderId:string,outcome:'SUCCESS'|'FAILED')=>void;
  onPhase2StatusUpdate:(orderId:string,status:string,note?:string)=>void;
  onLoadCatalog:()=>void; onOpenAuth:()=>void;
  onSearchQuery:(q:string)=>void; onVegOnly:(v:boolean)=>void;
  onStatusUpdated:()=>void; onNotice:(kind:'ok'|'error',text:string)=>void;
}

const CUISINE_EMOJI: Record<string,string> = {
  Italian:'🍕', Japanese:'🍱', Indian:'🍛', Mexican:'🌮', Chinese:'🥡',
  American:'🍔', Thai:'🍜', Mediterranean:'🥗', French:'🥐', Greek:'🫒',
  Korean:'🍖', Vietnamese:'🍲',
};

export function CustomerDashboard({
  user, accessToken, restaurants, selectedRestaurant, offers,
  catalogLoading, catalogError, cart, deliveryAddress, offerCode,
  offerPreview, checkoutBusy, orders, selectedOrderId, orderDetail,
  selectedOrderPayment, paymentHistory, paymentBusy, phase2Orders,
  sseState, searchQuery, vegOnly,
  onSelectRestaurant, onAdjustCart, onSetDeliveryAddress, onSetOfferCode,
  onPreviewOffer, onPlaceOrder, onSelectOrderId, onPaymentAction,
  onPhase2StatusUpdate, onLoadCatalog, onOpenAuth, onSearchQuery, onVegOnly,
  onStatusUpdated, onNotice,
}: Props) {

  const filteredMenu = useMemo(() => {
    if (!selectedRestaurant) return [];
    const q = searchQuery.trim().toLowerCase();
    return selectedRestaurant.menuItems.filter(item => {
      if (vegOnly && !item.vegetarian) return false;
      if (!q) return true;
      return item.name.toLowerCase().includes(q) || item.description.toLowerCase().includes(q) || item.category.toLowerCase().includes(q);
    });
  }, [selectedRestaurant, searchQuery, vegOnly]);

  const menuByCategory = useMemo(() => {
    const g: Record<string, MenuItemRecord[]> = {};
    for (const item of filteredMenu) (g[item.category] ??= []).push(item);
    return g;
  }, [filteredMenu]);

  const cartEntries   = useMemo(() => Object.values(cart), [cart]);
  const subtotalCents = useMemo(() => cartEntries.reduce((s,e) => s + e.item.priceCents * e.quantity, 0), [cartEntries]);
  const totalItems    = cartEntries.reduce((s,e) => s + e.quantity, 0);
  const activeStepIndex = orderDetail ? ORDER_STEPS.indexOf(orderDetail.order.status as (typeof ORDER_STEPS)[number]) : -1;
  void activeStepIndex; // consumed by progress bar renderer below

  void phase2Orders; // used by parent for phase2 tracking

  return (
    <div className="space-y-10 animate-fade-in">

      {/* ── Hero ── */}
      <section className="relative overflow-hidden rounded-[22px] bg-gradient-to-br from-[#17161A] via-[#1F1D24] to-[#2D1F1A] px-8 py-12">
        {/* Decorative blobs */}
        <div className="pointer-events-none absolute -right-10 -top-10 h-72 w-72 rounded-full bg-[#E8472A]/15 blur-3xl" />
        <div className="pointer-events-none absolute right-32 bottom-0 h-48 w-48 rounded-full bg-[#D97706]/10 blur-3xl" />
        <div className="pointer-events-none absolute right-16 top-1/2 -translate-y-1/2 text-9xl select-none opacity-10 animate-float">🍅</div>

        <div className="relative z-10 max-w-lg">
          <div className="inline-flex items-center gap-2 rounded-full bg-white/10 px-3 py-1.5 text-xs font-medium text-white/80 mb-5 backdrop-blur-sm">
            <span className="h-1.5 w-1.5 rounded-full bg-[#16A34A] animate-pulse-dot" />
            Live dispatch · Redis GEO · RabbitMQ
          </div>
          <h1 className="font-[family-name:var(--font-display)] text-5xl font-bold leading-tight text-white text-balance">
            Fresh kitchens,<br/>
            <span className="gradient-text">dispatched live</span>
          </h1>
          <p className="mt-4 text-sm text-white/60 leading-relaxed max-w-sm">
            Real-time order tracking, live rider GPS, and ETA powered by Java 21 + Spring Boot 3.
          </p>
          {!user && (
            <Button variant="primary" size="lg" className="mt-7 shadow-lg shadow-[#E8472A]/30"
              onClick={onOpenAuth} iconRight={<ArrowRight className="h-4 w-4" />}>
              Sign in to order
            </Button>
          )}
        </div>
      </section>

      {/* ── Restaurant + Cart ── */}
      <div className="grid grid-cols-1 gap-8 lg:grid-cols-12 items-start">
        <section className="lg:col-span-8 space-y-6">

          {catalogError && <ErrorState title="Backend unavailable" message={catalogError} onRetry={onLoadCatalog} />}
          {catalogLoading && (
            <div className="grid grid-cols-2 gap-4 sm:grid-cols-3 stagger">
              {[0,1,2].map(n => <SkeletonCard key={n} lines={3} />)}
            </div>
          )}
          {!catalogLoading && !catalogError && restaurants.length === 0 && (
            <EmptyState icon={<ChefHat className="h-6 w-6" />} title="No restaurants yet"
              description="Sign in as Admin and seed the catalog when ENABLE_EVAL_ENDPOINTS=true." />
          )}

          {/* Restaurant cards */}
          {!catalogLoading && restaurants.length > 0 && (
            <div>
              <p className="text-xs font-semibold uppercase tracking-widest text-[--text-muted] mb-3">Restaurants nearby</p>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-3 stagger">
                {restaurants.map(rest => {
                  const isSelected = selectedRestaurant?.restaurant.id === rest.id;
                  return (
                    <button key={rest.id} onClick={() => void onSelectRestaurant(rest.id)}
                      className={[
                        'group text-left rounded-[14px] border p-4 transition-all cursor-pointer theme-transition',
                        isSelected
                          ? 'border-[--text-primary] bg-[--bg-surface] shadow-md'
                          : 'border-[--border-soft] bg-[--bg-surface] hover:border-[--border-medium] hover:shadow-sm',
                      ].join(' ')}
                    >
                      <div className="flex items-start justify-between gap-2">
                        <div className="flex h-11 w-11 items-center justify-center rounded-[10px] bg-[--bg-surface-2] text-2xl shrink-0 theme-transition">
                          {CUISINE_EMOJI[rest.cuisine] ?? '🍽️'}
                        </div>
                        <Badge variant={rest.open ? 'herb' : 'muted'} dot={rest.open} pulse={rest.open}>
                          {rest.open ? 'Open' : 'Closed'}
                        </Badge>
                      </div>
                      <p className="mt-3 font-semibold text-sm text-[--text-primary] leading-tight">{rest.name}</p>
                      <p className="mt-0.5 text-xs text-[--text-muted]">{rest.cuisine}</p>
                      <p className="mt-1.5 flex items-center gap-1 text-[11px] text-[--text-faint]">
                        <MapPin className="h-3 w-3 shrink-0" /><span className="truncate">{rest.address}</span>
                      </p>
                      {isSelected && (
                        <div className="mt-2 flex items-center gap-1 text-[11px] font-semibold text-[#E8472A]">
                          Viewing menu <ArrowRight className="h-3 w-3 animate-bounce-x" />
                        </div>
                      )}
                    </button>
                  );
                })}
              </div>
            </div>
          )}

          {/* Menu */}
          {selectedRestaurant && (
            <Card>
              <CardHeader>
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <div>
                    <h2 className="font-semibold text-[--text-primary]">{selectedRestaurant.restaurant.name}</h2>
                    <p className="text-xs text-[--text-muted] mt-0.5 flex items-center gap-1">
                      <MapPin className="h-3 w-3" />{selectedRestaurant.restaurant.address}
                    </p>
                  </div>
                  <div className="flex items-center gap-2">
                    <div className="relative">
                      <Search className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-[--text-faint]" />
                      <input value={searchQuery} onChange={e => onSearchQuery(e.target.value)} placeholder="Search menu…"
                        className="rounded-[8px] border border-[--border-medium] bg-[--bg-surface-2] py-2 pl-8 pr-3 text-sm text-[--text-primary] outline-none focus:border-[--text-primary] transition-colors theme-transition w-40"
                      />
                    </div>
                    <button onClick={() => onVegOnly(!vegOnly)}
                      className={[
                        'inline-flex items-center gap-1.5 rounded-[8px] border px-3 py-2 text-xs font-semibold transition-colors cursor-pointer theme-transition',
                        vegOnly ? 'border-[#16A34A] bg-[#DCFCE7] text-[#15803D]' : 'border-[--border-medium] bg-[--bg-surface] text-[--text-muted] hover:border-[--border-strong]',
                      ].join(' ')}
                    ><Leaf className="h-3 w-3" /> Veg</button>
                  </div>
                </div>
              </CardHeader>
              {Object.entries(menuByCategory).length === 0 ? (
                <EmptyState icon={<Search className="h-5 w-5" />} title="No items match" description="Try a different search or remove the vegetarian filter." />
              ) : (
                Object.entries(menuByCategory).map(([category, items]) => (
                  <div key={category}>
                    <div className="px-5 py-2.5 bg-[--bg-surface-2] border-b border-[--border-soft] theme-transition">
                      <span className="text-[11px] font-semibold uppercase tracking-widest text-[--text-muted]">{category}</span>
                    </div>
                    <div className="divide-y divide-[--border-soft]">
                      {items.map(item => {
                        const qty = cart[item.id]?.quantity ?? 0;
                        return (
                          <div key={item.id} className="flex items-start justify-between gap-4 px-5 py-4 hover:bg-[--bg-surface-2] transition-colors theme-transition">
                            <div className="flex-1 min-w-0">
                              <div className="flex items-center gap-2 flex-wrap">
                                <h3 className="text-sm font-semibold text-[--text-primary]">{item.name}</h3>
                                {item.vegetarian && <Badge variant="herb" size="xs"><Leaf className="h-2.5 w-2.5 mr-0.5"/>Veg</Badge>}
                                {!item.available && <Badge variant="muted" size="xs">Unavailable</Badge>}
                              </div>
                              <p className="mt-1 text-xs text-[--text-muted] leading-relaxed line-clamp-2">{item.description}</p>
                            </div>
                            <div className="flex flex-col items-end gap-2 shrink-0">
                              <span className="font-[family-name:var(--font-mono)] text-sm font-semibold tabular-nums text-[--text-primary]">
                                {formatMoney(item.priceCents, item.currency)}
                              </span>
                              {qty === 0 ? (
                                <Button variant="outline" size="xs" onClick={() => onAdjustCart(item,1)} disabled={!item.available}>Add</Button>
                              ) : (
                                <div className="flex items-center gap-1 rounded-[8px] border border-[--border-medium] p-0.5 theme-transition">
                                  <button aria-label="Remove one" onClick={() => onAdjustCart(item,-1)}
                                    className="flex h-6 w-6 items-center justify-center rounded-[5px] hover:bg-[--bg-surface-2] transition-colors cursor-pointer">
                                    <Minus className="h-3 w-3 text-[--text-primary]" />
                                  </button>
                                  <span className="w-6 text-center text-xs font-bold tabular-nums text-[--text-primary]">{qty}</span>
                                  <button aria-label="Add one" onClick={() => onAdjustCart(item,1)}
                                    className="flex h-6 w-6 items-center justify-center rounded-[5px] hover:bg-[--bg-surface-2] transition-colors cursor-pointer">
                                    <Plus className="h-3 w-3 text-[--text-primary]" />
                                  </button>
                                </div>
                              )}
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  </div>
                ))
              )}
            </Card>
          )}

          {/* Offers */}
          {offers.length > 0 && (
            <div>
              <p className="text-xs font-semibold uppercase tracking-widest text-[--text-muted] mb-3 flex items-center gap-1.5">
                <Ticket className="h-3.5 w-3.5" /> Available offers
              </p>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 stagger">
                {offers.map(offer => (
                  <div key={offer.id} className="rounded-[14px] border border-dashed border-[#E8472A]/40 bg-[#E8472A]/4 p-4 hover:border-[#E8472A] transition-colors theme-transition">
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex h-8 w-8 items-center justify-center rounded-[8px] bg-[#E8472A]">
                        <Tag className="h-4 w-4 text-white" />
                      </div>
                      <span className="font-[family-name:var(--font-mono)] text-sm font-bold text-[#E8472A]">{offer.code}</span>
                    </div>
                    <p className="mt-2 text-sm font-semibold text-[--text-primary]">{offer.title}</p>
                    <p className="mt-0.5 text-xs text-[--text-muted]">{offer.description}</p>
                    <div className="mt-2 flex items-center justify-between gap-2">
                      <span className="text-[11px] text-[--text-muted]">Min {formatMoney(offer.minOrderCents)}</span>
                      <button onClick={() => onSetOfferCode(offer.code)}
                        className="text-xs font-semibold text-[#E8472A] underline cursor-pointer hover:no-underline">
                        Apply →
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </section>

        {/* ── Cart ── */}
        <aside className="lg:col-span-4">
          <form onSubmit={onPlaceOrder} className="sticky top-24 card overflow-hidden shadow-lg theme-transition">
            <div className="flex items-center justify-between gap-2 border-b border-[--border-soft] px-5 py-4 bg-gradient-to-r from-[--bg-surface-2] to-[--bg-surface] theme-transition">
              <div className="flex items-center gap-2">
                <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#E8472A]">
                  <ShoppingBag className="h-4 w-4 text-white" />
                </div>
                <h2 className="font-semibold text-[--text-primary]">Your order</h2>
              </div>
              {totalItems > 0 && <Badge variant="tomato">{totalItems} item{totalItems !== 1 && 's'}</Badge>}
            </div>

            <div className="p-5 space-y-4">
              {cartEntries.length === 0 ? (
                <div className="py-6 text-center">
                  <ShoppingBag className="h-8 w-8 text-[--border-medium] mx-auto mb-2" />
                  <p className="text-sm text-[--text-faint]">Cart is empty</p>
                  <p className="text-xs text-[--text-faint] mt-0.5">Add items from the menu</p>
                </div>
              ) : (
                <div className="divide-y divide-[--border-soft] -mx-1">
                  {cartEntries.map(({ item, quantity }) => (
                    <div key={item.id} className="flex items-center justify-between gap-3 py-2.5 px-1">
                      <div className="flex items-center gap-2 min-w-0">
                        <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[--text-primary] text-[--bg-canvas] text-[10px] font-bold">{quantity}</span>
                        <span className="text-sm text-[--text-primary] truncate">{item.name}</span>
                      </div>
                      <span className="font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-muted] shrink-0">
                        {formatMoney(item.priceCents * quantity, item.currency)}
                      </span>
                    </div>
                  ))}
                </div>
              )}

              <div>
                <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Delivery address</label>
                <div className="relative">
                  <MapPin className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-[--text-faint]" />
                  <input value={deliveryAddress} onChange={e => onSetDeliveryAddress(e.target.value)} placeholder="Enter your address…"
                    className="w-full rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] py-2.5 pl-8 pr-3 text-sm text-[--text-primary] placeholder:text-[--text-faint] outline-none focus:border-[--text-primary] transition-colors theme-transition"
                  />
                </div>
              </div>

              <div>
                <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Offer code</label>
                <div className="flex gap-2">
                  <input value={offerCode} onChange={e => onSetOfferCode(e.target.value.toUpperCase())} placeholder="e.g. SAVE10"
                    className="flex-1 rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] px-3 py-2.5 font-[family-name:var(--font-mono)] text-xs uppercase tracking-wider text-[--text-primary] outline-none focus:border-[--text-primary] transition-colors theme-transition"
                  />
                  <Button type="button" variant="outline" size="sm" onClick={onPreviewOffer}>Apply</Button>
                </div>
                {offerPreview?.applicable && (
                  <p className="mt-1.5 text-xs text-[#16A34A] font-medium flex items-center gap-1">
                    <Tag className="h-3 w-3" />{offerPreview.title} — saves {formatMoney(offerPreview.discountCents)}
                  </p>
                )}
              </div>

              {cartEntries.length > 0 && (
                <div className="rounded-[10px] bg-[--bg-surface-2] p-3.5 space-y-2 text-sm theme-transition">
                  <div className="flex justify-between text-[--text-muted]">
                    <span>Subtotal</span>
                    <span className="font-[family-name:var(--font-mono)] tabular-nums">{formatMoney(subtotalCents)}</span>
                  </div>
                  {offerPreview?.applicable ? (
                    <div className="flex justify-between text-[#16A34A]">
                      <span>Discount ({offerPreview.code})</span>
                      <span className="font-[family-name:var(--font-mono)] tabular-nums">−{formatMoney(offerPreview.discountCents)}</span>
                    </div>
                  ) : (
                    <div className="flex justify-between text-[--text-muted]">
                      <span className="flex items-center gap-1"><Clock className="h-3 w-3" /> Delivery fee</span>
                      <span className="font-[family-name:var(--font-mono)] tabular-nums">{formatMoney(DELIVERY_FEE_CENTS)}</span>
                    </div>
                  )}
                  <div className="flex justify-between pt-1.5 border-t border-[--border-soft] font-semibold text-[--text-primary]">
                    <span>Total</span>
                    <span className="font-[family-name:var(--font-mono)] tabular-nums">
                      {formatMoney(offerPreview?.applicable ? offerPreview.totalCents : subtotalCents + DELIVERY_FEE_CENTS)}
                    </span>
                  </div>
                </div>
              )}

              <Button type="submit" variant="primary" size="lg" fullWidth loading={checkoutBusy}
                disabled={cartEntries.length === 0} iconRight={<ArrowRight className="h-4 w-4" />}
                className="shadow-md shadow-[#E8472A]/20">
                {checkoutBusy ? 'Placing order…' : user ? 'Place order' : 'Sign in to order'}
              </Button>
            </div>
          </form>
        </aside>
      </div>

      {/* ── Orders section ── */}
      {user && (
        <section className="border-t border-[--border-soft] pt-8 space-y-6 animate-fade-in theme-transition">
          <div className="flex items-center gap-2">
            <Package className="h-5 w-5 text-[#E8472A]" />
            <h2 className="font-[family-name:var(--font-display)] text-xl font-bold text-[--text-primary]">Your Orders</h2>
          </div>
          <div className="grid grid-cols-1 gap-8 lg:grid-cols-12 items-start">
            {/* Order list */}
            <div className="lg:col-span-4 space-y-2">
              {orders.length === 0 ? (
                <EmptyState icon={<ShoppingBag className="h-5 w-5" />} title="No orders yet" description="Place your first order above." />
              ) : (
                orders.map(ord => (
                  <button key={ord.id} onClick={() => onSelectOrderId(ord.id)}
                    className={[
                      'w-full text-left rounded-[12px] border p-4 transition-all cursor-pointer theme-transition',
                      selectedOrderId === ord.id
                        ? 'border-[--text-primary] bg-[--bg-surface] shadow-sm'
                        : 'border-[--border-soft] bg-[--bg-surface] hover:border-[--border-medium]',
                    ].join(' ')}
                  >
                    <div className="flex items-start justify-between gap-2">
                      <StatusBadge status={ord.status} />
                      <span className="font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-muted]">
                        {formatMoney(ord.totalCents, ord.currency)}
                      </span>
                    </div>
                    <p className="mt-2 text-xs text-[--text-muted] flex items-start gap-1">
                      <MapPin className="h-3 w-3 shrink-0 mt-0.5" /><span className="line-clamp-2">{ord.deliveryAddress}</span>
                    </p>
                    <p className="mt-1.5 font-[family-name:var(--font-mono)] text-[10px] tabular-nums text-[--text-faint]">
                      {new Date(ord.createdAt).toLocaleString()}
                    </p>
                  </button>
                ))
              )}
            </div>

            {/* Detail panel */}
            <div className="lg:col-span-8 space-y-5">
              {selectedOrderId && accessToken ? (
                <LiveTrackingPanel accessToken={accessToken} orderId={selectedOrderId}
                  canSetDeliveryCoords={user.role === 'CUSTOMER'}
                  onStatusUpdated={onStatusUpdated} onNotice={onNotice} />
              ) : (
                <div className="card p-8 text-center theme-transition">
                  <Package className="h-10 w-10 text-[--border-medium] mx-auto mb-3" />
                  <p className="text-sm text-[--text-muted]">Select an order to view live tracking.</p>
                </div>
              )}

              {/* Order detail */}
              {orderDetail && (
                <Card className="animate-fade-in">
                  <CardHeader>
                    <div className="flex flex-wrap items-center justify-between gap-3">
                      <div>
                        <p className="font-[family-name:var(--font-mono)] text-[11px] text-[--text-faint] tabular-nums">{orderDetail.order.id.slice(0,20)}…</p>
                        <div className="flex items-center gap-2 mt-1">
                          <StatusBadge status={orderDetail.order.status} />
                          {sseState === 'connected' && (
                            <span className="inline-flex items-center gap-1 text-[11px] text-[#16A34A]">
                              <span className="h-1.5 w-1.5 rounded-full bg-[#16A34A] animate-pulse-dot" /> Live SSE
                            </span>
                          )}
                        </div>
                      </div>
                      {user.role === 'CUSTOMER' && orderDetail.order.status === 'PLACED' && (
                        <Button variant="ghost" size="xs" className="text-[#DC2626]"
                          onClick={() => onPhase2StatusUpdate(orderDetail.order.id,'CANCELLED','Cancelled by customer')}>
                          Cancel order
                        </Button>
                      )}
                    </div>
                  </CardHeader>

                  {/* Progress */}
                  <div className="p-5 border-b border-[--border-soft] theme-transition">
                    {(() => {
                      const steps = (PHASE2_STEPS as readonly string[]).includes(orderDetail.order.status) || orderDetail.order.status === 'CANCELLED'
                        ? PHASE2_STEPS : ORDER_STEPS;
                      const idx = steps.indexOf(orderDetail.order.status as never);
                      return (
                        <div className="space-y-2">
                          <div className="flex gap-1">
                            {steps.map((step, i) => (
                              <div key={step} className="flex-1 space-y-1">
                                <div className={`h-1.5 rounded-full transition-all duration-500 ${idx >= i ? 'bg-[#E8472A]' : 'bg-[--border-soft]'}`} />
                                <p className={`text-[10px] text-center font-medium leading-tight ${idx >= i ? 'text-[--text-primary]' : 'text-[--text-faint]'}`}>
                                  {step.replace(/_/g,' ')}
                                </p>
                              </div>
                            ))}
                          </div>
                        </div>
                      );
                    })()}
                  </div>

                  {/* Payment */}
                  <div className="p-5 grid gap-4 sm:grid-cols-2 border-b border-[--border-soft] theme-transition">
                    <div>
                      <p className="text-xs font-semibold text-[--text-muted] mb-2">Payment</p>
                      {(() => {
                        const status   = selectedOrderPayment?.payment.status ?? orderDetail.payment?.status ?? 'UNPAID';
                        const ref      = selectedOrderPayment?.payment.provider_payment_id;
                        const isPaid   = status === 'SUCCESS' || status === 'SUCCEEDED';
                        const isFailed = status === 'FAILED';
                        return (
                          <div className="space-y-2">
                            <StatusBadge status={status} />
                            {ref && <p className="font-[family-name:var(--font-mono)] text-[11px] text-[--text-faint]">Ref: {ref}</p>}
                            <p className="font-[family-name:var(--font-mono)] text-sm font-semibold tabular-nums text-[--text-primary]">
                              {formatMoney(selectedOrderPayment?.orderTotalCents ?? orderDetail.order.totalCents, orderDetail.order.currency)}
                            </p>
                            {user.role === 'CUSTOMER' && !isPaid && orderDetail.order.status !== 'CANCELLED' && orderDetail.order.status !== 'DELIVERED' && (
                              <div className="flex flex-wrap gap-2">
                                <Button variant="success" size="xs" loading={paymentBusy} onClick={() => onPaymentAction(orderDetail.order.id,'SUCCESS')}>
                                  {isFailed ? 'Retry payment' : 'Pay now'}
                                </Button>
                                {!isFailed && (
                                  <Button variant="ghost" size="xs" loading={paymentBusy} onClick={() => onPaymentAction(orderDetail.order.id,'FAILED')}>
                                    Simulate failure
                                  </Button>
                                )}
                              </div>
                            )}
                          </div>
                        );
                      })()}
                    </div>
                    {selectedOrderPayment && selectedOrderPayment.transactions.length > 0 && (
                      <div>
                        <p className="text-xs font-semibold text-[--text-muted] mb-2">Transactions</p>
                        <div className="space-y-1.5">
                          {selectedOrderPayment.transactions.map(tx => (
                            <div key={tx.id} className="flex items-center justify-between gap-2 text-xs">
                              <div className="flex items-center gap-2">
                                <span className="font-[family-name:var(--font-mono)] text-[--text-primary]">{tx.event_type}</span>
                                <StatusBadge status={tx.status} />
                              </div>
                              <span className="font-[family-name:var(--font-mono)] tabular-nums text-[--text-muted]">{formatMoney(tx.amount_cents, tx.currency)}</span>
                            </div>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>

                  {/* History */}
                  <div className="p-5 space-y-2">
                    <p className="text-xs font-semibold text-[--text-muted]">Status history</p>
                    <div className="space-y-1">
                      {orderDetail.history.map(entry => (
                        <div key={entry.id} className="flex items-center justify-between gap-2 py-1.5 border-b border-[--border-soft] last:border-0 theme-transition">
                          <div className="flex items-center gap-2 flex-wrap">
                            <StatusBadge status={entry.toStatus} />
                            {entry.note && <span className="text-xs text-[--text-faint]">{entry.note}</span>}
                          </div>
                          <span className="font-[family-name:var(--font-mono)] text-[11px] tabular-nums text-[--text-faint] shrink-0">
                            {new Date(entry.createdAt).toLocaleTimeString()}
                          </span>
                        </div>
                      ))}
                    </div>
                  </div>
                </Card>
              )}

              {accessToken && <SupportChatPanel accessToken={accessToken} orderId={selectedOrderId} />}
            </div>
          </div>
        </section>
      )}

      {/* ── Payment history ── */}
      {user && paymentHistory.length > 0 && (
        <section className="border-t border-[--border-soft] pt-8 animate-fade-in theme-transition">
          <div className="flex items-center gap-2 mb-4">
            <Tag className="h-4 w-4 text-[#E8472A]" />
            <h2 className="font-[family-name:var(--font-display)] text-xl font-bold text-[--text-primary]">Payment History</h2>
          </div>
          <Card>
            <div className="overflow-x-auto">
              <table className="w-full text-left text-sm">
                <thead className="bg-[--bg-surface-2] border-b border-[--border-soft] theme-transition">
                  <tr>{['Order','Reference','Status','Amount'].map(h => (
                    <th key={h} className="px-5 py-3 text-[11px] font-semibold uppercase tracking-wide text-[--text-muted]">{h}</th>
                  ))}</tr>
                </thead>
                <tbody className="divide-y divide-[--border-soft]">
                  {paymentHistory.map(p => (
                    <tr key={p.id} className="hover:bg-[--bg-surface-2] transition-colors theme-transition">
                      <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs text-[--text-primary]">{p.order_id.slice(0,14)}…</td>
                      <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs text-[--text-muted]">{p.provider_payment_id ?? '—'}</td>
                      <td className="px-5 py-3.5"><StatusBadge status={p.status} /></td>
                      <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-sm font-semibold tabular-nums text-[--text-primary]">{formatMoney(p.amount_cents, p.currency)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        </section>
      )}
    </div>
  );
}
