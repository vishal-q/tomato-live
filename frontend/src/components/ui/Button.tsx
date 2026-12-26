import type { ButtonHTMLAttributes, ReactNode } from 'react';
import { Loader2 } from 'lucide-react';

export type ButtonVariant =
  | 'primary' | 'secondary' | 'ghost' | 'danger' | 'success' | 'outline' | 'glass';
export type ButtonSize = 'xs' | 'sm' | 'md' | 'lg';

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?:   ButtonVariant;
  size?:      ButtonSize;
  loading?:   boolean;
  iconLeft?:  ReactNode;
  iconRight?: ReactNode;
  fullWidth?: boolean;
}

const variantStyles: Record<ButtonVariant, string> = {
  primary:
    'bg-[#E8472A] text-white hover:bg-[#C73A1F] active:bg-[#A83015] ' +
    'border border-[#C73A1F] shadow-sm hover:shadow-md',
  secondary:
    'bg-[--text-primary] text-[--bg-canvas] hover:opacity-80 ' +
    'border border-[--text-primary] shadow-sm',
  ghost:
    'bg-transparent text-[--text-secondary] hover:bg-[--bg-surface-2] ' +
    'active:bg-[--bg-surface-3] border border-transparent',
  danger:
    'bg-[#DC2626] text-white hover:bg-[#B91C1C] ' +
    'border border-[#B91C1C] shadow-sm',
  success:
    'bg-[#16A34A] text-white hover:bg-[#15803D] ' +
    'border border-[#15803D] shadow-sm',
  outline:
    'bg-[--bg-surface] text-[--text-primary] border border-[--border-medium] ' +
    'hover:border-[--text-primary] hover:bg-[--bg-surface-2]',
  glass:
    'glass text-[--text-primary] border-[--border-soft] ' +
    'hover:bg-[--bg-surface-2]',
};

const sizeStyles: Record<ButtonSize, string> = {
  xs: 'h-7  px-2.5 text-[11px] gap-1.5 rounded-[6px]',
  sm: 'h-8  px-3   text-xs     gap-1.5 rounded-[8px]',
  md: 'h-9  px-4   text-sm     gap-2   rounded-[9px]',
  lg: 'h-11 px-5   text-sm     gap-2   rounded-[11px]',
};

export function Button({
  variant = 'outline', size = 'md', loading, iconLeft, iconRight,
  fullWidth, disabled, children, className = '', ...props
}: ButtonProps) {
  return (
    <button
      {...props}
      disabled={disabled || loading}
      className={[
        'inline-flex items-center justify-center font-semibold',
        'transition-all duration-150 cursor-pointer select-none theme-transition',
        'focus-visible:outline-2 focus-visible:outline-[#E8472A] focus-visible:outline-offset-2',
        'disabled:opacity-50 disabled:cursor-not-allowed disabled:pointer-events-none',
        variantStyles[variant],
        sizeStyles[size],
        fullWidth ? 'w-full' : '',
        className,
      ].filter(Boolean).join(' ')}
    >
      {loading
        ? <Loader2 className="h-3.5 w-3.5 animate-spin" />
        : iconLeft && <span className="shrink-0">{iconLeft}</span>
      }
      {children && <span>{children}</span>}
      {!loading && iconRight && <span className="shrink-0">{iconRight}</span>}
    </button>
  );
}
