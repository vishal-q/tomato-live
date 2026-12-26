import { FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import {
  Bike, Bot, ChefHat, LogOut, Send, Settings,
  ShieldCheck, Sparkles, User, X,
} from 'lucide-react';
import { api, formatMoney, setUnauthorizedHandler } from './api';
import type {
  AdminOverview, AssistantReply, DispatchMetricsResponse,
  DispatchOfferRecord, LiveRiderLocation, MenuItemRecord,
  OfferPreview, OfferRecord, OrderDetailResponse, OrderPaymentDetails,
  OrderSummary, Phase2OrderResponse, RestaurantDetail, RestaurantRecord,
  RiderRecord, RiderStatus, UserProfileRecord, UserRole, UserSummary,
} from './types';
import { CustomerDashboard }  from './views/CustomerDashboard';
import { RestaurantDashboard } from './views/RestaurantDashboard';
import { RiderDashboard }      from './views/RiderDashboard';
import { AdminDashboard }      from './views/AdminDashboard';
import { Toast }               from './components/ui/Toast';
import { Button }              from './components/ui/Button';
import { Spinner }             from './components/ui/Spinner';
import { ThemeToggle }         from './components/ui/ThemeToggle';
import { useTheme }            from './theme';

type Dashboard = 'customer' | 'restaurant' | 'rider' | 'admin';
interface CartEntry { item: MenuItemRecord; quantity: number; }

export default function App() {
  const { isDark } = useTheme();

  /* ── dashboard ─────────────────────────────────────────── */
  const [dashboard, setDashboard] = useState<Dashboard>('customer');

  /* ── auth ──────────────────────────────────────────────── */
  const [accessToken, setAccessToken] = useState<string | null>(null);
  const [user, setUser]               = useState<UserSummary | null>(null);
  const [authModalOpen, setAuthModalOpen] = useState(false);
  const [authMode, setAuthMode]       = useState<'login' | 'register'>('login');
  const [authEmail, setAuthEmail]     = useState('');
  const [authPassword, setAuthPassword] = useState('');
  const [authName, setAuthName]       = useState('');
  const [authRole, setAuthRole]       = useState<UserRole>('CUSTOMER');
  const [authError, setAuthError]     = useState<string | null>(null);
  const [authBusy, setAuthBusy]       = useState(false);

  /* ── catalog ───────────────────────────────────────────── */
  const [restaurants, setRestaurants]           = useState<RestaurantRecord[]>([]);
  const [selectedRestaurant, setSelectedRestaurant] = useState<RestaurantDetail | null>(null);
  const [offers, setOffers]                     = useState<OfferRecord[]>([]);
  const [catalogError, setCatalogError]         = useState<string | null>(null);
  const [catalogLoading, setCatalogLoading]     = useState(true);

  /* ── cart / checkout ───────────────────────────────────── */
  const [searchQuery, setSearchQuery]   = useState('');
  const [vegOnly, setVegOnly]           = useState(false);
  const [cart, setCart]                 = useState<Record<string, CartEntry>>({});
  const [deliveryAddress, setDeliveryAddress] = useState('');
  const [offerCode, setOfferCode]       = useState('');
  const [offerPreview, setOfferPreview] = useState<OfferPreview | null>(null);
  const [checkoutBusy, setCheckoutBusy] = useState(false);

  /* ── orders ────────────────────────────────────────────── */
  const [orders, setOrders]             = useState<OrderSummary[]>([]);
  const [selectedOrderId, setSelectedOrderId] = useState<string | null>(null);
  const [orderDetail, setOrderDetail]   = useState<OrderDetailResponse | null>(null);
  const [sseState, setSseState]         = useState<'idle'|'connected'|'reconnecting'>('idle');
  const [, setLiveLocation]             = useState<LiveRiderLocation | null>(null);
  const eventSourceRef                  = useRef<EventSource | null>(null);

  /* ── restaurant portal ─────────────────────────────────── */
  const [restaurantOrders, setRestaurantOrders] = useState<
    Array<{id:string;status:string;total_cents:number;currency:string;delivery_address:string;created_at:string}>
  >([]);
  const [merchantBusy, setMerchantBusy] = useState(false);

  /* ── rider ─────────────────────────────────────────────── */
  const [riderProfile, setRiderProfile] = useState<RiderRecord | null>(null);
  const [pendingOffers, setPendingOffers] = useState<DispatchOfferRecord[]>([]);
  const [riderBusy, setRiderBusy]       = useState(false);
  const [clockTick, setClockTick]       = useState(Date.now());

  /* ── admin ─────────────────────────────────────────────── */
  const [adminOverview, setAdminOverview]   = useState<AdminOverview | null>(null);
  const [dispatchMetrics, setDispatchMetrics] = useState<DispatchMetricsResponse | null>(null);
  const [adminUsers, setAdminUsers]         = useState<UserProfileRecord[]>([]);
  const [adminBusy, setAdminBusy]           = useState(false);

  /* ── profile ───────────────────────────────────────────── */
  const [profileOpen, setProfileOpen]       = useState(false);
  const [profileName, setProfileName]       = useState('');
  const [profilePhone, setProfilePhone]     = useState('');
  const [profileAddress, setProfileAddress] = useState('');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword]       = useState('');
  const [profileBusy, setProfileBusy]       = useState(false);

  /* ── phase-2 / payment ─────────────────────────────────── */
  const [phase2Orders, setPhase2Orders]         = useState<Phase2OrderResponse[]>([]);
  const [selectedOrderPayment, setSelectedOrderPayment] = useState<OrderPaymentDetails | null>(null);
  const [paymentHistory, setPaymentHistory]     = useState<
    Array<{id:string;order_id:string;provider_payment_id:string|null;amount_cents:number;currency:string;status:string;updated_at:string}>
  >([]);
  const [paymentBusy, setPaymentBusy]           = useState(false);

  /* ── AI assistant ──────────────────────────────────────── */
  const [assistantOpen, setAssistantOpen]       = useState(false);
  const [assistantInput, setAssistantInput]     = useState('');
  const [assistantBusy, setAssistantBusy]       = useState(false);
  const [assistantReplies, setAssistantReplies] = useState<
    Array<{role:'user'|'assistant';text:string;meta?:AssistantReply}>
  >([]);
  const assistantBottomRef = useRef<HTMLDivElement | null>(null);

  /* ── notice ────────────────────────────────────────────── */
  const [notice, setNotice] = useState<{kind:'ok'|'error';text:string}|null>(null);

  const showNotice = useCallback((kind: 'ok'|'error', text: string) => {
    setNotice({ kind, text });
    window.setTimeout(() => setNotice(p => p?.text === text ? null : p), 4500);
  }, []);

  /* clock tick for offer countdown */
  useEffect(() => {
    const id = window.setInterval(() => setClockTick(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, []);

  /* scroll assistant to bottom */
  useEffect(() => {
    assistantBottomRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [assistantReplies, assistantBusy]);

  /* ── Catalog ───────────────────────────────────────────── */
  const loadCatalog = useCallback(async () => {
    setCatalogLoading(true); setCatalogError(null);
    try {
      const [restList, offerList] = await Promise.all([api.listRestaurants(false), api.listOffers()]);
      setRestaurants(restList); setOffers(offerList);
      if (restList.length > 0 && !selectedRestaurant) {
        const detail = await api.getRestaurant(restList[0].id);
        setSelectedRestaurant(detail);
      }
    } catch (err) {
      setCatalogError(err instanceof Error ? err.message : 'Unable to reach backend.');
    } finally { setCatalogLoading(false); }
  }, [selectedRestaurant]);

  useEffect(() => { void loadCatalog(); }, [loadCatalog]);

  /* ── Orders ────────────────────────────────────────────── */
  const loadOrders = useCallback(async () => {
    if (!accessToken) { setOrders([]); return; }
    try {
      const list = await api.listOrders(accessToken);
      setOrders(list);
      if (list.length > 0 && !selectedOrderId) setSelectedOrderId(list[0].id);
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Failed to load orders'); }
  }, [accessToken, selectedOrderId, showNotice]);

  const loadPhase2Orders = useCallback(async () => {
    if (!accessToken) { setPhase2Orders([]); setPaymentHistory([]); return; }
    try {
      const [list, history] = await Promise.all([api.listPhase2Orders(accessToken), api.getPaymentHistory(accessToken)]);
      setPhase2Orders(list); setPaymentHistory(history);
    } catch { /* alongside v1 */ }
  }, [accessToken]);

  /* ── Rider ─────────────────────────────────────────────── */
  const loadRiderData = useCallback(async () => {
    if (!accessToken || (user?.role !== 'RIDER' && user?.role !== 'ADMIN')) return;
    try {
      const [profile, orderList] = await Promise.all([api.getRiderProfile(accessToken), api.listOrders(accessToken)]);
      setRiderProfile(profile); setOrders(orderList);
      if (profile.id) {
        const env = await api.getRiderOffersById(accessToken, profile.id);
        setPendingOffers(env.offers.map(o => ({ id:o.offer_id, orderId:o.order_id, riderId:o.rider_id, reservationId:null, distanceKm:o.distance_km, status:o.status, expiresAt:o.expires_at, createdAt:o.created_at })));
      } else {
        setPendingOffers(await api.getPendingOffers(accessToken));
      }
    } catch { /* empty state */ }
  }, [accessToken, user]);

  /* ── Restaurant portal ─────────────────────────────────── */
  const loadRestaurantPortal = useCallback(async () => {
    if (!accessToken || (user?.role !== 'RESTAURANT' && user?.role !== 'ADMIN')) return;
    try { setRestaurantOrders(await api.getRestaurantOrders(accessToken)); }
    catch (err) { showNotice('error', err instanceof Error ? err.message : 'Failed to load kitchen queue'); }
  }, [accessToken, user, showNotice]);

  /* ── Admin ─────────────────────────────────────────────── */
  const loadAdminOverview = useCallback(async () => {
    if (!accessToken || user?.role !== 'ADMIN') return;
    try {
      const [overview, usersList, metrics] = await Promise.all([
        api.getAdminOverview(accessToken),
        api.listAdminUsers(accessToken),
        api.getDispatchMetrics(accessToken).catch(() => null),
      ]);
      setAdminOverview(overview); setAdminUsers(usersList); setDispatchMetrics(metrics);
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Failed to load overview'); }
  }, [accessToken, user, showNotice]);

  /* ── Dashboard loader ──────────────────────────────────── */
  useEffect(() => {
    if (dashboard === 'customer')   { void loadOrders(); void loadPhase2Orders(); }
    if (dashboard === 'rider')      { void loadRiderData(); void loadPhase2Orders(); }
    if (dashboard === 'restaurant') { void loadRestaurantPortal(); void loadPhase2Orders(); }
    if (dashboard === 'admin')      { void loadAdminOverview(); }
  }, [dashboard, loadOrders, loadPhase2Orders, loadRiderData, loadRestaurantPortal, loadAdminOverview]);

  /* ── SSE stream ────────────────────────────────────────── */
  useEffect(() => {
    if (!accessToken || !selectedOrderId || dashboard !== 'customer') return;
    void api.getOrder(accessToken, selectedOrderId).then(setOrderDetail).catch(() => undefined);
    void api.getOrderPayment(accessToken, selectedOrderId).then(setSelectedOrderPayment).catch(() => setSelectedOrderPayment(null));
    eventSourceRef.current?.close();
    const es = api.openOrderStream(accessToken, selectedOrderId);
    eventSourceRef.current = es;
    es.addEventListener('connected',      () => setSseState('connected'));
    es.addEventListener('order.status',   () => { setSseState('connected'); void api.getOrder(accessToken, selectedOrderId).then(setOrderDetail).catch(() => undefined); void loadOrders(); });
    es.addEventListener('payment.status', () => { setSseState('connected'); void api.getOrderPayment(accessToken, selectedOrderId).then(setSelectedOrderPayment).catch(() => undefined); void api.getOrder(accessToken, selectedOrderId).then(setOrderDetail).catch(() => undefined); void loadPhase2Orders(); });
    es.addEventListener('dispatch.offer', () => { setSseState('connected'); if (user?.role === 'RIDER') void loadRiderData(); });
    es.addEventListener('rider.location', (event) => { try { setLiveLocation(JSON.parse((event as MessageEvent<string>).data) as LiveRiderLocation); } catch { /* ignore */ } });
    es.onerror = () => setSseState('reconnecting');
    return () => { es.close(); eventSourceRef.current = null; setSseState('idle'); };
  }, [accessToken, selectedOrderId, dashboard, user, loadOrders, loadRiderData, loadPhase2Orders]);

  /* ── Auth ──────────────────────────────────────────────── */
  const handleAuthSubmit = async (e: FormEvent) => {
    e.preventDefault(); setAuthError(null); setAuthBusy(true);
    try {
      const res = authMode === 'login'
        ? await api.login(authEmail.trim(), authPassword)
        : await api.register(authEmail.trim(), authPassword, authName.trim(), authRole);
      setAccessToken(res.accessToken); setUser(res.user);
      setAuthModalOpen(false); setAuthPassword('');
      if (res.user.role === 'RIDER')       setDashboard('rider');
      else if (res.user.role === 'RESTAURANT') setDashboard('restaurant');
      else if (res.user.role === 'ADMIN')   setDashboard('admin');
      else                                  setDashboard('customer');
      showNotice('ok', `Welcome, ${res.user.displayName} 👋`);
    } catch (err) { setAuthError(err instanceof Error ? err.message : 'Authentication failed'); }
    finally { setAuthBusy(false); }
  };

  const handleSignOut = useCallback(() => {
    eventSourceRef.current?.close();
    setAccessToken(null); setUser(null); setOrders([]); setOrderDetail(null);
    setSelectedOrderId(null); setRiderProfile(null); setPendingOffers([]);
    setRestaurantOrders([]); setAdminOverview(null); setDispatchMetrics(null);
    setAdminUsers([]); setPhase2Orders([]); setSelectedOrderPayment(null);
    setPaymentHistory([]); setProfileOpen(false); setSseState('idle'); setLiveLocation(null);
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => { handleSignOut(); showNotice('error', 'Session expired. Please sign in again.'); });
    return () => setUnauthorizedHandler(null);
  }, [handleSignOut, showNotice]);

  /* ── Profile ───────────────────────────────────────────── */
  const openProfileModal = async () => {
    if (!accessToken) return;
    setProfileOpen(true);
    try {
      const prof = await api.getProfile(accessToken);
      setProfileName(prof.displayName); setProfilePhone(prof.phone ?? ''); setProfileAddress(prof.defaultAddress ?? '');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Failed to load profile'); }
  };

  const handleProfileSave = async (e: FormEvent) => {
    e.preventDefault(); if (!accessToken) return; setProfileBusy(true);
    try {
      const updated = await api.updateProfile(accessToken, { displayName: profileName.trim(), phone: profilePhone.trim() || undefined, defaultAddress: profileAddress.trim() || undefined });
      setUser(p => p ? { ...p, displayName: updated.displayName } : p);
      if (updated.defaultAddress && !deliveryAddress) setDeliveryAddress(updated.defaultAddress);
      showNotice('ok', 'Profile updated');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Profile update failed'); }
    finally { setProfileBusy(false); }
  };

  const handleChangePassword = async (e: FormEvent) => {
    e.preventDefault(); if (!accessToken) return; setProfileBusy(true);
    try {
      await api.changePassword(accessToken, currentPassword, newPassword);
      setCurrentPassword(''); setNewPassword(''); showNotice('ok', 'Password changed');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Password change failed'); }
    finally { setProfileBusy(false); }
  };

  /* ── Catalog/cart actions ──────────────────────────────── */
  const handleSelectRestaurant = async (id: string) => {
    try { const detail = await api.getRestaurant(id); setSelectedRestaurant(detail); setCart({}); setOfferPreview(null); }
    catch (err) { showNotice('error', err instanceof Error ? err.message : 'Unable to load menu'); }
  };

  const adjustCart = (item: MenuItemRecord, delta: number) => {
    setCart(prev => {
      const qty = (prev[item.id]?.quantity ?? 0) + delta;
      if (qty <= 0) { const c = { ...prev }; delete c[item.id]; return c; }
      return { ...prev, [item.id]: { item, quantity: qty } };
    });
    setOfferPreview(null);
  };

  const handlePreviewOffer = async () => {
    const subtotalCents = Object.values(cart).reduce((s,e) => s + e.item.priceCents * e.quantity, 0);
    if (!offerCode.trim() || subtotalCents <= 0) return;
    try { const p = await api.previewOffer(offerCode.trim(), subtotalCents); setOfferPreview(p); if (!p.applicable) showNotice('error', `Offer ${p.code} does not apply.`); }
    catch (err) { setOfferPreview(null); showNotice('error', err instanceof Error ? err.message : 'Offer validation failed'); }
  };

  const handlePlaceOrder = async (e: FormEvent) => {
    e.preventDefault();
    if (!accessToken || !user) { setAuthModalOpen(true); return; }
    if (!selectedRestaurant) return;
    const cartEntries = Object.values(cart);
    if (cartEntries.length === 0) return;
    if (!deliveryAddress.trim()) { showNotice('error', 'Enter a delivery address.'); return; }
    setCheckoutBusy(true);
    try {
      if (offerPreview?.applicable) {
        const created = await api.createOrder(accessToken, { restaurantId: selectedRestaurant.restaurant.id, deliveryAddress: deliveryAddress.trim(), offerCode: offerPreview.code, items: cartEntries.map(e => ({ menuItemId: e.item.id, quantity: e.quantity })) }, crypto.randomUUID());
        setSelectedOrderId(created.orderId); showNotice('ok', `Order placed (${formatMoney(created.totalCents)}).`);
      } else {
        const created = await api.createPhase2Order(accessToken, { restaurantId: selectedRestaurant.restaurant.id, deliveryAddress: deliveryAddress.trim(), items: cartEntries.map(e => ({ menuItemId: e.item.id, quantity: e.quantity })) }, crypto.randomUUID());
        setSelectedOrderId(created.id); showNotice('ok', `Order ${created.id.slice(0,12)} placed (${formatMoney(created.total)}).`);
      }
      setCart({}); setOfferPreview(null); setOfferCode('');
      await Promise.all([loadOrders(), loadPhase2Orders()]);
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Checkout failed'); }
    finally { setCheckoutBusy(false); }
  };

  /* ── Payment ───────────────────────────────────────────── */
  const handlePaymentAction = async (orderId: string, outcome: 'SUCCESS'|'FAILED') => {
    if (!accessToken) return; setPaymentBusy(true);
    try {
      await api.initiatePayment(accessToken, orderId);
      const res = await api.simulateMockPayment(accessToken, orderId, outcome);
      const [payDetail, ordDetail] = await Promise.all([api.getOrderPayment(accessToken, orderId), api.getOrder(accessToken, orderId).catch(() => null)]);
      setSelectedOrderPayment(payDetail); if (ordDetail) setOrderDetail(ordDetail);
      await Promise.all([loadPhase2Orders(), loadOrders()]);
      res.paymentStatus === 'SUCCESS' ? showNotice('ok', `Payment confirmed (${res.providerReference}).`) : showNotice('error', 'Payment failed via signed webhook.');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Payment processing failed'); }
    finally { setPaymentBusy(false); }
  };

  /* ── Phase-2 status ────────────────────────────────────── */
  const handlePhase2StatusUpdate = async (orderId: string, status: string, note?: string) => {
    if (!accessToken) return; setMerchantBusy(true); setRiderBusy(true);
    try {
      await api.updatePhase2OrderStatus(accessToken, orderId, status, note);
      await Promise.all([loadPhase2Orders(), loadOrders(), loadRestaurantPortal()]);
      if (selectedOrderId === orderId) { const r = await api.getOrder(accessToken, orderId).catch(() => null); if (r) setOrderDetail(r); }
      showNotice('ok', `Order updated to ${status}`);
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Status update rejected'); }
    finally { setMerchantBusy(false); setRiderBusy(false); }
  };

  /* ── Merchant kitchen ──────────────────────────────────── */
  const handleMerchantAction = async (orderId: string, action: 'preparing'|'ready') => {
    if (!accessToken) return; setMerchantBusy(true);
    try {
      if (action === 'preparing') await api.markOrderPreparing(accessToken, orderId);
      else await api.markOrderReady(accessToken, orderId);
      await loadRestaurantPortal();
      showNotice('ok', action === 'preparing' ? 'Order → PREPARING' : 'Order → READY_FOR_PICKUP');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Update failed'); }
    finally { setMerchantBusy(false); }
  };

  /* ── Rider ─────────────────────────────────────────────── */
  const handleRiderToggle = async (next: RiderStatus) => {
    if (!accessToken) return; setRiderBusy(true);
    try {
      const id = riderProfile?.id ?? user?.riderId;
      const updated = id ? await api.setRiderAvailabilityById(accessToken, id, next) : await api.updateRiderStatus(accessToken, next);
      setRiderProfile(updated); showNotice('ok', `Rider → ${updated.status}`);
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Failed to update status'); }
    finally { setRiderBusy(false); }
  };

  const handleOfferDecision = async (offerId: string, decision: 'accept'|'reject') => {
    if (!accessToken) return; setRiderBusy(true);
    try {
      const id = riderProfile?.id ?? user?.riderId;
      if (decision === 'accept') {
        id ? await api.acceptRiderOfferById(accessToken, id, offerId) : await api.acceptDispatchOffer(accessToken, offerId);
        showNotice('ok', 'Offer accepted — order assigned');
      } else {
        id ? await api.rejectRiderOfferById(accessToken, id, offerId) : await api.rejectDispatchOffer(accessToken, offerId);
        showNotice('ok', 'Offer rejected — capacity released');
      }
      await loadRiderData();
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Offer action failed'); await loadRiderData(); }
    finally { setRiderBusy(false); }
  };

  const handleRiderOrderAction = async (orderId: string, action: 'pickup'|'deliver') => {
    if (!accessToken) return; setRiderBusy(true);
    try {
      action === 'pickup' ? await api.pickupOrder(accessToken, orderId) : await api.deliverOrder(accessToken, orderId);
      await loadRiderData(); showNotice('ok', action === 'pickup' ? 'Order picked up' : 'Order delivered');
    } catch (err) { showNotice('error', err instanceof Error ? err.message : 'Transition failed'); }
    finally { setRiderBusy(false); }
  };

  /* ── Admin ─────────────────────────────────────────────── */
  const handleSeedEval = async () => {
    if (!accessToken) return; setAdminBusy(true);
    try { await api.seedEvalCatalog(accessToken); await loadCatalog(); await loadAdminOverview(); showNotice('ok', 'Catalog seeded into Turso'); }
    catch (err) { showNotice('error', err instanceof Error ? err.message : 'Seed failed'); }
    finally { setAdminBusy(false); }
  };

  /* ── AI assistant ──────────────────────────────────────── */
  const handleAssistantSubmit = async (e: FormEvent) => {
    e.preventDefault();
    const prompt = assistantInput.trim(); if (!prompt) return;
    if (!accessToken) { setAuthModalOpen(true); return; }
    setAssistantReplies(p => [...p, { role: 'user', text: prompt }]);
    setAssistantInput(''); setAssistantBusy(true);
    try {
      const reply = await api.chatAssistant(accessToken, prompt);
      setAssistantReplies(p => [...p, { role: 'assistant', text: reply.reply, meta: reply }]);
    } catch (err) {
      setAssistantReplies(p => [...p, { role: 'assistant', text: err instanceof Error ? err.message : 'Request failed.' }]);
    } finally { setAssistantBusy(false); }
  };

  /* ── Shared input class ────────────────────────────────── */
  const inputCls = 'w-full rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] px-3 py-2.5 text-sm text-[--text-primary] placeholder:text-[--text-faint] outline-none focus:border-[--text-primary] transition-colors theme-transition';

  /* ── Nav items ─────────────────────────────────────────── */
  const navItems = [
    { key: 'customer'   as Dashboard, label: 'Order',    icon: <span className="text-base leading-none">🍅</span> },
    { key: 'restaurant' as Dashboard, label: 'Kitchen',  icon: <ChefHat   className="h-4 w-4" /> },
    { key: 'rider'      as Dashboard, label: 'Dispatch', icon: <Bike      className="h-4 w-4" /> },
    { key: 'admin'      as Dashboard, label: 'Admin',    icon: <ShieldCheck className="h-4 w-4" /> },
  ];

  /* =========================================================
     RENDER
     ========================================================= */
  return (
    <div className="min-h-screen flex flex-col bg-[--bg-canvas] theme-transition">

      {/* ── Top navigation ── */}
      <header className="sticky top-0 z-30 border-b border-[--border-soft] theme-transition"
        style={{ background: 'var(--nav-bg)', backdropFilter: 'blur(16px)', WebkitBackdropFilter: 'blur(16px)' }}
      >
        <div className="mx-auto flex h-16 max-w-7xl items-center justify-between gap-4 px-5">

          {/* Logo */}
          <button onClick={() => setDashboard('customer')}
            className="flex items-center gap-2 shrink-0 cursor-pointer group">
            <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#E8472A] shadow-sm group-hover:bg-[#C73A1F] transition-colors">
              <span className="text-sm select-none">🍅</span>
            </div>
            <span className="font-[family-name:var(--font-display)] text-lg font-bold text-[--text-primary] tracking-tight theme-transition hidden sm:block">
              Tomato Live
            </span>
          </button>

          {/* Nav tabs */}
          <nav className="flex items-center gap-1">
            {navItems.map(({ key, label, icon }) => {
              const isActive = dashboard === key;
              return (
                <button key={key} onClick={() => setDashboard(key)}
                  className={[
                    'flex items-center gap-1.5 px-3 py-2 rounded-[8px] text-sm font-medium transition-all cursor-pointer whitespace-nowrap theme-transition',
                    isActive
                      ? 'bg-[--bg-surface] text-[--text-primary] shadow-sm border border-[--border-soft]'
                      : 'text-[--text-muted] hover:text-[--text-primary] hover:bg-[--bg-surface]/60',
                  ].join(' ')}
                >
                  <span className={isActive ? 'text-[#E8472A]' : ''}>{icon}</span>
                  <span className="hidden sm:inline">{label}</span>
                </button>
              );
            })}
          </nav>

          {/* Right: theme + assistant + user */}
          <div className="flex items-center gap-2 shrink-0">
            <ThemeToggle />

            <Button variant="primary" size="sm" onClick={() => setAssistantOpen(true)}
              iconLeft={<Sparkles className="h-3.5 w-3.5" />} className="hidden sm:inline-flex shadow-sm shadow-[#E8472A]/20">
              Assistant
            </Button>
            <button onClick={() => setAssistantOpen(true)}
              className="flex sm:hidden h-9 w-9 items-center justify-center rounded-[8px] bg-[#E8472A] text-white cursor-pointer"
              aria-label="Open assistant">
              <Sparkles className="h-4 w-4" />
            </button>

            {user ? (
              <button onClick={() => void openProfileModal()}
                className="flex items-center gap-2 rounded-[8px] border border-[--border-medium] bg-[--bg-surface] px-3 py-1.5 text-xs font-semibold text-[--text-primary] hover:border-[--border-strong] transition-colors cursor-pointer theme-transition">
                <div className="flex h-5 w-5 items-center justify-center rounded-full bg-[--text-primary] text-[--bg-canvas] text-[9px] font-bold uppercase">
                  {user.displayName.charAt(0)}
                </div>
                <span className="hidden sm:inline max-w-[90px] truncate">{user.displayName}</span>
              </button>
            ) : (
              <Button variant="outline" size="sm" onClick={() => setAuthModalOpen(true)}>Sign in</Button>
            )}
          </div>
        </div>

        {/* Mobile bottom nav */}
        <div className="sm:hidden fixed bottom-0 left-0 right-0 z-40 border-t border-[--border-soft] bg-[--bg-surface] theme-transition">
          <div className="flex">
            {navItems.map(({ key, label, icon }) => {
              const isActive = dashboard === key;
              return (
                <button key={key} onClick={() => setDashboard(key)}
                  className={[
                    'flex-1 flex flex-col items-center justify-center gap-0.5 py-3 text-[10px] font-semibold transition-colors cursor-pointer theme-transition',
                    isActive ? 'text-[#E8472A]' : 'text-[--text-muted]',
                  ].join(' ')}
                >
                  <span className={isActive ? 'scale-110 transition-transform' : ''}>{icon}</span>
                  {label}
                </button>
              );
            })}
          </div>
        </div>
      </header>

      {/* ── Toast ── */}
      {notice && (
        <div className="fixed bottom-20 sm:bottom-5 right-5 z-50 max-w-sm w-full px-4 sm:px-0">
          <Toast kind={notice.kind} text={notice.text} onDismiss={() => setNotice(null)} />
        </div>
      )}

      {/* ── Main ── */}
      <main className="mx-auto w-full max-w-7xl flex-1 px-5 py-8 pb-20 sm:pb-8">
        {dashboard === 'customer' && (
          <CustomerDashboard
            user={user} accessToken={accessToken}
            restaurants={restaurants} selectedRestaurant={selectedRestaurant}
            offers={offers} catalogLoading={catalogLoading} catalogError={catalogError}
            cart={cart} deliveryAddress={deliveryAddress}
            offerCode={offerCode} offerPreview={offerPreview} checkoutBusy={checkoutBusy}
            orders={orders} selectedOrderId={selectedOrderId}
            orderDetail={orderDetail} selectedOrderPayment={selectedOrderPayment}
            paymentHistory={paymentHistory} paymentBusy={paymentBusy}
            phase2Orders={phase2Orders} sseState={sseState}
            searchQuery={searchQuery} vegOnly={vegOnly}
            onSelectRestaurant={id => void handleSelectRestaurant(id)}
            onAdjustCart={adjustCart}
            onSetDeliveryAddress={setDeliveryAddress}
            onSetOfferCode={setOfferCode}
            onPreviewOffer={() => void handlePreviewOffer()}
            onPlaceOrder={e => void handlePlaceOrder(e)}
            onSelectOrderId={setSelectedOrderId}
            onPaymentAction={(id, o) => void handlePaymentAction(id, o)}
            onPhase2StatusUpdate={(id, s, n) => void handlePhase2StatusUpdate(id, s, n)}
            onLoadCatalog={() => void loadCatalog()}
            onOpenAuth={() => setAuthModalOpen(true)}
            onSearchQuery={setSearchQuery}
            onVegOnly={setVegOnly}
            onStatusUpdated={() => void loadOrders()}
            onNotice={showNotice}
          />
        )}
        {dashboard === 'restaurant' && (
          <RestaurantDashboard
            user={user} restaurantOrders={restaurantOrders} merchantBusy={merchantBusy}
            onMerchantAction={(id, a) => void handleMerchantAction(id, a)}
            onPhase2StatusUpdate={(id, s, n) => void handlePhase2StatusUpdate(id, s, n)}
            onLoad={() => void loadRestaurantPortal()}
          />
        )}
        {dashboard === 'rider' && (
          <RiderDashboard
            user={user} accessToken={accessToken} riderProfile={riderProfile}
            pendingOffers={pendingOffers} orders={orders} phase2Orders={phase2Orders}
            riderBusy={riderBusy} clockTick={clockTick}
            onRiderToggle={next => void handleRiderToggle(next)}
            onOfferDecision={(id, d) => void handleOfferDecision(id, d)}
            onRiderOrderAction={(id, a) => void handleRiderOrderAction(id, a)}
            onPhase2StatusUpdate={(id, s, n) => void handlePhase2StatusUpdate(id, s, n)}
            onLoad={() => void loadRiderData()}
            onNotice={showNotice}
          />
        )}
        {dashboard === 'admin' && (
          <AdminDashboard
            user={user} accessToken={accessToken}
            adminOverview={adminOverview} dispatchMetrics={dispatchMetrics}
            adminUsers={adminUsers} adminBusy={adminBusy}
            onSeedEval={() => void handleSeedEval()}
            onLoad={() => void loadAdminOverview()}
            onNotice={showNotice}
          />
        )}
      </main>

      {/* ── Footer ── */}
      <footer className="hidden sm:block border-t border-[--border-soft] bg-[--bg-surface] py-5 theme-transition">
        <div className="mx-auto max-w-7xl px-5 flex flex-wrap items-center justify-between gap-4 text-xs text-[--text-faint]">
          <div className="flex items-center gap-2">
            <span className="font-[family-name:var(--font-display)] font-semibold text-[--text-secondary] text-sm">Tomato Live</span>
            <span>·</span><span>Java 21 + Spring Boot 3</span>
            <span>·</span><span>Turso libSQL</span>
            <span>·</span><span>Redis GEO</span>
            <span>·</span><span>RabbitMQ</span>
            <span>·</span><span>SSE</span>
          </div>
          <div className="flex items-center gap-2">
            <span className={`h-2 w-2 rounded-full ${isDark ? 'bg-[#7C3AED]' : 'bg-[#D97706]'} animate-pulse-dot`} />
            <span>{isDark ? 'Dark mode' : 'Light mode'}</span>
          </div>
        </div>
      </footer>

      {/* ── Auth modal ── */}
      {authModalOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[--bg-overlay] p-4 backdrop-blur-sm animate-fade-in-fast theme-transition">
          <div className="w-full max-w-md rounded-[20px] border border-[--border-soft] bg-[--bg-surface] shadow-2xl animate-scale-in theme-transition">
            <div className="flex items-center justify-between border-b border-[--border-soft] px-6 py-5 theme-transition">
              <div>
                <div className="flex items-center gap-2 mb-1">
                  <div className="flex h-7 w-7 items-center justify-center rounded-[8px] bg-[#E8472A]"><span className="text-sm">🍅</span></div>
                  <span className="font-[family-name:var(--font-display)] font-bold text-[--text-primary] theme-transition">Tomato Live</span>
                </div>
                <h2 className="text-lg font-semibold text-[--text-primary] mt-2 theme-transition">
                  {authMode === 'login' ? 'Welcome back' : 'Create account'}
                </h2>
                <p className="text-xs text-[--text-muted] mt-0.5">
                  {authMode === 'login' ? 'Sign in to track orders in real time' : 'Join as customer, restaurant, or rider'}
                </p>
              </div>
              <button aria-label="Close" onClick={() => setAuthModalOpen(false)}
                className="flex h-8 w-8 items-center justify-center rounded-full hover:bg-[--bg-surface-2] transition-colors cursor-pointer theme-transition">
                <X className="h-4 w-4 text-[--text-muted]" />
              </button>
            </div>

            <form onSubmit={e => void handleAuthSubmit(e)} className="p-6 space-y-4">
              {authMode === 'register' && (
                <>
                  <div>
                    <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Display name</label>
                    <div className="relative">
                      <User className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 h-4 w-4 text-[--text-faint]" />
                      <input required value={authName} onChange={e => setAuthName(e.target.value)} placeholder="Your name" className={inputCls + ' pl-9'} />
                    </div>
                  </div>
                  <div>
                    <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Account type</label>
                    <div className="grid grid-cols-3 gap-2">
                      {(['CUSTOMER','RESTAURANT','RIDER'] as UserRole[]).map(role => (
                        <button key={role} type="button" onClick={() => setAuthRole(role)}
                          className={[
                            'rounded-[9px] border py-2.5 text-xs font-semibold transition-all cursor-pointer theme-transition',
                            authRole === role
                              ? 'border-[#E8472A] bg-[#E8472A] text-white'
                              : 'border-[--border-medium] text-[--text-muted] hover:border-[--border-strong] bg-[--bg-surface]',
                          ].join(' ')}
                        >
                          {role === 'CUSTOMER' ? '🛒 Customer' : role === 'RESTAURANT' ? '🍳 Kitchen' : '🏍️ Rider'}
                        </button>
                      ))}
                    </div>
                  </div>
                </>
              )}
              <div>
                <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Email address</label>
                <input required type="email" value={authEmail} onChange={e => setAuthEmail(e.target.value)} placeholder="you@example.com" className={inputCls} />
              </div>
              <div>
                <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">Password</label>
                <input required type="password" minLength={8} value={authPassword} onChange={e => setAuthPassword(e.target.value)} placeholder="Minimum 8 characters" className={inputCls} />
              </div>
              {authError && (
                <div className="rounded-[8px] border border-[#FECACA] bg-[#FEE2E2] px-3 py-2.5 text-xs text-[#991B1B]">{authError}</div>
              )}
              <Button type="submit" variant="primary" size="lg" fullWidth loading={authBusy} className="shadow-md shadow-[#E8472A]/20">
                {authMode === 'login' ? 'Sign in' : 'Create account'}
              </Button>
            </form>

            <div className="border-t border-[--border-soft] px-6 py-4 theme-transition">
              <button onClick={() => { setAuthMode(m => m === 'login' ? 'register' : 'login'); setAuthError(null); }}
                className="text-xs text-[--text-muted] hover:text-[--text-primary] transition-colors cursor-pointer">
                {authMode === 'login' ? "Don't have an account? Register →" : 'Already registered? Sign in →'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* ── AI Assistant drawer ── */}
      {assistantOpen && (
        <div className="fixed inset-0 z-50 flex justify-end animate-fade-in-fast">
          <div className="absolute inset-0 bg-[--bg-overlay] backdrop-blur-sm theme-transition" onClick={() => setAssistantOpen(false)} />
          <div className="relative flex h-full w-full max-w-md flex-col border-l border-[--border-soft] bg-[--bg-surface] shadow-2xl animate-slide-in-right theme-transition">
            {/* Header */}
            <div className="flex items-center justify-between border-b border-[--border-soft] px-5 py-4 bg-gradient-to-r from-[#17161A] to-[#1F1D24] theme-transition">
              <div className="flex items-center gap-3">
                <div className="flex h-9 w-9 items-center justify-center rounded-[10px] bg-[#E8472A]">
                  <Sparkles className="h-4 w-4 text-white" />
                </div>
                <div>
                  <h2 className="text-sm font-semibold text-white">Ordering Assistant</h2>
                  <p className="text-[11px] text-white/50">Powered by Spring Boot tool calls</p>
                </div>
              </div>
              <button aria-label="Close" onClick={() => setAssistantOpen(false)}
                className="flex h-8 w-8 items-center justify-center rounded-full hover:bg-white/10 transition-colors cursor-pointer">
                <X className="h-4 w-4 text-white/70" />
              </button>
            </div>

            {/* Messages */}
            <div className="flex-1 overflow-y-auto p-5 space-y-4 bg-[--bg-surface] theme-transition">
              {assistantReplies.length === 0 && (
                <div className="space-y-3 py-4 animate-fade-in">
                  <p className="text-sm text-[--text-muted]">Try asking:</p>
                  {['Show vegetarian dishes under $20','List active offers','Check my recent orders','What restaurants are open?'].map(q => (
                    <button key={q} type="button" disabled={!accessToken}
                      onClick={() => setAssistantInput(q)}
                      className="block w-full text-left rounded-[10px] border border-[--border-medium] bg-[--bg-surface-2] px-4 py-2.5 text-xs font-medium text-[--text-secondary] hover:border-[--border-strong] hover:bg-[--bg-surface] transition-colors disabled:opacity-40 cursor-pointer theme-transition">
                      {q}
                    </button>
                  ))}
                  {!accessToken && <p className="text-xs text-[--text-faint] text-center pt-2">Sign in to use the assistant</p>}
                </div>
              )}
              {assistantReplies.map((msg, i) => (
                <div key={i} className={`flex gap-3 animate-fade-in ${msg.role === 'user' ? 'flex-row-reverse' : ''}`}>
                  <div className={`shrink-0 flex h-7 w-7 items-center justify-center rounded-full text-white text-xs ${msg.role === 'user' ? 'bg-[--text-primary]' : 'bg-[#E8472A]'}`}>
                    {msg.role === 'user' ? <User style={{ height:14, width:14 }} /> : <Bot style={{ height:14, width:14 }} />}
                  </div>
                  <div className={`max-w-[80%] rounded-[12px] px-4 py-3 text-sm theme-transition ${msg.role === 'user' ? 'bg-[--text-primary] text-[--bg-canvas] rounded-tr-[4px]' : 'bg-[--bg-surface-2] border border-[--border-soft] text-[--text-primary] rounded-tl-[4px]'}`}>
                    <p className="whitespace-pre-wrap leading-relaxed">{msg.text}</p>
                    {msg.meta && msg.meta.toolCalls.length > 0 && (
                      <p className="mt-2 text-[10px] text-[--text-faint] border-t border-[--border-soft] pt-1.5">
                        {msg.meta.toolCalls.length} tool call{msg.meta.toolCalls.length !== 1 && 's'} · {msg.meta.provider}
                      </p>
                    )}
                  </div>
                </div>
              ))}
              {assistantBusy && (
                <div className="flex gap-3 animate-fade-in">
                  <div className="flex h-7 w-7 items-center justify-center rounded-full bg-[#E8472A]"><Bot style={{ height:14, width:14 }} className="text-white" /></div>
                  <div className="flex items-center gap-2 rounded-[12px] rounded-tl-[4px] border border-[--border-soft] bg-[--bg-surface-2] px-4 py-3 theme-transition">
                    <Spinner size="xs" /><span className="text-xs text-[--text-muted]">Thinking…</span>
                  </div>
                </div>
              )}
              <div ref={assistantBottomRef} />
            </div>

            {/* Input */}
            <form onSubmit={e => void handleAssistantSubmit(e)}
              className="flex gap-2 border-t border-[--border-soft] p-4 bg-[--bg-surface] theme-transition">
              <input value={assistantInput} onChange={e => setAssistantInput(e.target.value)}
                placeholder={accessToken ? 'Ask about menus, offers, or orders…' : 'Sign in to chat'}
                disabled={!accessToken}
                className="flex-1 rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] px-4 py-2.5 text-sm text-[--text-primary] placeholder:text-[--text-faint] outline-none focus:border-[--text-primary] focus:bg-[--bg-surface] transition-colors disabled:opacity-50 theme-transition"
              />
              <Button type="submit" variant="primary" size="md"
                disabled={assistantBusy || !assistantInput.trim() || !accessToken}
                loading={assistantBusy} aria-label="Send"
                iconLeft={!assistantBusy ? <Send className="h-3.5 w-3.5" /> : undefined}
              />
            </form>
          </div>
        </div>
      )}

      {/* ── Profile modal ── */}
      {profileOpen && user && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[--bg-overlay] p-4 backdrop-blur-sm animate-fade-in-fast theme-transition">
          <div className="w-full max-w-md rounded-[20px] border border-[--border-soft] bg-[--bg-surface] shadow-2xl animate-scale-in max-h-[90vh] overflow-y-auto theme-transition">
            <div className="flex items-center justify-between border-b border-[--border-soft] px-6 py-5 theme-transition">
              <div className="flex items-center gap-3">
                <div className="flex h-10 w-10 items-center justify-center rounded-full bg-[--text-primary] text-[--bg-canvas] text-sm font-bold uppercase theme-transition">
                  {user.displayName.charAt(0)}
                </div>
                <div>
                  <h2 className="font-semibold text-[--text-primary] theme-transition">{user.displayName}</h2>
                  <p className="text-xs text-[--text-muted]">{user.email} · {user.role}</p>
                </div>
              </div>
              <div className="flex items-center gap-2">
                <button onClick={handleSignOut}
                  className="flex items-center gap-1.5 text-xs text-[#DC2626] hover:text-[#B91C1C] font-medium cursor-pointer transition-colors">
                  <LogOut className="h-3.5 w-3.5" /> Sign out
                </button>
                <button aria-label="Close" onClick={() => setProfileOpen(false)}
                  className="flex h-8 w-8 items-center justify-center rounded-full hover:bg-[--bg-surface-2] transition-colors cursor-pointer theme-transition">
                  <X className="h-4 w-4 text-[--text-muted]" />
                </button>
              </div>
            </div>

            <div className="p-6 space-y-6">
              <form onSubmit={e => void handleProfileSave(e)} className="space-y-4">
                <div className="flex items-center gap-2 text-sm font-semibold text-[--text-primary] theme-transition">
                  <Settings className="h-4 w-4 text-[--text-muted]" /> Profile Settings
                </div>
                {[
                  { label:'Display name', value:profileName, set:setProfileName, placeholder:'Your name', required:true },
                  { label:'Phone (optional)', value:profilePhone, set:setProfilePhone, placeholder:'+1 (555) 000-0000', required:false },
                  { label:'Default delivery address (optional)', value:profileAddress, set:setProfileAddress, placeholder:'123 Main St', required:false },
                ].map(({ label, value, set, placeholder, required }) => (
                  <div key={label}>
                    <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">{label}</label>
                    <input required={required} value={value} onChange={e => set(e.target.value)} placeholder={placeholder} className={inputCls} />
                  </div>
                ))}
                <Button type="submit" variant="secondary" size="md" fullWidth loading={profileBusy}>Save profile</Button>
              </form>

              <form onSubmit={e => void handleChangePassword(e)} className="space-y-4 border-t border-[--border-soft] pt-5 theme-transition">
                <div className="text-sm font-semibold text-[--text-primary] theme-transition">Change Password</div>
                {[
                  { label:'Current password', value:currentPassword, set:setCurrentPassword, placeholder:'••••••••', minLength:undefined },
                  { label:'New password',      value:newPassword,     set:setNewPassword,     placeholder:'Minimum 8 characters', minLength:8 },
                ].map(({ label, value, set, placeholder, minLength }) => (
                  <div key={label}>
                    <label className="block text-xs font-semibold text-[--text-secondary] mb-1.5">{label}</label>
                    <input required type="password" minLength={minLength} value={value} onChange={e => set(e.target.value)} placeholder={placeholder} className={inputCls} />
                  </div>
                ))}
                <Button type="submit" variant="primary" size="md" fullWidth loading={profileBusy}>Update password</Button>
              </form>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
