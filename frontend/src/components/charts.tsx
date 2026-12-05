import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { dayShort, money } from '../lib/format';

/** Per-row trend in the market table: neutral line, end dot coloured by direction. */
export function Sparkline({ values, width = 96, height = 26 }: { values: number[]; width?: number; height?: number }) {
  if (values.length < 2) return <svg width={width} height={height} aria-hidden="true" />;
  const min = Math.min(...values), max = Math.max(...values), span = max - min || 1;
  const pts = values.map((v, i) => [(i / (values.length - 1)) * (width - 4) + 2, height - 3 - ((v - min) / span) * (height - 6)]);
  const up = values[values.length - 1] >= values[0];
  const last = pts[pts.length - 1];
  return (
    <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} aria-hidden="true">
      <polyline points={pts.map((p) => p.map((n) => n.toFixed(1)).join(',')).join(' ')} fill="none" stroke="var(--text-4)" strokeWidth="1.25" />
      <circle cx={last[0]} cy={last[1]} r="2" fill={up ? 'var(--settled)' : 'var(--flagged)'} />
    </svg>
  );
}

/** Measures the container so SVG units equal CSS pixels: text and strokes never scale. */
function useWidth(fallback = 720) {
  const ref = useRef<HTMLDivElement>(null);
  const [w, setW] = useState(fallback);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const ro = new ResizeObserver(([e]) => setW(Math.max(280, Math.round(e.contentRect.width))));
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  return [ref, w] as const;
}

type Series = { date: string; a: number; b?: number };

/**
 * Two-series line chart (value vs invested) with a hover readout.
 * Value: accent line over a soft gradient. Invested: dashed grey. The gap between them is P&L.
 */
export function LineChart({ data, height = 220, aLabel, bLabel }: { data: Series[]; height?: number; aLabel: string; bLabel?: string }) {
  const [hover, setHover] = useState<number | null>(null);
  const [box, W] = useWidth();
  const gid = `g${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  const H = height, P = { l: 0, r: 52, t: 10, b: 24 };
  const { min, max } = useMemo(() => {
    const all = data.flatMap((d) => (d.b !== undefined ? [d.a, d.b] : [d.a]));
    const lo = Math.min(...all), hi = Math.max(...all), pad = (hi - lo) * 0.08 || hi * 0.05 || 1;
    return { min: lo - pad, max: hi + pad };
  }, [data]);
  if (data.length < 2) return null;
  const x = (i: number) => P.l + (i / (data.length - 1)) * (W - P.l - P.r);
  const y = (v: number) => P.t + (1 - (v - min) / (max - min)) * (H - P.t - P.b);
  const line = (k: 'a' | 'b') => data.map((d, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(d[k] as number).toFixed(1)}`).join('');
  const ticks = [0, 0.5, 1].map((f) => min + f * (max - min));
  const h = hover ?? data.length - 1;
  const cur = data[h];
  const pnl = cur.b !== undefined ? cur.a - cur.b : 0;

  return (
    <div ref={box}>
      <div className="chart-tip" aria-live="polite">
        <span>{dayShort(cur.date)}</span>
        <span>{aLabel} <b>₹{money(cur.a, { whole: true })}</b></span>
        {cur.b !== undefined && <span>{bLabel} <b>₹{money(cur.b, { whole: true })}</b></span>}
        {cur.b !== undefined && <span>P&amp;L <b className={pnl >= 0 ? 'gain' : 'loss'}>{money(pnl, { sign: true, whole: true })}</b></span>}
      </div>
      <svg className="chart" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${aLabel} over ${data.length} days`}
        onMouseLeave={() => setHover(null)}
        onMouseMove={(e) => {
          const r = (e.currentTarget as SVGSVGElement).getBoundingClientRect();
          const px = ((e.clientX - r.left) / r.width) * W;
          setHover(Math.max(0, Math.min(data.length - 1, Math.round(((px - P.l) / (W - P.l - P.r)) * (data.length - 1)))));
        }}>
        {ticks.map((t, i) => (
          <g key={i}>
            <line className="grid-line" x1={P.l} x2={W - P.r} y1={y(t)} y2={y(t)} strokeDasharray={i === 0 ? undefined : '2 4'} />
            <text className="axis" x={W - P.r + 10} y={y(t) + 4}>{money(t / 1000, { whole: true })}k</text>
          </g>
        ))}
        {[0, Math.floor((data.length - 1) / 2), data.length - 1].map((i) => (
          <text key={i} className="axis" x={x(i)} y={H - 6} textAnchor={i === 0 ? 'start' : i === data.length - 1 ? 'end' : 'middle'}>{dayShort(data[i].date)}</text>
        ))}
        {data[0].b !== undefined && <path d={line('b')} fill="none" stroke="var(--text-4)" strokeWidth="1.25" strokeDasharray="3 4" />}
        <defs>
          <linearGradient id={gid} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="var(--accent-text)" stopOpacity="0.22" />
            <stop offset="100%" stopColor="var(--accent-text)" stopOpacity="0" />
          </linearGradient>
        </defs>
        <path d={`${line('a')}L${x(data.length - 1).toFixed(1)},${H - P.b}L${x(0).toFixed(1)},${H - P.b}Z`} fill={`url(#${gid})`} />
        <path d={line('a')} fill="none" stroke="var(--accent-text)" strokeWidth="1.75" strokeLinejoin="round" />
        <line x1={x(h)} x2={x(h)} y1={P.t} y2={H - P.b} stroke="var(--line-2)" />
        <circle cx={x(h)} cy={y(cur.a)} r="4" fill="var(--accent-text)" stroke="var(--surface)" strokeWidth="2" />
      </svg>
      <div className="legend"><span><i />{aLabel}</span>{bLabel && <span><i className="dash" />{bLabel}</span>}</div>
    </div>
  );
}

/** Allocation ring: one accent hue in lightness steps, hovered slice stays lit. */
const SHADES = ['var(--c1)', 'var(--c2)', 'var(--c3)', 'var(--c4)', 'var(--c5)', 'var(--c6)', 'var(--c7)'];

export function Ring({ slices }: { slices: { label: string; value: number; pct: number }[] }) {
  const [on, setOn] = useState<number | null>(null);
  const total = slices.reduce((s, x) => s + x.value, 0) || 1;
  const R = 60, C = 2 * Math.PI * R;
  let acc = 0;
  return (
    <div className="ring-wrap">
      <svg viewBox="0 0 150 150" width="150" height="150" role="img" aria-label="Allocation by sector">
        <circle cx="75" cy="75" r={R} fill="none" stroke="var(--fill)" strokeWidth="16" />
        {slices.map((s, i) => {
          const len = (s.value / total) * C;
          const el = (
            <circle key={s.label} cx="75" cy="75" r={R} fill="none" strokeWidth={on === i ? 20 : 16}
              stroke={on === null || on === i ? SHADES[i % SHADES.length] : 'var(--c-off)'}
              strokeDasharray={`${Math.max(len - 1.5, 0.5)} ${C}`} strokeDashoffset={-acc} transform="rotate(-90 75 75)"
              onMouseEnter={() => setOn(i)} onMouseLeave={() => setOn(null)} style={{ transition: 'stroke 150ms, stroke-width 150ms' }} />
          );
          acc += len;
          return el;
        })}
        <text x="75" y="77" textAnchor="middle" fill="var(--text)" fontSize="22" fontWeight="450">{on === null ? slices.length : `${slices[on].pct}%`}</text>
        <text x="75" y="95" textAnchor="middle" fill="var(--text-4)" fontSize="12">{on === null ? 'sectors' : slices[on].label}</text>
      </svg>
      <ul className="ring-list">
        {slices.map((s, i) => (
          <li key={s.label} className={on === i ? 'on' : ''} onMouseEnter={() => setOn(i)} onMouseLeave={() => setOn(null)}>
            <i style={{ background: SHADES[i % SHADES.length] }} />
            <span>{s.label}</span>
            <span className="num muted">{s.pct}%</span>
          </li>
        ))}
      </ul>
    </div>
  );
}

/** Daily volume bars with failed counts marked in red. */
export function Bars({ days }: { days: { day: string; volume: number; count: number; failed: number }[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const [box, W] = useWidth();
  const H = 180, P = { l: 4, r: 4, t: 8, b: 22 };
  const max = Math.max(...days.map((d) => d.volume), 1);
  const bw = (W - P.l - P.r) / days.length;
  const h = hover ?? days.length - 1;
  return (
    <div ref={box}>
      <div className="chart-tip" aria-live="polite">
        <span>{dayShort(days[h].day)}</span>
        <span>Volume <b>₹{money(days[h].volume, { whole: true })}</b></span>
        <span>Transactions <b>{days[h].count}</b></span>
        <span>Failed <b className={days[h].failed ? 'loss' : ''}>{days[h].failed}</b></span>
      </div>
      <svg className="chart" viewBox={`0 0 ${W} ${H}`} role="img" aria-label="Settled volume, last 14 days" onMouseLeave={() => setHover(null)}>
        {days.map((d, i) => {
          const bh = (d.volume / max) * (H - P.t - P.b);
          return (
            <g key={d.day} onMouseEnter={() => setHover(i)}>
              <rect x={P.l + i * bw} y={P.t} width={bw} height={H - P.t - P.b} fill="transparent" />
              <rect x={P.l + i * bw + bw * 0.18} y={H - P.b - bh} width={bw * 0.64} height={Math.max(bh, d.count ? 2 : 0)} rx="3"
                fill={hover === i ? 'var(--accent-text)' : 'var(--bar)'} />
              {d.failed > 0 && <circle cx={P.l + i * bw + bw / 2} cy={H - P.b - bh - 7} r="3" fill="var(--flagged)" />}
              {(i % 2 === 1 || i === days.length - 1) && (
                <text className="axis" x={P.l + i * bw + bw / 2} y={H - 6} textAnchor="middle">{dayShort(d.day)}</text>
              )}
            </g>
          );
        })}
      </svg>
    </div>
  );
}
