import { AlertCircle, ArrowRight, CheckCircle2, Info, Inbox, KeyRound, X } from 'lucide-react';
import { AiIcon } from './AiMark';
import { createContext, useCallback, useContext, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import type { PaymentStatus, StatusChange } from '../api/types';
import { money, time, titleCase } from '../lib/format';

/** Makes a clickable table row operable from the keyboard (Tab to it, Enter or Space to open). */
export function activate(e: React.KeyboardEvent<HTMLElement>) {
  if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault();
    e.currentTarget.click();
  }
}

export function Money({ v, sign, colour, whole }: { v: number | string; sign?: boolean; colour?: boolean; whole?: boolean }) {
  const n = Number(v);
  const cls = colour ? (n > 0 ? 'gain' : n < 0 ? 'loss' : '') : '';
  const s = n < 0 ? '\u2212' : sign && n > 0 ? '+' : '';
  const body = money(Math.abs(n), { whole });
  const dot = body.lastIndexOf('.');
  return (
    <span className={cls}>
      {s}<span className="cur">₹</span>
      {dot < 0 ? body : <>{body.slice(0, dot)}<span className="cents">{body.slice(dot)}</span></>}
    </span>
  );
}

type Tone = 'settled' | 'pending' | 'flagged' | 'neutral';
const TONES: Record<string, Tone> = {
  SUCCESS: 'settled', SETTLED: 'settled', FILLED: 'settled', ACTIVE: 'settled', APPROVED: 'settled', CLEARED: 'settled', EXACT: 'settled',
  INITIATED: 'pending', VALIDATED: 'pending', PROCESSING: 'pending', PENDING: 'pending', IN_REVIEW: 'pending', OPEN: 'pending', FUZZY: 'pending', MEDIUM: 'pending',
  FAILED: 'flagged', REJECTED: 'flagged', SUSPENDED: 'flagged', CONFIRMED: 'flagged', UNMATCHED: 'flagged', DUPLICATE: 'flagged', HIGH: 'flagged', FROZEN: 'flagged',
  REVERSED: 'neutral', LOW: 'neutral', CLOSED: 'neutral',
};
const LABELS: Record<string, string> = { SUCCESS: 'Settled', IN_REVIEW: 'In review', OPEN: 'Open' };

export const toneOf = (s: string): Tone => TONES[s] ?? 'neutral';
export const labelOf = (s: string) => LABELS[s] ?? titleCase(s);

export function Pill({ s, label }: { s: string; label?: string }) {
  return <span className={`pill ${toneOf(s)}`}>{label ?? labelOf(s)}</span>;
}

/**
 * Payment track: Initiated, Validated, Processing, Settled|Failed, Reversed.
 * Past steps are muted, the current step carries its state colour.
 */
const STEPS: PaymentStatus[] = ['INITIATED', 'VALIDATED', 'PROCESSING', 'SUCCESS', 'REVERSED'];

function trackSegments(status: PaymentStatus, history?: StatusChange[]): string[] {
  if (status === 'FAILED') {
    const failedFrom = history?.find((h) => h.toStatus === 'FAILED')?.fromStatus as PaymentStatus | undefined;
    const reached = failedFrom ? STEPS.indexOf(failedFrom) : 2;
    return STEPS.map((_, i) => (i <= reached ? 'done' : i === reached + 1 ? 'flagged' : ''));
  }
  const at = STEPS.indexOf(status);
  return STEPS.map((_, i) => {
    if (i > at) return '';
    if (i < at) return 'done';
    return status === 'SUCCESS' ? 'settled' : status === 'REVERSED' ? 'neutral' : 'pending';
  });
}

export function Track({ status, failureCode }: { status: PaymentStatus; failureCode?: string }) {
  const segs = trackSegments(status);
  const label = status === 'FAILED' && failureCode ? `Failed · ${titleCase(failureCode)}` : labelOf(status);
  return (
    <span className="track-cell" title={label}>
      <span className="track" aria-hidden="true">{segs.map((c, i) => <i key={i} className={c} />)}</span>
      <span className={`lbl ${status === 'FAILED' ? 'loss' : status === 'SUCCESS' ? '' : 'muted'}`}>{label}</span>
    </span>
  );
}

/** Expanded track with timestamps from transaction_status_history. */
export function Timeline({ status, history, failureCode }: { status: PaymentStatus; history: StatusChange[]; failureCode?: string }) {
  const segs = trackSegments(status, history);
  const reached = new Map(history.map((h) => [h.toStatus, h]));
  return (
    <ol className="timeline">
      {STEPS.map((s, i) => {
        const failedHere = segs[i] === 'flagged';
        const h = failedHere ? reached.get('FAILED') : reached.get(s);
        const name = failedHere ? `Failed${failureCode ? ` · ${titleCase(failureCode)}` : ''}` : s === 'SUCCESS' ? 'Settled' : titleCase(s);
        const dot = failedHere ? 'flagged' : h ? (s === 'SUCCESS' ? 'settled' : s === 'REVERSED' ? 'neutral' : 'done') : 'future';
        if (s === 'REVERSED' && !h) return null;
        return (
          <li key={s}>
            <span className={`dot ${dot}`} />
            <span className={h ? '' : 'faint'}>{name}{h?.note ? <span className="cell-sub"> · {h.note}</span> : null}</span>
            <span className="t">{h ? time(h.at) : ''}</span>
          </li>
        );
      })}
    </ol>
  );
}

export function SkeletonRows({ rows = 5, cols = 4 }: { rows?: number; cols?: number }) {
  return (
    <>
      {Array.from({ length: rows }, (_, r) => (
        <tr key={r}>{Array.from({ length: cols }, (_, c) => <td key={c}><span className="skel" style={{ width: `${40 + ((r * 7 + c * 13) % 50)}%` }} /></td>)}</tr>
      ))}
    </>
  );
}

export function Skeleton({ h = 12, w = '100%' }: { h?: number; w?: string | number }) {
  return <span className="skel" style={{ height: h, width: w }} />;
}

export function Empty({ title, children, action }: { title: string; children?: ReactNode; action?: ReactNode }) {
  return (
    <div className="empty">
      <Inbox aria-hidden="true" />
      <strong>{title}</strong>
      {children && <span>{children}</span>}
      {action}
    </div>
  );
}

export function Note({ kind, children }: { kind: 'error' | 'success' | 'info' | 'warn'; children: ReactNode }) {
  const Icon = kind === 'success' ? CheckCircle2 : kind === 'info' ? Info : AlertCircle;
  return <div className={`note ${kind}`} role={kind === 'error' ? 'alert' : 'status'}><Icon aria-hidden="true" /><div>{children}</div></div>;
}

export function ErrorNote({ error, retry }: { error: Error | null; retry?: () => void }) {
  if (!error) return null;
  return (
    <Note kind="error">
      {error.message}{' '}
      {retry && <button className="btn small ghost" onClick={retry}>Try again</button>}
    </Note>
  );
}

export function IdemKey({ value }: { value: string }) {
  return (
    <span className="idem" title="Sent as the Idempotency-Key header. Retrying with the same key cannot move money twice.">
      <KeyRound aria-hidden="true" /> Request key <span className="mono">{value.slice(0, 8)}</span>
    </span>
  );
}

/**
 * Modal on a native <dialog> with showModal(): the browser traps focus and restores it on close.
 * Escape and a click on the backdrop both ask the owner to close, so the card can animate out
 * before the dialog is actually closed.
 */
export function Modal({ open, onClose, title, description, icon, tone = 'primary', wide, media, children, footer }: {
  open: boolean; onClose: () => void; title: ReactNode; description?: ReactNode; icon?: ReactNode;
  tone?: 'primary' | 'danger' | 'ok'; wide?: boolean; media?: string; children?: ReactNode; footer?: ReactNode;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const [closing, setClosing] = useState(false);
  const id = useId();
  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    if (open && !d.open) {
      setClosing(false);
      d.showModal();
      // showModal focuses the first control (the close button); hand focus to the one the dialog names instead.
      d.querySelector<HTMLElement>('[data-autofocus]')?.focus();
    }
    if (!open && d.open) {
      setClosing(true);
      const t = window.setTimeout(() => { d.close(); setClosing(false); }, 170);
      return () => window.clearTimeout(t);
    }
  }, [open]);
  const close = <button type="button" className="btn ghost icon modal-x" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>;
  const head = (
    <div className={`modal-head ${icon ? '' : 'no-icon'}`}>
      {icon && <span className={`modal-icon ${tone}`} aria-hidden="true">{icon}</span>}
      <div>
        <h2 id={`${id}-t`}>{title}</h2>
        {description && <p>{description}</p>}
      </div>
      {!media && close}
    </div>
  );
  return (
    <dialog
      ref={ref}
      className={`modal ${media ? 'has-media' : ''} ${closing ? 'closing' : ''} ${wide ? 'wide' : ''}`}
      aria-labelledby={`${id}-t`}
      onCancel={(e) => { e.preventDefault(); onClose(); }}
      onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}
    >
      {media ? (
        <div className="modal-media">
          <img src={media} alt="" />
          {head}
          {close}
        </div>
      ) : head}
      {children && <div className="modal-body">{children}</div>}
      {footer && <div className="modal-foot">{footer}</div>}
    </dialog>
  );
}

/** A stable hue per name, so a person's initials are the same colour on every screen. */
export function hueOf(name: string) {
  let h = 0;
  for (let i = 0; i < name.length; i++) h = (h * 31 + name.charCodeAt(i)) % 360;
  return h;
}

export function Avatar({ name, size = 32, dot }: { name: string; size?: number; dot?: boolean }) {
  const initials = name.replace(/[^\p{L} ]/gu, ' ').split(/\s+/).filter(Boolean).map((w) => w[0]).slice(0, 2).join('').toUpperCase();
  return (
    <span className="av" aria-hidden="true" style={{ '--h': hueOf(name), width: size, height: size, fontSize: Math.round(size * 0.36) } as React.CSSProperties}>
      {initials}
      {dot && <i className="av-dot" />}
    </span>
  );
}

/* Dialog building blocks. A decision dialog leads with what is being decided (an amount, a
   person), then says what will happen. Rows read like a receipt: hairlines, no boxes. */

export function DialogAmount({ label, v, tone }: { label: string; v: number | string; tone?: 'gain' | 'loss' }) {
  return (
    <div className="dlg-amount">
      <span>{label}</span>
      <strong className={tone ?? ''}><Money v={v} /></strong>
    </div>
  );
}

export function DialogRoute({ from, to }: { from: ReactNode; to: ReactNode }) {
  return (
    <div className="dlg-route">
      <div><span>From</span><b>{from}</b></div>
      <ArrowRight aria-hidden="true" />
      <div><span>To</span><b>{to}</b></div>
    </div>
  );
}

export function DialogSubject({ name, meta }: { name: string; meta?: ReactNode }) {
  return (
    <div className="dlg-subject">
      <Avatar name={name} size={40} />
      <div><b>{name}</b>{meta && <span>{meta}</span>}</div>
    </div>
  );
}

export function DialogRows({ rows }: { rows: [ReactNode, ReactNode][] }) {
  return (
    <dl className="dlg-rows">
      {rows.map(([k, v], i) => <div key={i}><dt>{k}</dt><dd>{v}</dd></div>)}
    </dl>
  );
}

/** A decision that moves money or can't be undone. */
export function Confirm({ open, title, description, children, confirmLabel, tone = 'primary', busy, onConfirm, onClose, aside }: {
  open: boolean; title: string; description?: ReactNode; children: ReactNode; confirmLabel: string; tone?: 'primary' | 'danger' | 'ok'; aside?: ReactNode;
  busy?: boolean; onConfirm: () => void; onClose: () => void;
}) {
  return (
    <Modal
      open={open}
      onClose={() => { if (!busy) onClose(); }}
      title={title}
      description={description}
      tone={tone}
      footer={
        <>
          {aside && <div className="modal-aside">{aside}</div>}
          {/* A destructive decision starts on Cancel, so a stray Enter can't make it. */}
          <button className="btn ghost" onClick={onClose} disabled={busy} data-autofocus={tone === 'danger' ? '' : undefined}>Cancel</button>
          <button className={`btn ${tone === 'primary' ? 'primary' : `solid ${tone}`}`} onClick={onConfirm} disabled={busy} data-autofocus={tone === 'danger' ? undefined : ''}>{busy ? 'Working…' : confirmLabel}</button>
        </>
      }
    >
      {children}
    </Modal>
  );
}

type ToastMsg = { id: number; kind: 'success' | 'error' | 'info'; text: string };
const ToastCtx = createContext<(kind: ToastMsg['kind'], text: string) => void>(() => {});

export function ToastProvider({ children }: { children: ReactNode }) {
  const [msg, setMsg] = useState<ToastMsg | null>(null);
  const push = useCallback((kind: ToastMsg['kind'], text: string) => setMsg({ id: Date.now(), kind, text }), []);
  useEffect(() => {
    if (!msg) return;
    const id = window.setTimeout(() => setMsg(null), 4500);
    return () => window.clearTimeout(id);
  }, [msg]);
  const Icon = msg?.kind === 'success' ? CheckCircle2 : msg?.kind === 'error' ? AlertCircle : Info;
  return (
    <ToastCtx.Provider value={push}>
      {children}
      <div aria-live="polite">
        {msg && (
          <div className="toast" key={msg.id}>
            <Icon aria-hidden="true" className={msg.kind === 'success' ? 'gain' : msg.kind === 'error' ? 'loss' : 'muted'} />
            <span>{msg.text}</span>
          </div>
        )}
      </div>
    </ToastCtx.Provider>
  );
}

export const useToast = () => useContext(ToastCtx);

/** A transaction's category: a tinted dot per category, and a spark when a model chose it. */
export function CategoryTag({ category, source }: { category?: string; source?: string }) {
  if (!category) return null;
  return (
    <span className="cat" style={{ '--h': hueOf(category) } as React.CSSProperties} title={source === 'AI' ? 'Categorised by AI' : undefined}>
      <i aria-hidden="true" />{category}{source === 'AI' && <AiIcon size={12} label="by AI" />}
    </span>
  );
}
