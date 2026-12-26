import { FormEvent, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AlertTriangle, Brain, RefreshCw, Search, Zap } from 'lucide-react';
import { api } from '../api';
import { Button } from './ui/Button';
import { Card, CardHeader } from './ui/Card';
import { EmptyState, ErrorState } from './ui/EmptyState';
import { SkeletonCard } from './ui/Spinner';
import { Badge } from './ui/Badge';
import type { BadgeVariant } from './ui/Badge';

interface AdminDelayPanelProps {
  accessToken: string;
  onNotice?: (kind: 'ok' | 'error', text: string) => void;
}

function categoryVariant(cat: string): BadgeVariant {
  if (['PAYMENT_DELAY','RIDER_UNAVAILABLE'].includes(cat)) return 'crimson';
  if (['RESTAURANT_PREPARATION_DELAY','DISPATCH_DELAY','RIDER_LOCATION_STALE','TRAFFIC_OR_TRAVEL_DELAY'].includes(cat)) return 'amber';
  return 'muted';
}

function ConfidencePip({ value }: { value: number }) {
  const pct  = Math.round(value * 100);
  const color = pct >= 80 ? 'bg-[#16A34A]' : pct >= 50 ? 'bg-[#D97706]' : 'bg-[#DC2626]';
  return (
    <div className="flex items-center gap-2">
      <div className="h-1.5 w-16 overflow-hidden rounded-full bg-[--bg-surface-2]">
        <div className={`h-full progress-animated ${color}`} style={{ width: `${pct}%` }} />
      </div>
      <span className="font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-muted]">{pct}%</span>
    </div>
  );
}

export function AdminDelayPanel({ accessToken, onNotice }: AdminDelayPanelProps) {
  const queryClient = useQueryClient();
  const [orderIdInput, setOrderIdInput] = useState('');
  const [classifying, setClassifying] = useState(false);

  const { data: delays = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ['admin-delays'],
    queryFn: () => api.listAdminDelays(accessToken, 50),
    refetchOnWindowFocus: false,
  });

  const handleClassify = async (e: FormEvent) => {
    e.preventDefault();
    const trimmed = orderIdInput.trim();
    if (!trimmed || classifying) return;
    setClassifying(true);
    try {
      const result = await api.classifyAdminOrderDelay(accessToken, trimmed);
      setOrderIdInput('');
      await queryClient.invalidateQueries({ queryKey: ['admin-delays'] });
      onNotice?.('ok', `Order ${result.orderId.slice(0,12)} classified as ${result.category}`);
    } catch (err) {
      onNotice?.('error', err instanceof Error ? err.message : 'Classification failed');
    } finally {
      setClassifying(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <div className="flex h-9 w-9 items-center justify-center rounded-[10px] bg-[#E8472A]/10">
              <Brain className="text-[#E8472A]" style={{ height:18, width:18 }} />
            </div>
            <div>
              <h2 className="text-sm font-semibold text-[--text-primary]">Delay Classifications</h2>
              <p className="text-[11px] text-[--text-muted]">Evidence-backed deterministic analysis — Turso persisted</p>
            </div>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <form onSubmit={handleClassify} className="flex items-center gap-2">
              <div className="relative">
                <Search className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-[--text-muted]" style={{ height:13, width:13 }} />
                <input
                  value={orderIdInput}
                  onChange={(e) => setOrderIdInput(e.target.value)}
                  placeholder="Order ID to classify"
                  className="w-48 rounded-[8px] border border-[--border-medium] bg-[--bg-surface-2] py-2 pl-8 pr-3 font-[family-name:var(--font-mono)] text-xs text-[--text-primary] outline-none focus:border-[--text-primary] theme-transition"
                />
              </div>
              <Button type="submit" variant="primary" size="sm" loading={classifying} disabled={!orderIdInput.trim()} iconLeft={<Zap style={{ height:12, width:12 }} />}>
                {classifying ? 'Analyzing…' : 'Classify'}
              </Button>
            </form>
            <Button type="button" variant="ghost" size="sm" onClick={() => void refetch()} aria-label="Refresh">
              <RefreshCw style={{ height:13, width:13 }} />
            </Button>
          </div>
        </div>
      </CardHeader>

      {isLoading ? (
        <div className="p-5 space-y-3">{[0,1,2].map(n => <SkeletonCard key={n} lines={2} />)}</div>
      ) : isError ? (
        <ErrorState message={error instanceof Error ? error.message : 'Unable to load.'} onRetry={() => void refetch()} />
      ) : delays.length === 0 ? (
        <EmptyState icon={<AlertTriangle style={{ height:24, width:24 }} />} title="No delay classifications yet" description="Enter an order ID above or ask via customer support." />
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="border-b border-[--border-soft] bg-[--bg-surface-2]">
              <tr>{['Order','Category','Confidence','Summary','Recorded'].map(h => (
                <th key={h} className="px-5 py-3 text-[11px] font-semibold uppercase tracking-wide text-[--text-muted]">{h}</th>
              ))}</tr>
            </thead>
            <tbody className="divide-y divide-[--border-soft]">
              {delays.map((row, i) => (
                <tr key={row.id} className="hover:bg-[--bg-surface-2] transition-colors" style={{ animationDelay: `${i*25}ms` }}>
                  <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs text-[--text-primary] whitespace-nowrap">{row.order_id.slice(0,14)}…</td>
                  <td className="px-5 py-3.5 whitespace-nowrap"><Badge variant={categoryVariant(row.category)} size="sm">{row.category.replace(/_/g,' ')}</Badge></td>
                  <td className="px-5 py-3.5"><ConfidencePip value={row.confidence} /></td>
                  <td className="px-5 py-3.5 text-xs text-[--text-muted] max-w-xs leading-relaxed">{row.summary}</td>
                  <td className="px-5 py-3.5 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-muted] whitespace-nowrap">{new Date(row.classified_at).toLocaleString()}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}
