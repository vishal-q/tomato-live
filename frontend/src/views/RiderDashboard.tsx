import { Bike, CheckCircle2, Clock, MapPin, Package, RefreshCw, Truck } from 'lucide-react';
import type { DispatchOfferRecord, OrderSummary, Phase2OrderResponse, RiderRecord, RiderStatus, UserSummary } from '../types';
import { RiderLocationPanel } from '../components/RiderLocationPanel';
import { Button } from '../components/ui/Button';
import { Card, CardHeader, StatCard } from '../components/ui/Card';
import { Badge, StatusBadge } from '../components/ui/Badge';
import { EmptyState } from '../components/ui/EmptyState';

interface Props {
  user: UserSummary | null; accessToken: string | null;
  riderProfile: RiderRecord | null; pendingOffers: DispatchOfferRecord[];
  orders: OrderSummary[]; phase2Orders: Phase2OrderResponse[];
  riderBusy: boolean; clockTick: number;
  onRiderToggle:(next:RiderStatus)=>void;
  onOfferDecision:(offerId:string, decision:'accept'|'reject')=>void;
  onRiderOrderAction:(orderId:string, action:'pickup'|'deliver')=>void;
  onPhase2StatusUpdate:(orderId:string, status:string, note?:string)=>void;
  onLoad:()=>void; onNotice:(kind:'ok'|'error',text:string)=>void;
}

export function RiderDashboard({ user, accessToken, riderProfile, pendingOffers, orders, phase2Orders, riderBusy, clockTick, onRiderToggle, onOfferDecision, onRiderOrderAction, onPhase2StatusUpdate, onLoad, onNotice }: Props) {
  if (!user || (user.role !== 'RIDER' && user.role !== 'ADMIN')) {
    return <EmptyState icon={<Bike className="h-6 w-6"/>} title="Rider access required" description="Sign in with a RIDER account to accept dispatch offers, publish GPS pings, and complete deliveries." />;
  }

  const activeDeliveryCount =
    orders.filter(o => o.status === 'ASSIGNED' || o.status === 'PICKED_UP').length +
    phase2Orders.filter(o => o.assignedRiderId === (riderProfile?.id ?? user.riderId) && (o.status === 'READY' || o.status === 'PICKED_UP')).length;

  const assignedOrders = orders.filter(o => o.status === 'ASSIGNED' || o.status === 'PICKED_UP');
  const readyPhase2    = phase2Orders.filter(o => o.status === 'READY' || o.status === 'PICKED_UP');

  return (
    <div className="space-y-8 animate-fade-in">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 rounded-full bg-[#16A34A]/10 px-3 py-1 text-xs font-medium text-[#16A34A] mb-2">
            <Bike className="h-3.5 w-3.5"/> Rider Dashboard
          </div>
          <h1 className="font-[family-name:var(--font-display)] text-3xl font-bold text-[--text-primary]">Dispatch Centre</h1>
          <p className="mt-1 text-sm text-[--text-muted]">Accept 30-second offers, publish GPS to Redis GEO, and complete deliveries.</p>
        </div>
        <Button variant="outline" size="sm" onClick={onLoad} iconLeft={<RefreshCw className="h-3.5 w-3.5"/>}>Refresh</Button>
      </div>

      <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 stagger">
        <StatCard label="Rider status" value={riderProfile?.status ?? '—'}
          sub={`${riderProfile?.activeOrders ?? 0}/${riderProfile?.maxCapacity ?? 0} slots`}
          accent={riderProfile?.status === 'AVAILABLE' ? 'herb' : riderProfile?.status === 'BUSY' ? 'amber' : 'default'}
          icon={<Bike className="h-4 w-4"/>} />
        <StatCard label="Active deliveries" value={activeDeliveryCount} sub="in progress" accent="tomato" icon={<Truck className="h-4 w-4"/>} />
        <StatCard label="Pending offers"    value={pendingOffers.length} sub="30s to decide" accent={pendingOffers.length > 0 ? 'amber' : 'default'} icon={<Clock className="h-4 w-4"/>} />
        <StatCard label="Completed"
          value={orders.filter(o => o.status === 'DELIVERED').length + phase2Orders.filter(o => o.status === 'DELIVERED').length}
          sub="all time" icon={<CheckCircle2 className="h-4 w-4"/>} />
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12 items-start">
        <div className="lg:col-span-5">
          {accessToken && (
            <RiderLocationPanel accessToken={accessToken} riderId={user.riderId} riderProfile={riderProfile}
              activeDeliveryCount={activeDeliveryCount} busy={riderBusy}
              onStatusChange={async next => onRiderToggle(next)} onNotice={onNotice} />
          )}
        </div>

        <div className="lg:col-span-7 space-y-5">
          {/* Pending offers */}
          <Card>
            <CardHeader>
              <div className="flex items-center justify-between gap-3">
                <div className="flex items-center gap-2">
                  <div className={`flex h-8 w-8 items-center justify-center rounded-[9px] ${pendingOffers.length > 0 ? 'bg-[#E8472A]' : 'bg-[--bg-surface-2]'}`}>
                    <Clock className={`h-4 w-4 ${pendingOffers.length > 0 ? 'text-white' : 'text-[--text-muted]'}`} />
                  </div>
                  <div>
                    <h2 className="text-sm font-semibold text-[--text-primary]">Dispatch Offers</h2>
                    <p className="text-[11px] text-[--text-muted]">30-second acceptance window</p>
                  </div>
                </div>
                {pendingOffers.length > 0 && <Badge variant="tomato" dot pulse>{pendingOffers.length} pending</Badge>}
              </div>
            </CardHeader>
            {pendingOffers.length === 0 ? (
              <EmptyState icon={<Clock className="h-5 w-5"/>} title="No pending offers" description="Dispatch offers appear here as orders become ready." />
            ) : (
              <div className="divide-y divide-[--border-soft]">
                {pendingOffers.map(offer => {
                  const secondsLeft = Math.max(0, Math.ceil((new Date(offer.expiresAt).getTime() - clockTick) / 1000));
                  const urgency = secondsLeft <= 10 ? 'high' : secondsLeft <= 20 ? 'med' : 'low';
                  return (
                    <div key={offer.id} className={`flex flex-wrap items-center justify-between gap-4 px-5 py-4 transition-colors theme-transition ${urgency === 'high' ? 'bg-[#E8472A]/5' : 'hover:bg-[--bg-surface-2]'}`}>
                      <div>
                        <div className="flex items-center gap-2 flex-wrap">
                          <span className="font-[family-name:var(--font-mono)] text-xs font-semibold text-[--text-primary]">Order #{offer.orderId.slice(0,8)}</span>
                          <Badge variant="muted" size="sm"><MapPin className="h-2.5 w-2.5 mr-0.5"/>{offer.distanceKm.toFixed(2)} km</Badge>
                        </div>
                        <div className={`mt-1.5 flex items-center gap-1.5 font-[family-name:var(--font-mono)] text-sm font-bold tabular-nums ${urgency === 'high' ? 'text-[#E8472A]' : urgency === 'med' ? 'text-[#D97706]' : 'text-[--text-primary]'}`}>
                          {urgency === 'high' && <span className="h-2 w-2 rounded-full bg-[#E8472A] animate-pulse-dot"/>}
                          {secondsLeft}s
                          <div className="ml-2 h-1.5 w-24 overflow-hidden rounded-full bg-[--bg-surface-2]">
                            <div className={`h-full rounded-full transition-all ${urgency === 'high' ? 'bg-[#E8472A]' : urgency === 'med' ? 'bg-[#D97706]' : 'bg-[#16A34A]'}`} style={{ width:`${(secondsLeft/30)*100}%` }} />
                          </div>
                        </div>
                      </div>
                      <div className="flex gap-2">
                        <Button variant="success" size="sm" disabled={riderBusy || secondsLeft === 0} onClick={() => onOfferDecision(offer.id,'accept')} iconLeft={<CheckCircle2 className="h-3.5 w-3.5"/>}>Accept</Button>
                        <Button variant="outline" size="sm" disabled={riderBusy} onClick={() => onOfferDecision(offer.id,'reject')}>Reject</Button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </Card>

          {/* Assigned deliveries */}
          <Card>
            <CardHeader>
              <div className="flex items-center gap-2">
                <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#DCFCE7]"><Truck className="h-4 w-4 text-[#16A34A]"/></div>
                <div>
                  <h2 className="text-sm font-semibold text-[--text-primary]">Active Deliveries</h2>
                  <p className="text-[11px] text-[--text-muted]">Assigned via dispatch engine</p>
                </div>
              </div>
            </CardHeader>
            {assignedOrders.length === 0 ? (
              <EmptyState icon={<Package className="h-5 w-5"/>} title="No active deliveries" description="Accept an offer above to get assigned to an order." />
            ) : (
              <div className="divide-y divide-[--border-soft]">
                {assignedOrders.map(ord => (
                  <div key={ord.id} className="flex flex-wrap items-center justify-between gap-4 px-5 py-4 hover:bg-[--bg-surface-2] transition-colors theme-transition">
                    <div>
                      <div className="flex items-center gap-2"><StatusBadge status={ord.status}/><span className="font-[family-name:var(--font-mono)] text-xs text-[--text-faint]">#{ord.id.slice(0,8)}</span></div>
                      <p className="mt-1.5 text-sm font-medium text-[--text-primary] flex items-center gap-1 max-w-xs"><MapPin className="h-3.5 w-3.5 shrink-0 text-[--text-muted]"/><span className="truncate">{ord.deliveryAddress}</span></p>
                    </div>
                    <div className="flex gap-2">
                      {ord.status === 'ASSIGNED' && <Button variant="outline" size="sm" disabled={riderBusy} onClick={() => onRiderOrderAction(ord.id,'pickup')} iconLeft={<Truck className="h-3.5 w-3.5"/>}>Picked up</Button>}
                      {(ord.status === 'ASSIGNED' || ord.status === 'PICKED_UP') && <Button variant="success" size="sm" disabled={riderBusy} onClick={() => onRiderOrderAction(ord.id,'deliver')} iconLeft={<CheckCircle2 className="h-3.5 w-3.5"/>}>Delivered</Button>}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </Card>

          {/* Phase 2 ready */}
          {readyPhase2.length > 0 && (
            <Card>
              <CardHeader>
                <div className="flex items-center gap-2">
                  <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#FEF3C7]"><Package className="h-4 w-4 text-[#D97706]"/></div>
                  <div><h2 className="text-sm font-semibold text-[--text-primary]">Ready for Pickup</h2><p className="text-[11px] text-[--text-muted]">Phase 2 orders awaiting collection</p></div>
                </div>
              </CardHeader>
              <div className="divide-y divide-[--border-soft]">
                {readyPhase2.map(ord => (
                  <div key={ord.id} className="flex flex-wrap items-center justify-between gap-4 px-5 py-4 hover:bg-[--bg-surface-2] transition-colors theme-transition">
                    <div>
                      <div className="flex items-center gap-2"><StatusBadge status={ord.status}/><span className="font-[family-name:var(--font-mono)] text-xs text-[--text-faint]">#{ord.id.slice(0,12)}</span></div>
                      <p className="mt-1.5 text-sm font-medium text-[--text-primary] flex items-center gap-1 max-w-xs"><MapPin className="h-3.5 w-3.5 shrink-0 text-[--text-muted]"/><span className="truncate">{ord.deliveryAddress}</span></p>
                    </div>
                    <div className="flex gap-2">
                      {ord.status === 'READY' && <Button variant="primary" size="sm" disabled={riderBusy} onClick={() => onPhase2StatusUpdate(ord.id,'PICKED_UP','Picked up by rider')} iconLeft={<Truck className="h-3.5 w-3.5"/>}>Pick up</Button>}
                      {ord.status === 'PICKED_UP' && <Button variant="success" size="sm" disabled={riderBusy} onClick={() => onPhase2StatusUpdate(ord.id,'DELIVERED','Delivered to customer')} iconLeft={<CheckCircle2 className="h-3.5 w-3.5"/>}>Mark Delivered</Button>}
                    </div>
                  </div>
                ))}
              </div>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}
