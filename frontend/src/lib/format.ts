const inr = new Intl.NumberFormat('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const inr0 = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 0 });
const qty = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 6 });

/** 4,82,310.55 with a true minus sign (U+2212). */
export function money(v: number | string, opts: { sign?: boolean; whole?: boolean } = {}): string {
  const n = typeof v === 'string' ? Number(v) : v;
  const body = (opts.whole ? inr0 : inr).format(Math.abs(n));
  const prefix = n < 0 ? '−' : opts.sign && n > 0 ? '+' : '';
  return prefix + body;
}

export const quantity = (v: number | string) => qty.format(Number(v));

export function pct(v: number | string, sign = true): string {
  const n = Number(v);
  return `${n < 0 ? '−' : sign && n > 0 ? '+' : ''}${Math.abs(n).toFixed(2)}%`;
}

const dt = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false, timeZone: 'Asia/Kolkata' });
const d = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'Asia/Kolkata' });
const dShort = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', timeZone: 'Asia/Kolkata' });
const t = new Intl.DateTimeFormat('en-IN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false, timeZone: 'Asia/Kolkata' });

export const dateTime = (s: string) => dt.format(new Date(s));
export const date = (s: string) => d.format(new Date(s));
export const dayShort = (s: string) => dShort.format(new Date(s.length === 10 ? s + 'T12:00:00+05:30' : s));
export const time = (s: string) => t.format(new Date(s));

export function ago(s: string): string {
  const mins = Math.round((Date.now() - new Date(s).getTime()) / 60000);
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins} min ago`;
  const h = Math.round(mins / 60);
  if (h < 24) return `${h} h ago`;
  return `${Math.round(h / 24)} d ago`;
}

export const maskAccount = (n: string) => (n.startsWith('SYS') ? n : `··${n.slice(-4)}`);

export const tone = (n: number) => (n > 0 ? 'gain' : n < 0 ? 'loss' : '');

export const titleCase = (s: string) => s.charAt(0) + s.slice(1).toLowerCase().replace(/_/g, ' ');
