import type { HTMLAttributes, ReactNode } from 'react';

/* ── Card ─────────────────────────────────────────────────── */
interface CardProps extends HTMLAttributes<HTMLDivElement> {
  children: ReactNode;
  hover?: boolean;
  padding?: 'none' | 'sm' | 'md' | 'lg';
}
const paddingMap = { none: '', sm: 'p-4', md: 'p-5', lg: 'p-6' };

export function Card({ children, hover, padding = 'none', className = '', ...props }: CardProps) {
  return (
    <div
      {...props}
      className={[
        'card theme-transition',
        hover ? 'card-hover cursor-pointer' : '',
        paddingMap[padding],
        className,
      ].filter(Boolean).join(' ')}
    >
      {children}
    </div>
  );
}

/* ── CardHeader ────────────────────────────────────────────── */
export function CardHeader({
  children, className = '', noBorder = false,
}: { children: ReactNode; className?: string; noBorder?: boolean }) {
  return (
    <div className={[
      'px-5 py-4 theme-transition',
      noBorder ? '' : 'border-b border-[--border-soft]',
      className,
    ].filter(Boolean).join(' ')}>
      {children}
    </div>
  );
}

export function CardBody({ children, className = '' }: { children: ReactNode; className?: string }) {
  return <div className={`p-5 ${className}`}>{children}</div>;
}

export function CardFooter({ children, className = '' }: { children: ReactNode; className?: string }) {
  return (
    <div className={`border-t border-[--border-soft] px-5 py-4 theme-transition ${className}`}>
      {children}
    </div>
  );
}

/* ── StatCard ──────────────────────────────────────────────── */
interface StatCardProps {
  label:   string;
  value:   ReactNode;
  sub?:    string;
  accent?: 'tomato' | 'herb' | 'amber' | 'sapphire' | 'purple' | 'default';
  icon?:   ReactNode;
  trend?:  'up' | 'down' | 'neutral';
}

const accentBar: Record<string, string> = {
  default:  'bg-[--border-medium]',
  tomato:   'bg-[#E8472A]',
  herb:     'bg-[#16A34A]',
  amber:    'bg-[#D97706]',
  sapphire: 'bg-[#2563EB]',
  purple:   'bg-[#7C3AED]',
};

const trendColors = {
  up:      'text-[#16A34A]',
  down:    'text-[#DC2626]',
  neutral: 'text-[--text-muted]',
};

export function StatCard({ label, value, sub, accent = 'default', icon, trend }: StatCardProps) {
  return (
    <div className="card theme-transition overflow-hidden">
      <div className={`h-1 w-full progress-animated ${accentBar[accent]}`} />
      <div className="p-5">
        <div className="flex items-start justify-between gap-3">
          <p className="text-xs font-medium text-[--text-muted] leading-5">{label}</p>
          {icon && (
            <span className="shrink-0 opacity-50 text-[--text-secondary]">{icon}</span>
          )}
        </div>
        <p className="mt-2 font-[family-name:var(--font-mono)] text-2xl font-semibold tabular-nums text-[--text-primary] leading-none animate-fade-in">
          {value}
        </p>
        {sub && (
          <p className={`mt-1.5 text-[11px] tabular-nums ${trend ? trendColors[trend] : 'text-[--text-muted]'}`}>
            {sub}
          </p>
        )}
      </div>
    </div>
  );
}
