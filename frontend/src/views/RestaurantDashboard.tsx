import { CheckCircle2, ChefHat, Clock, Package, RefreshCw, UtensilsCrossed, X } from 'lucide-react';
import { formatMoney } from '../api';
import type { UserSummary } from '../types';
import { Button } from '../components/ui/Button';
import { Card, CardHeader, StatCard } from '../components/ui/Card';
import { Badge, StatusBadge } from '../components/ui/Badge';
import { EmptyState } from '../components/ui/EmptyState';

type RestaurantOrder = { id:string; status:string; total_cents:number; currency:string; delivery_address:string; created_at:string };

interface Props {
  user: UserSummary | null; restaurantOrders: RestaurantOrder[]; merchantBusy: boolean;
  onMerchantAction:(orderId:string, action:'preparing'|'ready')=>void;
  onPhase2StatusUpdate:(orderId:string, status:string, note?:string)=>void;
  onLoad:()=>void;
}

function statusRank(s:string) { return ['PLACED','ACCEPTED','PENDING_ASSIGNMENT','PREPARING','READY','READY_FOR_PICKUP'].indexOf(s); }

export function RestaurantDashboard({ user, restaurantOrders, merchantBusy, onMerchantAction, onPhase2StatusUpdate, onLoad }: Props) {
  if (!user || (user.role !== 'RESTAURANT' && user.role !== 'ADMIN')) {
    return <EmptyState icon={<ChefHat className="h-6 w-6"/>} title="Restaurant access required" description="Sign in with a RESTAURANT account to manage orders." />;
  }

  const active = restaurantOrders.filter(o => !['DELIVERED','CANCELLED'].includes(o.status));
  const done   = restaurantOrders.filter(o => ['DELIVERED','CANCELLED'].includes(o.status));
  const sorted = [...active].sort((a,b) => statusRank(a.status) - statusRank(b.status));

  const newCount      = active.filter(o => o.status === 'PLACED').length;
  const preparingCount= active.filter(o => ['ACCEPTED','PENDING_ASSIGNMENT','PREPARING'].includes(o.status)).length;
  const readyCount    = active.filter(o => ['READY','READY_FOR_PICKUP'].includes(o.status)).length;

  return (
    <div className="space-y-8 animate-fade-in">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 rounded-full bg-[#E8472A]/10 px-3 py-1 text-xs font-medium text-[#E8472A] mb-2">
            <ChefHat className="h-3.5 w-3.5" /> Kitchen Dashboard
          </div>
          <h1 className="font-[family-name:var(--font-display)] text-3xl font-bold text-[--text-primary]">Restaurant Portal</h1>
          <p className="mt-1 text-sm text-[--text-muted]">Manage incoming orders, track preparation, and dispatch riders.</p>
        </div>
        <Button variant="outline" size="sm" onClick={onLoad} iconLeft={<RefreshCw className="h-3.5 w-3.5"/>}>Refresh</Button>
      </div>

      <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 stagger">
        <StatCard label="Total orders"      value={restaurantOrders.length} sub="all time" icon={<Package className="h-4 w-4"/>} />
        <StatCard label="New orders"        value={newCount}       sub="awaiting acceptance" accent="tomato" trend={newCount > 0 ? 'up' : 'neutral'} icon={<Clock className="h-4 w-4"/>} />
        <StatCard label="In preparation"    value={preparingCount} sub="being cooked"        accent="amber"  icon={<UtensilsCrossed className="h-4 w-4"/>} />
        <StatCard label="Ready for pickup"  value={readyCount}     sub="awaiting rider"      accent="herb"   icon={<CheckCircle2 className="h-4 w-4"/>} />
      </div>

      <Card>
        <CardHeader>
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-2">
              <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#E8472A]">
                <UtensilsCrossed className="h-4 w-4 text-white" />
              </div>
              <div>
                <h2 className="text-sm font-semibold text-[--text-primary]">Active Orders</h2>
                <p className="text-[11px] text-[--text-muted]">{sorted.length} requiring attention</p>
              </div>
            </div>
            {newCount > 0 && <Badge variant="tomato" dot pulse>{newCount} new</Badge>}
          </div>
        </CardHeader>
        {sorted.length === 0 ? (
          <EmptyState icon={<ChefHat className="h-6 w-6"/>} title="No active orders" description="New orders appear here when customers place them." />
        ) : (
          <div className="divide-y divide-[--border-soft]">
            {sorted.map(ord => (
              <OrderRow key={ord.id} ord={ord} busy={merchantBusy} onMerchantAction={onMerchantAction} onPhase2StatusUpdate={onPhase2StatusUpdate} />
            ))}
          </div>
        )}
      </Card>

      {done.length > 0 && (
        <Card>
          <CardHeader>
            <div className="flex items-center gap-2">
              <CheckCircle2 className="h-4 w-4 text-[#16A34A]" />
              <h2 className="text-sm font-semibold text-[--text-primary]">Completed Orders <span className="font-normal text-[--text-muted]">({done.length})</span></h2>
            </div>
          </CardHeader>
          <div className="divide-y divide-[--border-soft]">
            {done.slice(0,10).map(ord => (
              <div key={ord.id} className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 opacity-60">
                <div>
                  <p className="font-[family-name:var(--font-mono)] text-xs text-[--text-faint]">#{ord.id.slice(0,12)}…</p>
                  <p className="text-sm text-[--text-muted] mt-0.5 truncate max-w-xs">{ord.delivery_address}</p>
                </div>
                <div className="flex items-center gap-3">
                  <span className="font-[family-name:var(--font-mono)] text-sm tabular-nums text-[--text-muted]">{formatMoney(ord.total_cents, ord.currency)}</span>
                  <StatusBadge status={ord.status} />
                </div>
              </div>
            ))}
          </div>
        </Card>
      )}
    </div>
  );
}

function OrderRow({ ord, busy, onMerchantAction, onPhase2StatusUpdate }: {
  ord: RestaurantOrder; busy: boolean;
  onMerchantAction:(id:string, action:'preparing'|'ready')=>void;
  onPhase2StatusUpdate:(id:string, status:string, note?:string)=>void;
}) {
  const isNew      = ord.status === 'PLACED';
  const isAccepted = ord.status === 'ACCEPTED';
  const isPendAsgn = ord.status === 'PENDING_ASSIGNMENT';
  const isPreparing= ord.status === 'PREPARING';

  return (
    <div className={`flex flex-wrap items-start justify-between gap-4 px-5 py-4 transition-colors theme-transition ${isNew ? 'bg-[#E8472A]/4' : 'hover:bg-[--bg-surface-2]'}`}>
      <div className="flex items-start gap-3">
        <div className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-[10px] text-white ${isNew ? 'bg-[#E8472A]' : isPreparing ? 'bg-[#D97706]' : 'bg-[#16A34A]'}`}>
          {isNew ? <Clock className="h-5 w-5"/> : isPreparing ? <UtensilsCrossed className="h-5 w-5"/> : <ChefHat className="h-5 w-5"/>}
        </div>
        <div>
          <div className="flex items-center gap-2 flex-wrap">
            <StatusBadge status={ord.status} />
            <span className="font-[family-name:var(--font-mono)] text-[11px] text-[--text-faint]">#{ord.id.slice(0,8)}</span>
          </div>
          <p className="mt-1.5 text-sm font-medium text-[--text-primary] max-w-xs">{ord.delivery_address}</p>
          <p className="mt-0.5 font-[family-name:var(--font-mono)] text-[11px] text-[--text-faint]">
            {new Date(ord.created_at).toLocaleTimeString()} · {formatMoney(ord.total_cents, ord.currency)}
          </p>
        </div>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        {isNew && (
          <>
            <Button variant="primary" size="sm" disabled={busy} onClick={() => onPhase2StatusUpdate(ord.id,'ACCEPTED','Accepted by restaurant')} iconLeft={<CheckCircle2 className="h-3.5 w-3.5"/>}>Accept</Button>
            <Button variant="ghost" size="sm" disabled={busy} onClick={() => onPhase2StatusUpdate(ord.id,'CANCELLED','Cancelled by restaurant')} iconLeft={<X className="h-3.5 w-3.5"/>} className="text-[#DC2626]">Decline</Button>
          </>
        )}
        {isAccepted  && <Button variant="primary" size="sm" disabled={busy} onClick={() => onPhase2StatusUpdate(ord.id,'READY','Ready for pickup')} iconLeft={<ChefHat className="h-3.5 w-3.5"/>}>Mark Ready</Button>}
        {isPendAsgn  && <Button variant="primary" size="sm" disabled={busy} onClick={() => onMerchantAction(ord.id,'preparing')} iconLeft={<UtensilsCrossed className="h-3.5 w-3.5"/>}>Start Preparing</Button>}
        {isPreparing && <Button variant="success" size="sm" disabled={busy} onClick={() => onMerchantAction(ord.id,'ready')} iconLeft={<CheckCircle2 className="h-3.5 w-3.5"/>}>Mark Ready</Button>}
      </div>
    </div>
  );
}
