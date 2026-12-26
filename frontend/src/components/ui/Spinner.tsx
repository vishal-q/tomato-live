interface SpinnerProps { size?: 'xs'|'sm'|'md'|'lg'; color?: string; }
const sizes = { xs:'h-3 w-3 border', sm:'h-4 w-4 border-2', md:'h-6 w-6 border-2', lg:'h-8 w-8 border-2' };

export function Spinner({ size='md', color='border-[#E8472A]' }: SpinnerProps) {
  return (
    <span role="status" aria-label="Loading"
      className={`inline-block rounded-full border-transparent animate-spin-slow ${sizes[size]} ${color} border-t-current`}
    />
  );
}

export function PageLoader() {
  return (
    <div className="flex min-h-[320px] flex-col items-center justify-center gap-4">
      <div className="relative">
        <div className="h-12 w-12 rounded-full border-4 border-[--border-soft]" />
        <div className="absolute inset-0 h-12 w-12 rounded-full border-4 border-transparent border-t-[#E8472A] animate-spin-slow" />
      </div>
      <p className="text-sm text-[--text-muted] animate-pulse-dot">Loading…</p>
    </div>
  );
}

export function SkeletonLine({ className='' }: { className?: string }) {
  return <div className={`skeleton h-4 ${className}`} />;
}

export function SkeletonCard({ lines=3 }: { lines?: number }) {
  return (
    <div className="card p-5 space-y-3">
      <div className="skeleton h-5 w-2/3" />
      {Array.from({ length: lines-1 }).map((_,i) => (
        <div key={i} className={`skeleton h-3 ${i===lines-2 ? 'w-1/2' : 'w-full'}`} />
      ))}
    </div>
  );
}
