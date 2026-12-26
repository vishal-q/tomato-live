import type { ReactNode } from 'react';

interface EmptyStateProps {
  icon?: ReactNode; title: string; description?: string; action?: ReactNode;
}
export function EmptyState({ icon, title, description, action }: EmptyStateProps) {
  return (
    <div className="flex flex-col items-center justify-center py-14 px-6 text-center animate-fade-in">
      {icon && (
        <div className="mb-4 flex h-14 w-14 items-center justify-center rounded-full bg-[--bg-surface-2] text-[--text-muted] theme-transition">
          {icon}
        </div>
      )}
      <h3 className="text-sm font-semibold text-[--text-primary]">{title}</h3>
      {description && (
        <p className="mt-1.5 max-w-xs text-sm text-[--text-muted] leading-relaxed">{description}</p>
      )}
      {action && <div className="mt-5">{action}</div>}
    </div>
  );
}

interface ErrorStateProps { title?: string; message: string; onRetry?: () => void; }
export function ErrorState({ title='Something went wrong', message, onRetry }: ErrorStateProps) {
  return (
    <div className="flex flex-col items-center justify-center py-12 px-6 text-center animate-fade-in">
      <div className="mb-4 flex h-12 w-12 items-center justify-center rounded-full bg-[#FEE2E2]">
        <svg className="h-6 w-6 text-[#DC2626]" fill="none" viewBox="0 0 24 24" stroke="currentColor">
          <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2}
            d="M12 9v3.75m-9.303 3.376c-.866 1.5.217 3.374 1.948 3.374h14.71c1.73 0 2.813-1.874 1.948-3.374L13.949 3.378c-.866-1.5-3.032-1.5-3.898 0L2.697 16.126zM12 15.75h.007v.008H12v-.008z"
          />
        </svg>
      </div>
      <h3 className="text-sm font-semibold text-[--text-primary]">{title}</h3>
      <p className="mt-1.5 max-w-sm text-sm text-[--text-muted]">{message}</p>
      {onRetry && (
        <button onClick={onRetry}
          className="mt-5 inline-flex items-center gap-1.5 rounded-[8px] border border-[--border-medium] bg-[--bg-surface] px-4 py-2 text-xs font-semibold text-[--text-primary] hover:border-[--text-primary] transition-colors cursor-pointer theme-transition"
        >
          Try again
        </button>
      )}
    </div>
  );
}
