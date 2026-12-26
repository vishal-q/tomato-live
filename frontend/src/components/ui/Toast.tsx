import { CheckCircle2, Info, X, XCircle } from 'lucide-react';

export type ToastKind = 'ok' | 'error' | 'info';

interface ToastProps { kind: ToastKind; text: string; onDismiss?: () => void; }

const styles: Record<ToastKind, { wrap: string; icon: string; iconEl: typeof CheckCircle2 }> = {
  ok:    { wrap: 'border-[#BBF7D0] bg-[--bg-surface]',    icon: 'text-[#16A34A]', iconEl: CheckCircle2 },
  error: { wrap: 'border-[#FECACA] bg-[--bg-surface]',    icon: 'text-[#DC2626]', iconEl: XCircle },
  info:  { wrap: 'border-[#BFDBFE] bg-[--bg-surface]',    icon: 'text-[#2563EB]', iconEl: Info },
};

export function Toast({ kind, text, onDismiss }: ToastProps) {
  const { wrap, icon, iconEl: Icon } = styles[kind];
  return (
    <div role="status" aria-live="polite"
      className={`flex items-start gap-3 rounded-[12px] border px-4 py-3 shadow-xl animate-slide-up theme-transition ${wrap}`}
    >
      <Icon className={`mt-0.5 h-4 w-4 shrink-0 ${icon}`} />
      <span className="flex-1 text-sm leading-snug text-[--text-primary]">{text}</span>
      {onDismiss && (
        <button onClick={onDismiss} aria-label="Dismiss"
          className="ml-1 shrink-0 text-[--text-muted] hover:text-[--text-primary] transition-colors cursor-pointer"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      )}
    </div>
  );
}
