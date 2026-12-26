import type { ReactNode } from 'react';

export type BadgeVariant =
  | 'default' | 'tomato' | 'herb' | 'amber'
  | 'crimson' | 'sapphire' | 'purple' | 'muted';

interface BadgeProps {
  children: ReactNode;
  variant?: BadgeVariant;
  dot?: boolean;
  pulse?: boolean;
  size?: 'xs' | 'sm' | 'md';
  className?: string;
}

const lightStyles: Record<BadgeVariant, string> = {
  default:  'bg-[--bg-surface-2] text-[--text-secondary] border-[--border-soft]',
  tomato:   'badge-tomato   bg-[#FEF0ED] text-[#C73A1F] border-[#F9C9BF]',
  herb:     'badge-herb     bg-[#DCFCE7] text-[#15803D] border-[#BBF7D0]',
  amber:    'badge-amber    bg-[#FEF3C7] text-[#B45309] border-[#FDE68A]',
  crimson:  'badge-crimson  bg-[#FEE2E2] text-[#DC2626] border-[#FECACA]',
  sapphire: 'badge-sapphire bg-[#DBEAFE] text-[#1D4ED8] border-[#BFDBFE]',
  purple:   'badge-purple   bg-[#EDE9FE] text-[#6D28D9] border-[#DDD6FE]',
  muted:    'bg-[--bg-surface-2] text-[--text-muted] border-[--border-soft]',
};

/* Dark-mode badge colour overrides live in index.css via [data-theme="dark"] */
const darkOverrides: Record<BadgeVariant, string> = {
  default:  '',
  tomato:   '',
  herb:     '',
  amber:    '',
  crimson:  '',
  sapphire: '',
  purple:   '',
  muted:    '',
};

const dotColors: Record<BadgeVariant, string> = {
  default:  'bg-[--text-muted]',
  tomato:   'bg-[#E8472A]',
  herb:     'bg-[#16A34A]',
  amber:    'bg-[#D97706]',
  crimson:  'bg-[#DC2626]',
  sapphire: 'bg-[#2563EB]',
  purple:   'bg-[#7C3AED]',
  muted:    'bg-[--text-faint]',
};

const sizeStyles = {
  xs: 'text-[10px] px-1.5 py-0',
  sm: 'text-[11px] px-2 py-0.5',
  md: 'text-xs    px-2.5 py-1',
};

const dotSizes = { xs: 'h-1 w-1', sm: 'h-1.5 w-1.5', md: 'h-2 w-2' };

export function Badge({
  children, variant = 'default', dot, pulse, size = 'sm', className = '',
}: BadgeProps) {
  return (
    <span
      className={[
        'status-pill theme-transition',
        lightStyles[variant],
        darkOverrides[variant],
        sizeStyles[size],
        className,
      ].filter(Boolean).join(' ')}
    >
      {dot && (
        <span className={[
          'inline-block rounded-full shrink-0',
          dotColors[variant],
          dotSizes[size],
          pulse ? 'animate-pulse-dot' : '',
        ].join(' ')} />
      )}
      {children}
    </span>
  );
}

export function StatusBadge({ status }: { status: string }) {
  const map: Record<string, BadgeVariant> = {
    PLACED: 'sapphire', ACCEPTED: 'amber', PREPARING: 'amber',
    PENDING_ASSIGNMENT: 'amber', READY: 'herb', READY_FOR_PICKUP: 'herb',
    ASSIGNED: 'herb', PICKED_UP: 'purple', DELIVERED: 'herb',
    CANCELLED: 'crimson', SUCCESS: 'herb', SUCCEEDED: 'herb',
    FAILED: 'crimson', PENDING: 'amber', UNPAID: 'muted',
    AVAILABLE: 'herb', BUSY: 'amber', UNAVAILABLE: 'muted', OFFLINE: 'muted',
  };
  const variant = map[status] ?? 'default';
  const isPulse = ['PREPARING', 'ASSIGNED', 'PICKED_UP'].includes(status);
  return <Badge variant={variant} dot pulse={isPulse}>{status.replace(/_/g, ' ')}</Badge>;
}
