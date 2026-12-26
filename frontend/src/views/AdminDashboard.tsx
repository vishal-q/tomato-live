import { Activity, AlertTriangle, CheckCircle2, Database, Leaf, RefreshCw, Shield, Users } from 'lucide-react';
import type { AdminOverview, DispatchMetricsResponse, UserProfileRecord, UserSummary } from '../types';
import { AdminDispatchMetricsPanel } from '../components/AdminDispatchMetricsPanel';
import { AdminDelayPanel } from '../components/AdminDelayPanel';
import { Button } from '../components/ui/Button';
import { Card, CardHeader, StatCard } from '../components/ui/Card';
import { Badge, StatusBadge } from '../components/ui/Badge';
import { EmptyState } from '../components/ui/EmptyState';
import { PageLoader } from '../components/ui/Spinner';

interface Props {
  user: UserSummary | null; accessToken: string | null;
  adminOverview: AdminOverview | null; dispatchMetrics: DispatchMetricsResponse | null;
  adminUsers: UserProfileRecord[]; adminBusy: boolean;
  onSeedEval:()=>void; onLoad:()=>void;
  onNotice:(kind:'ok'|'error',text:string)=>void;
}

export function AdminDashboard({ user, accessToken, adminOverview, dispatchMetrics, adminUsers, adminBusy, onSeedEval, onLoad, onNotice }: Props) {
  if (!user || user.role !== 'ADMIN') {
    return <EmptyState icon={<Shield className="h-6 w-6"/>} title="Admin access required" description="Sign in with an ADMIN account to monitor orders, riders, dispatch metrics, and system activity." />;
  }
  if (!adminOverview) return <PageLoader />;

  const totalOrders  = adminOverview.ordersByStatus.reduce((s,o) => s + o.count, 0);
  const activeOrders = adminOverview.ordersByStatus.filter(o => !['DELIVERED','CANCELLED'].includes(o.status)).reduce((s,o) => s + o.count, 0);
  const roleCounts   = adminUsers.reduce<Record<string,number>>((acc,u) => { acc[u.role] = (acc[u.role] ?? 0) + 1; return acc; }, {});

  return (
    <div className="space-y-8 animate-fade-in">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 rounded-full bg-[#2563EB]/10 px-3 py-1 text-xs font-medium text-[#2563EB] mb-2">
            <Shield className="h-3.5 w-3.5"/> Admin Panel
          </div>
          <h1 className="font-[family-name:var(--font-display)] text-3xl font-bold text-[--text-primary]">Operations Overview</h1>
          <p className="mt-1 text-sm text-[--text-muted]">Live Turso libSQL · Redis GEO · RabbitMQ dispatch · SSE streaming</p>
        </div>
        <div className="flex gap-2">
          <Button variant="primary" size="sm" loading={adminBusy} onClick={onSeedEval} iconLeft={<Leaf className="h-3.5 w-3.5"/>}>Seed catalog</Button>
          <Button variant="outline" size="sm" onClick={onLoad} iconLeft={<RefreshCw className="h-3.5 w-3.5"/>}>Refresh</Button>
        </div>
      </div>

      <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 stagger">
        <StatCard label="Total orders"      value={totalOrders}  sub={`${activeOrders} active`} icon={<Activity className="h-4 w-4"/>} />
        <StatCard label="Active offers"     value={adminOverview.pendingDispatchOffers.length} sub="30s dispatch window" accent={adminOverview.pendingDispatchOffers.length > 0 ? 'amber' : 'default'} icon={<AlertTriangle className="h-4 w-4"/>} />
        <StatCard label="Outbox pending"    value={adminOverview.pendingOutboxEvents} sub="relay events queued" accent={adminOverview.pendingOutboxEvents > 10 ? 'tomato' : 'default'} icon={<Database className="h-4 w-4"/>} />
        <StatCard label="Registered users"  value={adminUsers.length} sub={Object.entries(roleCounts).map(([r,c]) => `${c} ${r}`).join(' · ')} accent="sapphire" icon={<Users className="h-4 w-4"/>} />
      </div>

      <AdminDispatchMetricsPanel metrics={dispatchMetrics} />
      {accessToken && <AdminDelayPanel accessToken={accessToken} onNotice={onNotice} />}

      {/* Orders by status */}
      <Card>
        <CardHeader>
          <div className="flex items-center gap-2">
            <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[--bg-surface-2] theme-transition"><Activity className="h-4 w-4 text-[--text-muted]"/></div>
            <div><h2 className="text-sm font-semibold text-[--text-primary]">Orders by Status</h2><p className="text-[11px] text-[--text-muted]">Real-time Turso snapshot</p></div>
          </div>
        </CardHeader>
        <div className="p-5">
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4 stagger">
            {adminOverview.ordersByStatus.map(({ status, count }) => (
              <div key={status} className="rounded-[10px] border border-[--border-soft] bg-[--bg-surface-2] p-3.5 text-center theme-transition">
                <p className="font-[family-name:var(--font-mono)] text-2xl font-bold tabular-nums text-[--text-primary]">{count}</p>
                <div className="mt-1.5 flex justify-center"><StatusBadge status={status}/></div>
              </div>
            ))}
          </div>
        </div>
      </Card>

      {/* Riders */}
      <Card>
        <CardHeader>
          <div className="flex items-center gap-2">
            <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#DCFCE7]"><Users className="h-4 w-4 text-[#16A34A]"/></div>
            <div><h2 className="text-sm font-semibold text-[--text-primary]">Rider Fleet</h2><p className="text-[11px] text-[--text-muted]">{adminOverview.riders.length} registered</p></div>
          </div>
        </CardHeader>
        {adminOverview.riders.length === 0 ? (
          <EmptyState icon={<Users className="h-5 w-5"/>} title="No riders registered" />
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-[--border-soft] bg-[--bg-surface-2] theme-transition">
                <tr>{['Rider','Status','Capacity','Last updated'].map(h => <th key={h} className="px-5 py-3 text-[11px] font-semibold uppercase tracking-wide text-[--text-muted]">{h}</th>)}</tr>
              </thead>
              <tbody className="divide-y divide-[--border-soft]">
                {adminOverview.riders.map(r => (
                  <tr key={r.id} className="hover:bg-[--bg-surface-2] transition-colors theme-transition">
                    <td className="px-5 py-3.5 font-semibold text-[--text-primary]">{r.display_name}</td>
                    <td className="px-5 py-3.5"><StatusBadge status={r.status}/></td>
                    <td className="px-5 py-3.5">
                      <div className="flex items-center gap-2">
                        <div className="h-1.5 w-16 overflow-hidden rounded-full bg-[--bg-surface-2] theme-transition">
                          <div className={`h-full rounded-full ${r.active_orders >= r.max_capacity ? 'bg-[#E8472A]' : 'bg-[#16A34A]'}`} style={{ width:`${(r.active_orders/(r.max_capacity||1))*100}%` }}/>
                        </div>
                        <span className="font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-muted]">{r.active_orders}/{r.max_capacity}</span>
                      </div>
                    </td>
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-faint]">{new Date(r.updated_at).toLocaleString()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      {/* Dispatch offers */}
      {adminOverview.pendingDispatchOffers.length > 0 && (
        <Card>
          <CardHeader>
            <div className="flex items-center justify-between gap-3">
              <div className="flex items-center gap-2">
                <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#FEF3C7]"><AlertTriangle className="h-4 w-4 text-[#D97706]"/></div>
                <div><h2 className="text-sm font-semibold text-[--text-primary]">Active Dispatch Offers</h2><p className="text-[11px] text-[--text-muted]">30-second offer windows in flight</p></div>
              </div>
              <Badge variant="amber" dot pulse>{adminOverview.pendingDispatchOffers.length} active</Badge>
            </div>
          </CardHeader>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-[--border-soft] bg-[--bg-surface-2] theme-transition">
                <tr>{['Order','Rider','Distance','Status','Expires'].map(h => <th key={h} className="px-5 py-3 text-[11px] font-semibold uppercase tracking-wide text-[--text-muted]">{h}</th>)}</tr>
              </thead>
              <tbody className="divide-y divide-[--border-soft]">
                {adminOverview.pendingDispatchOffers.map(offer => (
                  <tr key={offer.id} className="hover:bg-[--bg-surface-2] transition-colors theme-transition">
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs text-[--text-primary]">{offer.orderId.slice(0,12)}…</td>
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs text-[--text-muted]">{offer.riderId.slice(0,10)}…</td>
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-primary]">{offer.distanceKm.toFixed(2)} km</td>
                    <td className="px-5 py-3.5"><StatusBadge status={offer.status}/></td>
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[#D97706]">{new Date(offer.expiresAt).toLocaleTimeString()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      )}

      {/* Users */}
      <Card>
        <CardHeader>
          <div className="flex items-center gap-2">
            <div className="flex h-8 w-8 items-center justify-center rounded-[9px] bg-[#DBEAFE]"><Shield className="h-4 w-4 text-[#2563EB]"/></div>
            <div>
              <h2 className="text-sm font-semibold text-[--text-primary]">Registered Users <span className="font-normal text-[--text-muted]">({adminUsers.length})</span></h2>
              <p className="text-[11px] text-[--text-muted]">All platform accounts</p>
            </div>
          </div>
        </CardHeader>
        {adminUsers.length === 0 ? (
          <EmptyState icon={<Users className="h-5 w-5"/>} title="No users yet" />
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-[--border-soft] bg-[--bg-surface-2] theme-transition">
                <tr>{['Name','Email','Role','Status','Joined'].map(h => <th key={h} className="px-5 py-3 text-[11px] font-semibold uppercase tracking-wide text-[--text-muted]">{h}</th>)}</tr>
              </thead>
              <tbody className="divide-y divide-[--border-soft]">
                {adminUsers.map(u => (
                  <tr key={u.id} className="hover:bg-[--bg-surface-2] transition-colors theme-transition">
                    <td className="px-5 py-3.5 font-semibold text-[--text-primary]">{u.displayName}</td>
                    <td className="px-5 py-3.5 text-[--text-muted]">{u.email}</td>
                    <td className="px-5 py-3.5">
                      <Badge variant={u.role==='ADMIN'?'sapphire':u.role==='RESTAURANT'?'amber':u.role==='RIDER'?'herb':'default'} size="sm">{u.role}</Badge>
                    </td>
                    <td className="px-5 py-3.5">
                      {u.active
                        ? <span className="inline-flex items-center gap-1 text-xs text-[#16A34A] font-medium"><CheckCircle2 className="h-3 w-3"/> Active</span>
                        : <span className="text-xs text-[--text-faint]">Inactive</span>}
                    </td>
                    <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-faint]">{new Date(u.createdAt).toLocaleDateString()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      {/* System info */}
      <Card>
        <CardHeader noBorder>
          <div className="flex items-center gap-2"><Database className="h-4 w-4 text-[--text-muted]"/><h2 className="text-sm font-semibold text-[--text-primary]">System Information</h2></div>
        </CardHeader>
        <div className="p-5 grid grid-cols-1 gap-3 sm:grid-cols-3">
          {[
            { label:'Database',           value: adminOverview.databaseDialect },
            { label:'Snapshot generated', value: new Date(adminOverview.timestamp).toLocaleTimeString() },
            { label:'Outbox pending',     value: String(adminOverview.pendingOutboxEvents) },
          ].map(({ label, value }) => (
            <div key={label} className="rounded-[10px] bg-[--bg-surface-2] p-4 theme-transition">
              <p className="text-xs text-[--text-muted]">{label}</p>
              <p className="mt-1 font-[family-name:var(--font-mono)] font-semibold text-[--text-primary]">{value}</p>
            </div>
          ))}
        </div>
      </Card>
    </div>
  );
}
