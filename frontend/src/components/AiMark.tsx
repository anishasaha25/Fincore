import { useId, type SVGProps } from 'react';

/*
 * The Ask FinCore mark: FinCore's F, with a reply bubble where the bank mark has its dot.
 * Two forms share one drawing:
 * - AiMark: the logo tile, for the assistant's header.
 * - AiIcon: one colour (currentColor), for buttons, pills and inline labels.
 */

const F_TILE = 'M10 9h9M10 15.5h6M10 9v14';
const BUBBLE_TILE = 'M20.5 15.5h6a2.5 2.5 0 0 1 2.5 2.5v4a2.5 2.5 0 0 1-2.5 2.5h-.4v2.4l-2.6-2.4h-3a2.5 2.5 0 0 1-2.5-2.5v-4a2.5 2.5 0 0 1 2.5-2.5z';

/** The tile: ink square, background-coloured F, cobalt reply bubble. */
export function AiMark({ size = 32, ...rest }: { size?: number } & SVGProps<SVGSVGElement>) {
  return (
    <svg viewBox="0 0 32 32" width={size} height={size} aria-hidden="true" focusable="false" {...rest}>
      <rect width="32" height="32" rx="9" style={{ fill: 'var(--text)' }} />
      <path d={F_TILE} fill="none" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" style={{ stroke: 'var(--bg)' }} />
      <path d={BUBBLE_TILE} style={{ fill: 'var(--accent)' }} />
    </svg>
  );
}

// The glyph: one bubble with the F cut out of it, so it works on any background at 16–20px.
const BUBBLE_GLYPH = 'M16 3.5c7.2 0 12.5 4.6 12.5 10.6S23.2 24.7 16 24.7c-1.1 0-2.2-.1-3.2-.3L7.4 28.2l1.6-5.1C6.4 21 3.5 18.3 3.5 14.1 3.5 8.1 8.8 3.5 16 3.5z';
const F_GLYPH = 'M12.2 9.6h7.6M12.2 14.4h5M12.2 9.6v9.4';

/** One-colour glyph. Pass `label` when it stands alone and needs a name for screen readers. */
export function AiIcon({ size = 18, label, ...rest }: { size?: number; label?: string } & SVGProps<SVGSVGElement>) {
  // useId can contain characters a url(#…) reference can't hold, so keep letters and digits only.
  const id = `ai-f-${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  return (
    <svg viewBox="0 0 32 32" width={size} height={size} focusable="false"
      role={label ? 'img' : undefined} aria-label={label} aria-hidden={label ? undefined : true} {...rest}>
      <defs>
        <mask id={id} maskUnits="userSpaceOnUse" x="0" y="0" width="32" height="32">
          <rect width="32" height="32" fill="#fff" />
          <path d={F_GLYPH} fill="none" stroke="#000" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
        </mask>
      </defs>
      <path d={BUBBLE_GLYPH} fill="currentColor" mask={`url(#${id})`} />
    </svg>
  );
}
