import { FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import { AlertCircle, EyeOff, LocateFixed, MapPin, Navigation, Radio, Signal, WifiOff } from 'lucide-react';
import { api } from '../api';
import type { RiderRecord, RiderStatus } from '../types';
import { Button } from './ui/Button';
import { Badge } from './ui/Badge';

interface Props {
  accessToken: string; riderId: string | null; riderProfile: RiderRecord | null;
  activeDeliveryCount: number; busy: boolean;
  onStatusChange: (next: RiderStatus) => Promise<void>;
  onNotice: (kind: 'ok' | 'error', text: string) => void;
}
interface Breadcrumb { lat: number; lng: number; accuracy: number | null; timestamp: string; }
type SharingState = 'idle' | 'starting' | 'active' | 'paused_hidden' | 'error';

export function RiderLocationPanel({ accessToken, riderId, riderProfile, activeDeliveryCount, busy, onStatusChange, onNotice }: Props) {
  const [sharingEnabled, setSharingEnabled] = useState(false);
  const [sharingState, setSharingState]     = useState<SharingState>('idle');
  const [gpsError, setGpsError]             = useState<string | null>(null);
  const [lastPing, setLastPing]             = useState<Breadcrumb | null>(null);
  const [trail, setTrail]                   = useState<Breadcrumb[]>([]);
  const [manualLat, setManualLat]           = useState('37.7662');
  const [manualLng, setManualLng]           = useState('-122.4216');
  const [sendingManual, setSendingManual]   = useState(false);
  const [tabHidden, setTabHidden]           = useState(typeof document !== 'undefined' ? document.visibilityState === 'hidden' : false);
  const [storedIn, setStoredIn]             = useState<string | null>(null);
  const inFlightRef = useRef(false);
  const effectiveRiderId = riderProfile?.id ?? riderId;
  const isAvailable = riderProfile?.status === 'AVAILABLE';

  const pushCoordinates = useCallback(async (lat: number, lng: number, accuracy: number | null) => {
    if (!effectiveRiderId || inFlightRef.current) return;
    inFlightRef.current = true;
    try {
      const res = await api.postRiderLocationById(accessToken, effectiveRiderId, lat, lng, accuracy ?? undefined);
      const point: Breadcrumb = { lat: res.lat, lng: res.lng, accuracy: res.accuracy_meters ?? accuracy, timestamp: res.timestamp };
      setLastPing(point); setStoredIn(res.stored_in);
      setManualLat(res.lat.toFixed(5)); setManualLng(res.lng.toFixed(5));
      setTrail(p => [...p.slice(-11), point]); setGpsError(null);
    } catch (err) {
      setGpsError(`Upload failed: ${err instanceof Error ? err.message : 'Network error'}`);
      setSharingState('error');
    } finally { inFlightRef.current = false; }
  }, [accessToken, effectiveRiderId]);

  useEffect(() => {
    const h = () => setTabHidden(document.visibilityState === 'hidden');
    document.addEventListener('visibilitychange', h);
    return () => document.removeEventListener('visibilitychange', h);
  }, []);

  useEffect(() => {
    if (!sharingEnabled || !isAvailable || !effectiveRiderId) { setSharingState('idle'); return; }
    if (tabHidden) { setSharingState('paused_hidden'); return; }
    if (!('geolocation' in navigator)) { setGpsError('Geolocation unavailable. Use manual coords.'); setSharingState('error'); return; }
    let cancelled = false;
    const sample = () => {
      if (cancelled) return;
      navigator.geolocation.getCurrentPosition(
        (pos) => { if (!cancelled) { setSharingState('active'); void pushCoordinates(pos.coords.latitude, pos.coords.longitude, Number.isFinite(pos.coords.accuracy) ? pos.coords.accuracy : null); } },
        (err) => { if (!cancelled) { setGpsError(err.message || 'GPS error'); setSharingState('error'); if (err.code === err.PERMISSION_DENIED) setSharingEnabled(false); } },
        { enableHighAccuracy: true, timeout: 4500, maximumAge: 2000 }
      );
    };
    setSharingState('starting'); sample();
    const id = window.setInterval(sample, 5000);
    return () => { cancelled = true; window.clearInterval(id); };
  }, [sharingEnabled, isAvailable, effectiveRiderId, tabHidden, pushCoordinates]);

  const handleManualSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (!effectiveRiderId) { onNotice('error', 'Rider profile ID not available'); return; }
    const lat = Number.parseFloat(manualLat), lng = Number.parseFloat(manualLng);
    if (!Number.isFinite(lat) || lat < -90 || lat > 90 || !Number.isFinite(lng) || lng < -180 || lng > 180) { setGpsError('Invalid coordinates.'); return; }
    setSendingManual(true);
    try { await pushCoordinates(lat, lng, null); onNotice('ok', 'GPS published to Redis GEO'); }
    finally { setSendingManual(false); }
  };

  const centerLat = lastPing?.lat ?? (Number.parseFloat(manualLat) || 37.7662);
  const centerLng = lastPing?.lng ?? (Number.parseFloat(manualLng) || -122.4216);
  const span = 0.012;
  const project = (lat: number, lng: number) => ({ x: 150 + ((lng - centerLng) / span) * 120, y: 90 - ((lat - centerLat) / span) * 70 });

  const statusColor = riderProfile?.status === 'AVAILABLE' ? 'text-[#16A34A]' : riderProfile?.status === 'BUSY' ? 'text-[#D97706]' : 'text-[--text-muted]';
  const sharingIcon = sharingState === 'active' ? <Radio className="h-4 w-4 text-[#16A34A]" />
    : sharingState === 'paused_hidden' ? <EyeOff className="h-4 w-4 text-[#D97706]" />
    : sharingState === 'error' ? <WifiOff className="h-4 w-4 text-[#DC2626]" />
    : <LocateFixed className="h-4 w-4 text-[--text-muted]" />;

  return (
    <div className="space-y-4 animate-fade-in">
      <div className="card theme-transition overflow-hidden">
        {/* Status header */}
        <div className="border-b border-[--border-soft] px-5 py-4 bg-gradient-to-r from-[--bg-surface-2] to-[--bg-surface] theme-transition">
          <div className="flex items-start justify-between gap-3">
            <div>
              <p className="text-xs font-medium text-[--text-muted]">Availability & Capacity</p>
              <p className={`mt-1 text-xl font-semibold ${statusColor}`}>{riderProfile?.status ?? 'Loading…'}</p>
            </div>
            <div className="text-right">
              <p className="text-xs text-[--text-muted]">Active</p>
              <p className="font-[family-name:var(--font-mono)] text-2xl font-bold tabular-nums text-[--text-primary] leading-tight">{activeDeliveryCount}</p>
              {riderProfile && <p className="text-[11px] text-[--text-muted] tabular-nums">{riderProfile.activeOrders}/{riderProfile.maxCapacity} slots</p>}
            </div>
          </div>
        </div>

        <div className="p-5 space-y-5">
          {/* Status buttons */}
          <div className="flex flex-wrap gap-2">
            <Button variant="success" size="sm" disabled={busy} onClick={() => void onStatusChange('AVAILABLE')}>Available</Button>
            <Button variant="outline" size="sm" disabled={busy} onClick={() => void onStatusChange('UNAVAILABLE')}>Unavailable</Button>
            <Button variant="ghost"   size="sm" disabled={busy} onClick={() => { setSharingEnabled(false); void onStatusChange('OFFLINE'); }}>Go Offline</Button>
          </div>

          {/* GPS sharing */}
          <div className="rounded-[12px] border border-[--border-medium] p-4 space-y-3 theme-transition">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                {sharingIcon}
                <span className="text-sm font-semibold text-[--text-primary]">Live GPS (5s)</span>
                {sharingState === 'active' && storedIn && <Badge variant="herb" size="sm" dot pulse>{storedIn}</Badge>}
              </div>
              <Button variant={sharingEnabled && isAvailable ? 'outline' : 'primary'} size="sm"
                disabled={!isAvailable || !effectiveRiderId}
                onClick={() => { setGpsError(null); setSharingEnabled(v => !v); }}>
                {sharingEnabled && isAvailable ? 'Stop' : 'Start GPS'}
              </Button>
            </div>
            <p className="text-xs text-[--text-muted]">
              {!isAvailable ? 'Switch to AVAILABLE to start.'
                : sharingState === 'active' ? 'Publishing to Redis GEO.'
                : sharingState === 'paused_hidden' ? 'Tab hidden — GPS paused.'
                : sharingState === 'starting' ? 'Requesting GPS permission…'
                : 'GPS sharing paused.'}
            </p>
            {gpsError && (
              <div className="flex items-start gap-2 rounded-[8px] border border-[#FECACA] bg-[#FEE2E2] p-3 text-xs text-[#991B1B]">
                <AlertCircle className="h-4 w-4 shrink-0 mt-0.5" /><span>{gpsError}</span>
              </div>
            )}

            {/* SVG mini-map */}
            <div className="overflow-hidden rounded-[10px] border border-[--border-soft] bg-[--bg-surface-2] theme-transition">
              <svg viewBox="0 0 300 180" className="w-full h-36 block" role="img" aria-label="Rider location preview">
                {[45,90,135].map(y => <line key={y} x1="0" y1={y} x2="300" y2={y} stroke="var(--border-soft)" strokeWidth="1" strokeDasharray={y===90?'4 4':''} />)}
                {[75,150,225].map(x => <line key={x} x1={x} y1="0" x2={x} y2="180" stroke="var(--border-soft)" strokeWidth="1" strokeDasharray={x===150?'4 4':''} />)}
                {trail.length > 1 && (
                  <polyline fill="none" stroke="#E8472A" strokeWidth="2" strokeOpacity="0.5" strokeLinejoin="round"
                    points={trail.map(p => { const pt = project(p.lat,p.lng); return `${pt.x.toFixed(1)},${pt.y.toFixed(1)}`; }).join(' ')} />
                )}
                {lastPing ? (
                  <>
                    <circle cx="150" cy="90" r="22" fill="#16A34A" fillOpacity="0.12" />
                    <circle cx="150" cy="90" r="8"  fill="#16A34A" stroke="var(--bg-surface)" strokeWidth="2.5" />
                    <circle cx="150" cy="90" r="4"  fill="var(--bg-surface)" />
                  </>
                ) : (
                  <text x="150" y="94" textAnchor="middle" fill="var(--text-faint)" fontSize="11" fontFamily="system-ui">Waiting for GPS fix…</text>
                )}
              </svg>
              <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[--border-soft] bg-[--bg-surface] px-3 py-2 font-[family-name:var(--font-mono)] text-[11px] text-[--text-muted] tabular-nums theme-transition">
                <span className="inline-flex items-center gap-1"><MapPin className="h-3 w-3" />{lastPing ? `${lastPing.lat.toFixed(5)}, ${lastPing.lng.toFixed(5)}` : 'No fix yet'}</span>
                <span>{lastPing?.accuracy != null ? `±${Math.round(lastPing.accuracy)}m` : 'accuracy —'} · {lastPing ? new Date(lastPing.timestamp).toLocaleTimeString() : 'never'}</span>
              </div>
            </div>

            {/* Manual coords */}
            <form onSubmit={handleManualSubmit} className="space-y-2.5 pt-1">
              <p className="inline-flex items-center gap-1.5 text-[11px] font-medium text-[--text-muted]">
                <Navigation className="h-3 w-3" /> Manual override (desktop testing)
              </p>
              <div className="grid grid-cols-2 gap-2">
                {[{ val:manualLat, set:setManualLat, placeholder:'Latitude' }, { val:manualLng, set:setManualLng, placeholder:'Longitude' }].map(({ val, set, placeholder }) => (
                  <input key={placeholder} value={val} onChange={e => set(e.target.value)} aria-label={placeholder} placeholder={placeholder}
                    className="rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] px-3 py-2 font-[family-name:var(--font-mono)] text-xs tabular-nums text-[--text-primary] outline-none focus:border-[--text-primary] theme-transition"
                  />
                ))}
              </div>
              <Button type="submit" variant="primary" size="sm" fullWidth loading={sendingManual} disabled={busy || !effectiveRiderId} iconLeft={<Signal className="h-3.5 w-3.5" />}>
                {sendingManual ? 'Publishing…' : 'Publish GPS Location'}
              </Button>
            </form>
          </div>
        </div>
      </div>
    </div>
  );
}
