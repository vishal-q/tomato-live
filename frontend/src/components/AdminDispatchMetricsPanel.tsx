import { Activity, CheckCircle2, Clock, Radio, Server, Users, Wifi, WifiOff } from 'lucide-react';
import type { DispatchMetricsResponse } from '../types';
import { StatCard } from './ui/Card';
import { Badge } from './ui/Badge';

export function AdminDispatchMetricsPanel({ metrics }: { metrics: DispatchMetricsResponse | null }) {
  if (!metrics) {
    return (
      <div className="rounded-[14px] border border-[--border-soft] bg-[--bg-surface-2] p-6 theme-transition">
        <div className="flex items-start gap-4">
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-[10px] bg-[#E8472A]/10">
            <Activity className="text-[#E8472A]" style={{ height:20, width:20 }} />
          </div>
          <div>
            <p className="font-semibold text-sm text-[--text-primary]">Dispatch metrics unavailable</p>
            <p className="mt-1 text-sm text-[--text-muted]">Connect the Java backend to inspect live Turso &amp; Redis GEO telemetry.</p>
          </div>
        </div>
      </div>
    );
  }

  const utilPct   = Math.min(100, Math.max(0, metrics.capacityUtilizationPercent));
  const utilColor = utilPct > 85 ? 'bg-[#E8472A]' : utilPct > 60 ? 'bg-[#D97706]' : 'bg-[#16A34A]';
  const successRate = metrics.totalDispatchJobs > 0
    ? ((metrics.successfulAssignments / metrics.totalDispatchJobs) * 100).toFixed(1) : '—';

  return (
    <div className="space-y-5 animate-fade-in">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-[10px] bg-[#E8472A]">
            <Activity className="text-white" style={{ height:20, width:20 }} />
          </div>
          <div>
            <h2 className="font-[family-name:var(--font-display)] text-lg font-semibold text-[--text-primary] leading-tight">Dispatch Engine</h2>
            <p className="text-xs text-[--text-muted]">Updated {new Date(metrics.generatedAt).toLocaleTimeString()}</p>
          </div>
        </div>
        <div className="flex items-center gap-2">
          {metrics.redisAvailable
            ? <Badge variant="herb" dot pulse><Wifi className="h-3 w-3 mr-1" />Redis GEO live</Badge>
            : <Badge variant="crimson" dot><WifiOff className="h-3 w-3 mr-1" />Redis unreachable</Badge>
          }
          {metrics.redisAvailable && (
            <span className="font-[family-name:var(--font-mono)] text-[11px] text-[--text-muted] tabular-nums">
              {metrics.redisFreshRiders}/{metrics.redisTrackedRiders} fresh
            </span>
          )}
        </div>
      </div>

      <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 stagger">
        <StatCard label="Total dispatch jobs" value={metrics.totalDispatchJobs} sub={`${metrics.pendingDispatchJobs} pending · ${metrics.failedDispatchJobs} failed`} icon={<Server className="h-4 w-4"/>} />
        <StatCard label="Successful assignments" value={metrics.successfulAssignments} sub={`${successRate}% success rate`} accent="herb" trend="up" icon={<CheckCircle2 className="h-4 w-4"/>} />
        <StatCard label="Avg dispatch latency" value={`${metrics.avgDispatchTimeMs.toFixed(0)} ms`} sub={`${metrics.unassignedReadyOrders} unassigned READY`} accent="sapphire" icon={<Clock className="h-4 w-4"/>} />
        <StatCard label="Active offers" value={metrics.activeOffers} sub={`${metrics.expiredOffers} exp · ${metrics.rejectedOffers} rej · ${metrics.cancelledOffers} cxl`} accent="amber" icon={<Radio className="h-4 w-4"/>} />
      </div>

      <div className="card p-5 theme-transition">
        <div className="flex flex-wrap items-center justify-between gap-3 mb-4">
          <div className="flex items-center gap-2">
            <Users className="h-4 w-4 text-[--text-muted]" />
            <span className="text-sm font-semibold text-[--text-primary]">Fleet Capacity</span>
          </div>
          <div className="flex items-center gap-3 text-xs text-[--text-muted]">
            <span className="font-[family-name:var(--font-mono)] font-semibold text-[--text-primary] tabular-nums">{metrics.capacityUtilizationPercent.toFixed(1)}%</span>
            <span>{metrics.totalActiveOrders}/{metrics.totalRiderCapacity} slots</span>
          </div>
        </div>
        <div className="h-2.5 w-full overflow-hidden rounded-full bg-[--bg-surface-2]">
          <div className={`h-full rounded-full progress-animated ${utilColor}`} style={{ width:`${utilPct}%` }} />
        </div>
        <div className="mt-4 grid grid-cols-4 gap-3 text-center stagger">
          {[
            { label:'Available', value:metrics.availableRiders,   color:'text-[#16A34A]' },
            { label:'Busy',      value:metrics.busyRiders,        color:'text-[#D97706]' },
            { label:'Unavail.',  value:metrics.unavailableRiders, color:'text-[--text-muted]' },
            { label:'Offline',   value:metrics.offlineRiders,     color:'text-[--text-faint]' },
          ].map(({ label, value, color }) => (
            <div key={label} className="rounded-[9px] bg-[--bg-surface-2] p-3 theme-transition">
              <p className={`font-[family-name:var(--font-mono)] text-xl font-bold tabular-nums ${color}`}>{value}</p>
              <p className="text-[11px] text-[--text-muted] mt-0.5">{label}</p>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
