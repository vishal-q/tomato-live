import { Moon, Sun } from 'lucide-react';
import { useTheme } from '../../theme';

interface ThemeToggleProps { size?: 'sm' | 'md'; }

export function ThemeToggle({ size = 'md' }: ThemeToggleProps) {
  const { isDark, toggle } = useTheme();

  return (
    <button
      onClick={toggle}
      aria-label={isDark ? 'Switch to light mode' : 'Switch to dark mode'}
      title={isDark ? 'Light mode' : 'Dark mode'}
      className={[
        'relative flex items-center justify-center rounded-full border',
        'transition-all duration-300 cursor-pointer overflow-hidden',
        'border-[--border-medium] bg-[--bg-surface-2] hover:bg-[--bg-surface-3] theme-transition',
        size === 'sm' ? 'h-8 w-8' : 'h-9 w-9',
      ].join(' ')}
    >
      <span
        className="absolute inset-0 flex items-center justify-center transition-all duration-300"
        style={{ opacity: isDark ? 0 : 1, transform: isDark ? 'rotate(-90deg) scale(0.5)' : 'rotate(0deg) scale(1)' }}
      >
        <Sun className={size === 'sm' ? 'h-3.5 w-3.5' : 'h-4 w-4'} style={{ color: '#D97706' }} />
      </span>
      <span
        className="absolute inset-0 flex items-center justify-center transition-all duration-300"
        style={{ opacity: isDark ? 1 : 0, transform: isDark ? 'rotate(0deg) scale(1)' : 'rotate(90deg) scale(0.5)' }}
      >
        <Moon className={size === 'sm' ? 'h-3.5 w-3.5' : 'h-4 w-4'} style={{ color: '#93C5FD' }} />
      </span>
    </button>
  );
}
