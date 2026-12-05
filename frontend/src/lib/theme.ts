import { useCallback, useState } from 'react';

export type Theme = 'dark' | 'light';
const KEY = 'fc.theme';

export const currentTheme = (): Theme => (document.documentElement.dataset.theme === 'light' ? 'light' : 'dark');

type ViewTransitionDoc = Document & { startViewTransition?: (cb: () => void) => { ready: Promise<void> } };

/**
 * Switches theme. Where the browser supports view transitions, the new theme spreads out
 * in a circle from the control that was pressed; otherwise it swaps instantly.
 */
export function applyTheme(next: Theme, origin?: { x: number; y: number }) {
  const set = () => {
    document.documentElement.dataset.theme = next;
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', next === 'dark' ? '#0D0E13' : '#F5F6F9');
    try { localStorage.setItem(KEY, next); } catch { /* private mode: theme still applies for this visit */ }
  };
  const doc = document as ViewTransitionDoc;
  const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (!doc.startViewTransition || still || !origin) { set(); return; }
  const t = doc.startViewTransition(set);
  t.ready.then(() => {
    const r = Math.hypot(Math.max(origin.x, innerWidth - origin.x), Math.max(origin.y, innerHeight - origin.y));
    document.documentElement.animate(
      { clipPath: [`circle(0px at ${origin.x}px ${origin.y}px)`, `circle(${r}px at ${origin.x}px ${origin.y}px)`] },
      { duration: 620, easing: 'cubic-bezier(0.2, 0.8, 0.2, 1)', pseudoElement: '::view-transition-new(root)' },
    );
  }).catch(() => {});
}

export function useTheme() {
  const [theme, setTheme] = useState<Theme>(currentTheme);
  const toggle = useCallback((e?: React.MouseEvent) => {
    const next: Theme = currentTheme() === 'dark' ? 'light' : 'dark';
    const origin = e ? { x: e.clientX, y: e.clientY } : undefined;
    applyTheme(next, origin);
    setTheme(next);
  }, []);
  return { theme, toggle };
}
