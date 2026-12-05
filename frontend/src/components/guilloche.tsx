import { useMemo } from 'react';

/**
 * Per-account seals. Banknotes carry guilloche rosettes: interlaced line work that is cheap
 * to print and hard to copy. Each FinCore account gets its own, derived from its account
 * number, so it is the same on every screen and every visit and recognisable at a glance.
 */

function hash(s: string) {
  let h = 2166136261;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

function rng(seed: string) {
  let a = hash(seed) || 1;
  return () => {
    a ^= a << 13; a ^= a >>> 17; a ^= a << 5;
    return ((a >>> 0) % 100000) / 100000;
  };
}

const f = (n: number) => n.toFixed(1);

/** A rosette: layered epitrochoids, as on a banknote's seal. The per-account mark. */
export function Rosette({ seed, size = 28, className, layers = 6 }: { seed: string; size?: number; className?: string; layers?: number }) {
  const paths = useMemo(() => {
    const r = rng(`rosette:${seed}`);
    const lobes = 9 + Math.floor(r() * 10);   // 9 to 18 lobes
    const depth = 0.18 + r() * 0.22;          // how far the lobes cut in
    const twist = r() * Math.PI;
    const out: string[] = [];
    for (let l = 0; l < layers; l++) {
      // Each layer is a little smaller and turned a little further: the offset is what interlaces.
      const base = 47 - l * (22 / layers);
      const rot = twist + (l / layers) * Math.PI * 2;
      let d = '';
      for (let i = 0; i <= 720; i++) {
        const t = (i / 720) * Math.PI * 2;
        const rad = base * (1 - depth + depth * Math.cos(lobes * t + rot));
        d += `${i ? 'L' : 'M'}${f(50 + rad * Math.cos(t))},${f(50 + rad * Math.sin(t))}`;
      }
      out.push(d + 'Z');
    }
    return out;
  }, [seed, layers]);
  return (
    <svg className={`rosette ${className ?? ''}`} viewBox="0 0 100 100" width={size} height={size} aria-hidden="true">
      {paths.map((d, i) => <path key={i} d={d} />)}
    </svg>
  );
}
