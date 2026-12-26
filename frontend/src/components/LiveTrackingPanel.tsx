import { useEffect, useMemo, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import L from 'leaflet';
import {
  AlertTriangle,
  CheckCircle2,
  Clock,
  Crosshair,
  LocateFixed,
  Navigation,
  RefreshCw,
  Wifi,
  WifiOff,
  XCircle,
  Zap,
} from 'lucide-react';
import { api } from '../api';
import type { OrderStatusHistoryRecord, TrackingEtaResult } from '../types';
import { Button } from './ui/Button';
import { Spinner, SkeletonCard } from './ui/Spinner';

interface LiveTrackingPanelProps {
  accessToken: string;
  orderId: string;
  canSetDeliveryCoords: boolean;
  onStatusUpdated?: () => void;
  onNotice?: (kind: 'ok' | 'error', text: string) => void;
}

interface StreamStatusState {
  connection: 'connecting' | 'connected' | 'reconnecting' | 'error';
  lastEventAt: string | null;
  lastHeartbeatAt: string | null;
  lastMessage: string | null;
}

interface TimelineStep {
  key: string;
  label: string;
  timestamp: string | null;
  completed: boolean;
  current: boolean;
}

const DEFAULT_PIN_CSS =
  'border:2.5px solid #FFFFFF;border-radius:9999px;box-shadow:0 2px 6px rgba(0,0,0,0.22);';

function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function makeMarkerIcon(color: string, label: string) {
  return L.divIcon({
    className: 'tomato-map-marker',
    html: `<div style="display:flex;flex-direction:column;align-items:center;transform:translate(-50%,-50%);">
      <div style="width:18px;height:18px;background:${escapeHtml(color)};${DEFAULT_PIN_CSS}"></div>
      <span style="margin-top:3px;padding:2px 7px;border-radius:6px;background:rgba(255,255,255,0.97);border:1px solid #E6E2D9;font-size:10px;font-weight:700;color:#18171A;white-space:nowrap;letter-spacing:0.02em;">${escapeHtml(label)}</span>
    </div>`,
    iconSize: [0, 0],
    iconAnchor: [0, 0],
  });
}

function findHistoryTime(history: OrderStatusHistoryRecord[], statuses: string[]): string | null {
  for (const entry of history) {
    if (statuses.includes(entry.toStatus)) return entry.createdAt;
  }
  return null;
}

function formatClock(iso: string | null): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

export function LiveTrackingPanel({
  accessToken,
  orderId,
  canSetDeliveryCoords,
  onStatusUpdated,
  onNotice,
}: LiveTrackingPanelProps) {
  const queryClient = useQueryClient();
  const mapContainerRef = useRef<HTMLDivElement | null>(null);
  const mapInstanceRef = useRef<L.Map | null>(null);
  const layerGroupRef = useRef<L.LayerGroup | null>(null);
  const lastFitSignatureRef = useRef<string>('');

  const [tileError, setTileError] = useState(false);
  const [savingCoords, setSavingCoords] = useState(false);
  const [streamState, setStreamState] = useState<StreamStatusState>({
    connection: 'connecting',
    lastEventAt: null,
    lastHeartbeatAt: null,
    lastMessage: null,
  });
  const [liveStatus, setLiveStatus] = useState<string | null>(null);
  const [liveLocation, setLiveLocation] = useState<{
    lat: number;
    lng: number;
    updatedAt: string | null;
  } | null>(null);
  const [liveEta, setLiveEta] = useState<Partial<TrackingEtaResult> | null>(null);

  const queryKey = useMemo(() => ['tracking-snapshot', orderId] as const, [orderId]);

  const { data: snapshot, isLoading, isError, error, refetch } = useQuery({
    queryKey,
    queryFn: () => api.getTrackingSnapshot(accessToken, orderId),
    refetchOnWindowFocus: false,
    staleTime: 10_000,
  });

  // Reset live overrides when orderId changes
  useEffect(() => {
    setLiveStatus(null);
    setLiveLocation(null);
    setLiveEta(null);
    setTileError(false);
    lastFitSignatureRef.current = '';
    setStreamState({ connection: 'connecting', lastEventAt: null, lastHeartbeatAt: null, lastMessage: null });
  }, [orderId]);

  // SSE stream
  useEffect(() => {
    if (!accessToken || !orderId) return;
    const es = api.openOrderTrackStream(accessToken, orderId);

    const markConnected = () => {
      setStreamState((prev) => ({ ...prev, connection: 'connected', lastEventAt: new Date().toISOString() }));
    };

    es.onopen = markConnected;

    es.addEventListener('status', (ev) => {
      markConnected();
      try {
        const data = JSON.parse((ev as MessageEvent<string>).data) as { status?: string };
        if (data.status) {
          setLiveStatus(data.status);
          void queryClient.invalidateQueries({ queryKey });
          onStatusUpdated?.();
        }
      } catch { /* ignore */ }
    });

    es.addEventListener('location', (ev) => {
      markConnected();
      try {
        const data = JSON.parse((ev as MessageEvent<string>).data) as { lat?: number; lng?: number; updatedAt?: string };
        if (typeof data.lat === 'number' && typeof data.lng === 'number') {
          setLiveLocation({ lat: data.lat, lng: data.lng, updatedAt: data.updatedAt ?? new Date().toISOString() });
        }
      } catch { /* ignore */ }
    });

    es.addEventListener('eta', (ev) => {
      markConnected();
      try {
        const data = JSON.parse((ev as MessageEvent<string>).data) as { minutes?: number; distanceKm?: number; distanceType?: string };
        if (typeof data.minutes === 'number' && typeof data.distanceKm === 'number') {
          setLiveEta({ available: true, minutes: data.minutes, distanceKm: data.distanceKm, distanceType: data.distanceType ?? 'STRAIGHT_LINE_HAVERSINE', staleLocation: false, trafficDataIncluded: false, calculatedAt: new Date().toISOString() });
        }
      } catch { /* ignore */ }
    });

    es.addEventListener('delivery_update', (ev) => {
      markConnected();
      try {
        const data = JSON.parse((ev as MessageEvent<string>).data) as { message?: string; timestamp?: string };
        if (data.message) setStreamState((prev) => ({ ...prev, connection: 'connected', lastEventAt: data.timestamp ?? new Date().toISOString(), lastMessage: data.message ?? null }));
      } catch { /* ignore */ }
    });

    es.addEventListener('heartbeat', (ev) => {
      try {
        const data = JSON.parse((ev as MessageEvent<string>).data) as { timestamp?: string };
        setStreamState((prev) => ({ ...prev, connection: 'connected', lastHeartbeatAt: data.timestamp ?? new Date().toISOString() }));
      } catch {
        setStreamState((prev) => ({ ...prev, connection: 'connected', lastHeartbeatAt: new Date().toISOString() }));
      }
    });

    es.onerror = () => {
      setStreamState((prev) => ({ ...prev, connection: es.readyState === EventSource.CLOSED ? 'error' : 'reconnecting' }));
    };

    return () => { es.close(); };
  }, [accessToken, orderId, queryClient, queryKey, onStatusUpdated]);

  const effectiveStatus = liveStatus ?? snapshot?.status ?? 'PLACED';
  const effectiveRiderLocation = liveLocation
    ? { lat: liveLocation.lat, lng: liveLocation.lng, updatedAt: liveLocation.updatedAt, stale: false }
    : snapshot?.riderLocation ?? null;

  const effectiveEta: TrackingEtaResult | null = useMemo(() => {
    if (!snapshot) return null;
    if (liveEta?.available && typeof liveEta.minutes === 'number' && typeof liveEta.distanceKm === 'number') {
      return { ...snapshot.eta, available: true, minutes: liveEta.minutes, distanceKm: liveEta.distanceKm, distanceType: liveEta.distanceType ?? snapshot.eta.distanceType, staleLocation: false, trafficDataIncluded: false, reason: 'Live Haversine estimate' };
    }
    return snapshot.eta;
  }, [snapshot, liveEta]);

  const mapCoordsExist = Boolean(snapshot?.restaurant || snapshot?.deliveryLocation || effectiveRiderLocation);

  // Init Leaflet map
  useEffect(() => {
    if (!mapContainerRef.current || !mapCoordsExist || mapInstanceRef.current) return;
    const map = L.map(mapContainerRef.current, { zoomControl: true, scrollWheelZoom: false, attributionControl: true });
    const tileLayer = L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; OpenStreetMap contributors' });
    tileLayer.on('tileerror', () => setTileError(true));
    tileLayer.on('tileload', () => setTileError(false));
    tileLayer.addTo(map);
    const group = L.layerGroup().addTo(map);
    mapInstanceRef.current = map;
    layerGroupRef.current = group;
    return () => {
      map.remove();
      mapInstanceRef.current = null;
      layerGroupRef.current = null;
      lastFitSignatureRef.current = '';
    };
  }, [mapCoordsExist]);

  // Update markers & polyline
  useEffect(() => {
    const map = mapInstanceRef.current;
    const group = layerGroupRef.current;
    if (!map || !group || !snapshot) return;

    group.clearLayers();
    const boundsPoints: L.LatLngTuple[] = [];

    if (snapshot.restaurant) {
      const pt: L.LatLngTuple = [snapshot.restaurant.lat, snapshot.restaurant.lng];
      boundsPoints.push(pt);
      L.marker(pt, { icon: makeMarkerIcon('#C27A17', 'Restaurant') })
        .bindPopup(`<strong>${escapeHtml(snapshot.restaurant.name)}</strong><br/>${escapeHtml(snapshot.restaurant.address)}`)
        .addTo(group);
    }

    if (snapshot.deliveryLocation) {
      const pt: L.LatLngTuple = [snapshot.deliveryLocation.lat, snapshot.deliveryLocation.lng];
      boundsPoints.push(pt);
      L.marker(pt, { icon: makeMarkerIcon('#18171A', 'Delivery') })
        .bindPopup(`<strong>Delivery location</strong><br/>${escapeHtml(snapshot.deliveryAddress)}`)
        .addTo(group);
    }

    if (effectiveRiderLocation) {
      const pt: L.LatLngTuple = [effectiveRiderLocation.lat, effectiveRiderLocation.lng];
      boundsPoints.push(pt);
      const riderColor = effectiveRiderLocation.stale || snapshot.riderOffline ? '#C27A17' : '#1A7A45';
      L.marker(pt, { icon: makeMarkerIcon(riderColor, effectiveRiderLocation.stale ? 'Rider (stale)' : 'Rider') })
        .bindPopup(`<strong>Assigned rider</strong><br/>Updated: ${formatClock(effectiveRiderLocation.updatedAt)}`)
        .addTo(group);

      const target =
        effectiveStatus === 'PICKED_UP' && snapshot.deliveryLocation
          ? ([snapshot.deliveryLocation.lat, snapshot.deliveryLocation.lng] as L.LatLngTuple)
          : snapshot.restaurant
            ? ([snapshot.restaurant.lat, snapshot.restaurant.lng] as L.LatLngTuple)
            : null;

      if (target) {
        L.polyline([pt, target], { color: '#D64A2D', weight: 2.5, dashArray: '7 5', opacity: 0.8 }).addTo(group);
      }
    }

    if (boundsPoints.length === 1) {
      map.setView(boundsPoints[0], 14);
    } else if (boundsPoints.length > 1) {
      const sig = `${snapshot.orderId}:${boundsPoints.length}:${snapshot.deliveryLocation ? 1 : 0}:${effectiveRiderLocation ? 1 : 0}`;
      if (lastFitSignatureRef.current !== sig) {
        lastFitSignatureRef.current = sig;
        map.fitBounds(L.latLngBounds(boundsPoints), { padding: [42, 42], maxZoom: 15 });
      }
    }
  }, [snapshot, effectiveRiderLocation, effectiveStatus]);

  // Timeline
  const timelineSteps: TimelineStep[] = useMemo(() => {
    if (!snapshot) return [];
    const h = snapshot.timeline;
    const isPaid = snapshot.paymentStatus === 'SUCCESS' || snapshot.paymentStatus === 'SUCCEEDED';

    const orderRank = (st: string): number => {
      switch (st) {
        case 'PLACED': case 'CREATED': return 0;
        case 'ACCEPTED': case 'PENDING_ASSIGNMENT': return 2;
        case 'PREPARING': return 3;
        case 'READY': case 'READY_FOR_PICKUP': return 4;
        case 'ASSIGNED': return 5;
        case 'PICKED_UP': return 6;
        case 'DELIVERED': return 7;
        default: return -1;
      }
    };

    const rank = orderRank(effectiveStatus);
    const placedAt    = findHistoryTime(h, ['PLACED', 'CREATED']);
    const acceptedAt  = findHistoryTime(h, ['ACCEPTED', 'PENDING_ASSIGNMENT']);
    const prepAt      = findHistoryTime(h, ['PREPARING']);
    const readyAt     = findHistoryTime(h, ['READY', 'READY_FOR_PICKUP']);
    const assignedAt  = findHistoryTime(h, ['ASSIGNED']);
    const pickedUpAt  = findHistoryTime(h, ['PICKED_UP']);
    const deliveredAt = findHistoryTime(h, ['DELIVERED']);

    return [
      { key: 'placed',    label: 'Order placed',         timestamp: placedAt,    completed: Boolean(placedAt) || rank >= 0, current: rank === 0 && !isPaid },
      { key: 'payment',   label: 'Payment confirmed',    timestamp: isPaid ? snapshot.paymentUpdatedAt : null, completed: isPaid, current: rank === 0 && isPaid },
      { key: 'accepted',  label: 'Restaurant accepted',  timestamp: acceptedAt,  completed: Boolean(acceptedAt) || rank >= 2, current: rank === 2 },
      { key: 'preparing', label: 'Preparing food',       timestamp: prepAt,      completed: Boolean(prepAt) || rank >= 3, current: rank === 3 },
      { key: 'ready',     label: 'Food ready',           timestamp: readyAt,     completed: Boolean(readyAt) || rank >= 4, current: rank === 4 && !snapshot.assignedRiderId },
      { key: 'assigned',  label: 'Rider assigned',       timestamp: assignedAt,  completed: Boolean(assignedAt) || Boolean(snapshot.assignedRiderId) || rank >= 5, current: rank === 5 || (rank === 4 && Boolean(snapshot.assignedRiderId)) },
      { key: 'picked_up', label: 'Picked up',            timestamp: pickedUpAt,  completed: Boolean(pickedUpAt) || rank >= 6, current: rank === 6 },
      { key: 'delivered', label: 'Delivered',            timestamp: deliveredAt, completed: Boolean(deliveredAt) || rank >= 7, current: rank === 7 },
    ];
  }, [snapshot, effectiveStatus]);

  const handleSaveBrowserCoords = () => {
    if (!navigator.geolocation) {
      onNotice?.('error', 'Browser geolocation is not available on this device.');
      return;
    }
    setSavingCoords(true);
    navigator.geolocation.getCurrentPosition(
      async (pos) => {
        try {
          await api.saveDeliveryCoordinates(accessToken, orderId, pos.coords.latitude, pos.coords.longitude);
          await queryClient.invalidateQueries({ queryKey });
          onNotice?.('ok', 'Delivery coordinates saved — map pin and ETA updated.');
        } catch (err) {
          onNotice?.('error', err instanceof Error ? err.message : 'Unable to save delivery coordinates.');
        } finally {
          setSavingCoords(false);
        }
      },
      (geoErr) => {
        setSavingCoords(false);
        onNotice?.('error', geoErr.message || 'Location permission denied.');
      },
      { enableHighAccuracy: true, timeout: 10_000 }
    );
  };

  if (isLoading) {
    return (
      <div className="space-y-4 animate-fade-in">
        <SkeletonCard lines={3} />
        <div className="skeleton h-64 w-full rounded-[14px]" />
      </div>
    );
  }

  if (isError || !snapshot) {
    return (
      <div className="card p-6 space-y-3 animate-fade-in theme-transition">
        <div className="flex items-center gap-2 text-[#DC2626]">
          <XCircle className="h-5 w-5" />
          <p className="font-semibold text-sm">Unable to load live tracking</p>
        </div>
        <p className="text-sm text-[--text-muted]">
          {error instanceof Error ? error.message : 'Tracking snapshot unavailable.'}
        </p>
        <Button variant="outline" size="sm" onClick={() => void refetch()} iconLeft={<RefreshCw className="h-3.5 w-3.5" />}>
          Retry
        </Button>
      </div>
    );
  }

  const isCancelled = effectiveStatus === 'CANCELLED';
  const isDelivered  = effectiveStatus === 'DELIVERED';
  const streamConnected = streamState.connection === 'connected';

  return (
    <div className="card animate-fade-in theme-transition" style={{ overflow:'hidden' }}>

      {/* ── Header ── */}
      <div className="flex flex-wrap items-start justify-between gap-4 border-b border-[--border-soft] px-6 py-5 bg-gradient-to-r from-[--bg-surface-2] to-[--bg-surface] theme-transition">
        <div>
          <p className="font-[family-name:var(--font-mono)] text-[11px] text-[--text-muted] tabular-nums">
            {snapshot.orderId.slice(0, 20)}… · Payment {snapshot.paymentStatus}
          </p>
          <h3 className="mt-1.5 font-[family-name:var(--font-display)] text-2xl font-bold text-[--text-primary] leading-tight">
            {effectiveStatus.replace(/_/g, ' ')}
          </h3>
          {streamState.lastMessage && (
            <p className="mt-1 text-sm text-[--text-muted]">{streamState.lastMessage}</p>
          )}
        </div>

        <div className="flex items-center gap-3">
          <div className="flex flex-col items-end gap-1">
            <div className="inline-flex items-center gap-1.5 text-xs font-medium">
              {streamConnected ? (
                <span className="inline-flex items-center gap-1.5 text-[#16A34A]">
                  <span className="h-2 w-2 rounded-full bg-[#16A34A] animate-pulse-dot" />
                  <Wifi className="h-3.5 w-3.5" /> Live
                </span>
              ) : streamState.connection === 'reconnecting' ? (
                <span className="inline-flex items-center gap-1.5 text-[#D97706]">
                  <Spinner size="xs" color="border-[#D97706]" /> Reconnecting…
                </span>
              ) : streamState.connection === 'error' ? (
                <span className="inline-flex items-center gap-1.5 text-[#DC2626]">
                  <WifiOff className="h-3.5 w-3.5" /> Disconnected
                </span>
              ) : (
                <span className="inline-flex items-center gap-1.5 text-[--text-muted]">
                  <Spinner size="xs" color="border-[--text-muted]" /> Connecting…
                </span>
              )}
            </div>
            {streamState.lastHeartbeatAt && (
              <p className="font-[family-name:var(--font-mono)] text-[10px] tabular-nums text-[--text-muted]">
                ♥ {formatClock(streamState.lastHeartbeatAt)}
              </p>
            )}
          </div>
          <Button variant="ghost" size="xs" onClick={() => void refetch()} aria-label="Refresh snapshot">
            <RefreshCw className="h-3.5 w-3.5" />
          </Button>
        </div>
      </div>

      {/* ── Status banners ── */}
      {isCancelled && (
        <div className="flex items-start gap-3 border-b border-[#FECACA] bg-[#FEE2E2] px-6 py-3 text-sm text-[#991B1B]">
          <XCircle className="h-4 w-4 shrink-0 mt-0.5" />
          <div><p className="font-semibold">Order cancelled</p><p className="text-xs mt-0.5 opacity-70">Live rider tracking stopped.</p></div>
        </div>
      )}
      {isDelivered && (
        <div className="flex items-start gap-3 border-b border-[#BBF7D0] bg-[#DCFCE7] px-6 py-3 text-sm text-[#15803D]">
          <CheckCircle2 className="h-4 w-4 shrink-0 mt-0.5" />
          <div><p className="font-semibold">Delivered successfully</p><p className="text-xs mt-0.5 opacity-70">{snapshot.deliveryAddress}</p></div>
        </div>
      )}
      {!snapshot.redisAvailable && (
        <div className="flex items-start gap-3 border-b border-[#FDE68A] bg-[#FEF3C7] px-6 py-3 text-xs text-[#92400E]">
          <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
          <span>Redis GEO temporarily unavailable — order status continues via Turso.</span>
        </div>
      )}
      {snapshot.redisAvailable && snapshot.riderOffline && !isCancelled && !isDelivered && (
        <div className="flex items-start gap-3 border-b border-[#FDE68A] bg-[#FEF3C7] px-6 py-3 text-xs text-[#92400E]">
          <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
          <span>Rider is offline ({snapshot.riderStatus ?? 'OFFLINE'}). Waiting for reconnection.</span>
        </div>
      )}
      {snapshot.redisAvailable && !snapshot.riderOffline && effectiveRiderLocation?.stale && !isCancelled && !isDelivered && (
        <div className="flex items-start gap-3 border-b border-[#FDE68A] bg-[#FEF3C7] px-6 py-3 text-xs text-[#92400E]">
          <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
          <span>Last GPS update ({formatClock(effectiveRiderLocation.updatedAt)}) is stale. ETA paused.</span>
        </div>
      )}

      {/* ── KPI row ── */}
      <div className="grid grid-cols-3 divide-x divide-[--border-soft] border-b border-[--border-soft] theme-transition">
        <div className="px-5 py-4">
          <p className="text-[11px] font-medium text-[--text-muted] flex items-center gap-1">
            <Clock className="h-3 w-3" /> Estimated arrival
          </p>
          {effectiveEta?.available && effectiveEta.minutes != null ? (
            <p className="mt-1 font-[family-name:var(--font-mono)] text-2xl font-bold tabular-nums text-[#16A34A] leading-none">
              ~{effectiveEta.minutes} <span className="text-sm font-medium">min</span>
            </p>
          ) : (
            <p className="mt-1 text-sm font-medium text-[--text-muted]">Unavailable</p>
          )}
          <p className="mt-1 text-[10px] text-[--text-faint]">
            {effectiveEta?.available
              ? (effectiveEta.distanceType === 'STRAIGHT_LINE_HAVERSINE' ? 'Straight-line · no live traffic' : effectiveEta.distanceType)
              : (effectiveEta?.reason ?? 'Waiting for rider GPS')}
          </p>
        </div>
        <div className="px-5 py-4">
          <p className="text-[11px] font-medium text-[--text-muted] flex items-center gap-1">
            <Navigation className="h-3 w-3" /> Distance remaining
          </p>
          {effectiveEta?.available && effectiveEta.distanceKm != null ? (
            <p className="mt-1 font-[family-name:var(--font-mono)] text-2xl font-bold tabular-nums text-[--text-primary] leading-none">
              {effectiveEta.distanceKm.toFixed(2)} <span className="text-sm font-medium">km</span>
            </p>
          ) : (
            <p className="mt-1 font-[family-name:var(--font-mono)] text-2xl font-bold text-[--text-muted]">—</p>
          )}
          <p className="mt-1 text-[10px] text-[--text-faint]">
            {effectiveStatus === 'PICKED_UP' && snapshot.deliveryLocation ? 'Rider → delivery pin' : 'Rider → restaurant'}
          </p>
        </div>
        <div className="px-5 py-4">
          <p className="text-[11px] font-medium text-[--text-muted] flex items-center gap-1">
            <Crosshair className="h-3 w-3" /> Last GPS ping
          </p>
          <p className="mt-1 font-[family-name:var(--font-mono)] text-sm font-bold tabular-nums text-[--text-primary] leading-tight">
            {effectiveRiderLocation ? formatClock(effectiveRiderLocation.updatedAt) : 'No ping yet'}
          </p>
          <p className="mt-1 font-[family-name:var(--font-mono)] text-[10px] tabular-nums text-[--text-faint]">
            {effectiveRiderLocation
              ? `${effectiveRiderLocation.lat.toFixed(5)}, ${effectiveRiderLocation.lng.toFixed(5)}`
              : snapshot.assignedRiderId ? `Rider ${snapshot.assignedRiderId.slice(0, 8)}` : 'No rider assigned'}
          </p>
        </div>
      </div>

      {/* ── Map ── */}
      <div className="border-b border-[--border-soft] theme-transition">
        {mapCoordsExist ? (
          <div className="relative">
            <div ref={mapContainerRef} className="h-80 w-full bg-[--bg-surface-2]" style={{ zIndex: 0 }} />
            {tileError && (
              <div className="absolute bottom-3 left-3 right-3 rounded-[10px] border border-[--border-soft] bg-[--bg-surface]/95 px-3 py-2 text-xs text-[--text-muted] shadow-sm theme-transition">
                Map tiles unavailable — coordinates remain accurate.
              </div>
            )}
          </div>
        ) : (
          <div className="flex h-48 flex-col items-center justify-center gap-2 bg-[--bg-surface-2] text-sm text-[--text-muted] theme-transition">
            <Crosshair className="h-8 w-8 text-[--border-medium]" />
            <p>No coordinates available for this order yet.</p>
          </div>
        )}
        <div className="flex flex-wrap items-center justify-between gap-3 px-6 py-3 bg-[--bg-surface] theme-transition">
          <div className="flex flex-wrap items-center gap-4 text-xs text-[--text-muted]">
            <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-2.5 rounded-full bg-[#D97706]" /> Restaurant</span>
            <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-2.5 rounded-full bg-[--text-primary]" />{snapshot.deliveryLocation ? 'Delivery pin' : 'Pin not set'}</span>
            <span className="inline-flex items-center gap-1.5"><span className="h-2.5 w-2.5 rounded-full bg-[#16A34A]" /> Rider (live)</span>
            <span className="inline-flex items-center gap-1.5"><Navigation className="h-3 w-3 text-[#E8472A]" /> Route estimate</span>
          </div>
          {canSetDeliveryCoords && !snapshot.deliveryLocation && !isDelivered && !isCancelled && (
            <Button type="button" variant="outline" size="xs" loading={savingCoords}
              onClick={handleSaveBrowserCoords}
              iconLeft={<LocateFixed className="h-3.5 w-3.5 text-[#E8472A]" />}>
              {savingCoords ? 'Saving GPS…' : 'Use my GPS as delivery pin'}
            </Button>
          )}
        </div>
      </div>

      {/* ── Timeline ── */}
      <div className="px-6 py-5 bg-[--bg-surface] theme-transition">
        <div className="flex items-center gap-2 mb-4">
          <Zap className="h-4 w-4 text-[#E8472A]" />
          <h4 className="text-xs font-semibold uppercase tracking-widest text-[--text-muted]">Delivery Timeline</h4>
        </div>
        <ol className="grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-8">
          {timelineSteps.map((step, i) => (
            <li key={step.key}
              className={[
                'relative rounded-[10px] border px-3 py-2.5 text-xs transition-all theme-transition',
                step.current  ? 'border-[#E8472A] bg-[#E8472A]/8 shadow-sm' :
                step.completed? 'border-[#BBF7D0] bg-[--bg-surface]' :
                                'border-[--border-soft] bg-[--bg-surface-2]',
              ].join(' ')}
              style={{ animationDelay:`${i*40}ms` }}
            >
              {step.completed && !step.current && (
                <CheckCircle2 className="absolute top-2 right-2 h-3 w-3 text-[#16A34A]" />
              )}
              {step.current && (
                <span className="absolute top-2 right-2 h-2 w-2 rounded-full bg-[#E8472A] animate-pulse-dot" />
              )}
              <span className={`block font-semibold leading-snug ${
                step.current   ? 'text-[#E8472A]' :
                step.completed ? 'text-[--text-primary]' : 'text-[--text-faint]'
              }`}>{step.label}</span>
              <p className="mt-1 font-[family-name:var(--font-mono)] text-[10px] tabular-nums text-[--text-faint]">
                {step.timestamp ? formatClock(step.timestamp) : step.completed ? 'Done' : 'Pending'}
              </p>
            </li>
          ))}
        </ol>
      </div>
    </div>
  );
}
