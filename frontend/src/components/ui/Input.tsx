import type { InputHTMLAttributes, ReactNode, TextareaHTMLAttributes } from 'react';

const baseInput =
  'w-full rounded-[9px] border bg-[--bg-surface] px-3 py-2.5 text-sm text-[--text-primary] ' +
  'placeholder:text-[--text-faint] transition-colors duration-150 outline-none theme-transition ' +
  'focus:border-[--text-primary] focus:ring-2 focus:ring-[--text-primary]/8 ' +
  'disabled:opacity-50 disabled:cursor-not-allowed ';

interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  label?: string; error?: string; hint?: string;
  iconLeft?: ReactNode; iconRight?: ReactNode;
}
export function Input({ label, error, hint, iconLeft, iconRight, className='', id, ...props }: InputProps) {
  const inputId = id ?? label?.toLowerCase().replace(/\s+/g,'-');
  return (
    <div className="space-y-1.5">
      {label && <label htmlFor={inputId} className="block text-xs font-semibold text-[--text-secondary]">{label}</label>}
      <div className="relative">
        {iconLeft && <span className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-[--text-muted]">{iconLeft}</span>}
        <input id={inputId} {...props}
          className={[baseInput, error ? 'border-[#DC2626]' : 'border-[--border-medium]', iconLeft?'pl-9':'', iconRight?'pr-9':'', className].filter(Boolean).join(' ')}
        />
        {iconRight && <span className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 text-[--text-muted]">{iconRight}</span>}
      </div>
      {error && <p className="text-[11px] text-[#DC2626]">{error}</p>}
      {hint && !error && <p className="text-[11px] text-[--text-muted]">{hint}</p>}
    </div>
  );
}

interface TextareaProps extends TextareaHTMLAttributes<HTMLTextAreaElement> {
  label?: string; error?: string;
}
export function Textarea({ label, error, className='', id, ...props }: TextareaProps) {
  const inputId = id ?? label?.toLowerCase().replace(/\s+/g,'-');
  return (
    <div className="space-y-1.5">
      {label && <label htmlFor={inputId} className="block text-xs font-semibold text-[--text-secondary]">{label}</label>}
      <textarea id={inputId} {...props}
        className={[baseInput,'resize-none', error?'border-[#DC2626]':'border-[--border-medium]', className].filter(Boolean).join(' ')}
      />
      {error && <p className="text-[11px] text-[#DC2626]">{error}</p>}
    </div>
  );
}
