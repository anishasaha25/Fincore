import {
  ArrowLeftRight, ArrowUp, ArrowUpRight, Check, ChartPie, Copy, House, Landmark, LineChart, PanelLeft, Pencil, Plus,
  ReceiptText, RotateCw, Trash2, X,
} from 'lucide-react';
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ComponentType, type ReactNode } from 'react';
import { useNavigate } from 'react-router-dom';
import { ApiError, get, post } from '../api/client';
import type { Account, AssistantReply, AssistantStatus, Instrument, Portfolio, Spending, TransferDraft } from '../api/types';
import { useAuth } from '../auth/auth';
import { maskAccount, pct } from '../lib/format';
import { useApi } from '../lib/useApi';
import { AiMark } from './AiMark';
import { Avatar, Money } from './ui';

/* ---------------------------------------------------------------- data shapes */
type Icon = ComponentType<{ 'aria-hidden'?: boolean | 'true' }>;
type CardKind = 'transfer' | 'holding' | 'account' | 'category';
/**
 * A result card: a snapshot of the customer's data taken when the answer arrived. The picture
 * at the top is always a figure drawn from that data (a price line, a share of the whole),
 * never decoration.
 */
type Card = {
  kind: CardKind; key: string; title: string; value: number; meta: string;
  share?: number; shareOf?: string; series?: number[]; to?: string; draft?: TransferDraft;
};
type Msg = { role: 'user' | 'assistant'; content: string; draft?: TransferDraft; suggestions?: string[]; cards?: Card[] };
type Chat = { id: string; title: string; msgs: Msg[]; at: number };
type Failure = { message: string; retry: boolean };

const STARTERS = [
  'How much did I spend in the last 30 days, and on what?',
  'How is my portfolio doing today?',
  'What are my account balances?',
  'Send ₹500 to Biswanath for dinner',
];

/** Quick-action chips under the composer: they start a question, the person finishes it. */
const CHIPS: { icon: Icon; label: string; text: string }[] = [
  { icon: ChartPie, label: 'Spending', text: 'Where did my money go in the last 30 days?' },
  { icon: LineChart, label: 'Portfolio', text: 'How is my portfolio doing today?' },
  { icon: ArrowLeftRight, label: 'Send money', text: 'Send ₹ to ' },
];

const LINKS: { icon: Icon; label: string; to: string }[] = [
  { icon: House, label: 'Home', to: '/' },
  { icon: ReceiptText, label: 'Payments', to: '/payments' },
  { icon: LineChart, label: 'Portfolio', to: '/invest' },
  { icon: ArrowLeftRight, label: 'Send money', to: '/transfer' },
];

/** The keyboard shortcut as this platform writes it. */
export const ASK_SHORTCUT = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘K' : 'Ctrl K';

/* ---------------------------------------------------------------- open it from anywhere */
const Ctx = createContext<(question?: string) => void>(() => {});
export const useAssistant = () => useContext(Ctx);

export function AssistantProvider({ enabled, children }: { enabled: boolean; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const [seed, setSeed] = useState<string | undefined>();
  const show = useCallback((q?: string) => { setSeed(q); setOpen(true); }, []);

  // ⌘K / Ctrl+K toggles the assistant.
  useEffect(() => {
    if (!enabled) return;
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); setOpen((o) => !o); }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [enabled]);

  return (
    <Ctx.Provider value={enabled ? show : () => {}}>
      {children}
      {enabled && <AssistantWindow open={open} seed={seed} onSeedUsed={() => setSeed(undefined)} onClose={() => setOpen(false)} />}
    </Ctx.Provider>
  );
}

/* ---------------------------------------------------------------- conversations, kept for the browser session */
const newId = (): string => crypto.randomUUID();
const titleFrom = (q: string) => { const t = q.trim().replace(/\s+/g, ' '); return t.length > 48 ? `${t.slice(0, 46).trimEnd()}…` : t; };
function loadChats(key: string): Chat[] {
  try { return JSON.parse(sessionStorage.getItem(key) ?? '[]') as Chat[]; } catch { return []; }
}

/* ---------------------------------------------------------------- result cards */
const SPEND = /spen[dt]|categor|expense|where did|money go|shopping|food|bills?\b|budget/i;
const INVEST = /portfolio|stock|shares?\b|holding|invest|market|equity|p&l|gain|loss/i;
const ACCOUNTS = /balance|account|savings|current|how much (do|have) i/i;

async function cardsFor(q: string, draft?: TransferDraft): Promise<Card[]> {
  const cards: Card[] = [];
  if (draft) {
    cards.push({
      kind: 'transfer', key: 'draft', title: draft.toLabel, value: draft.amount,
      meta: `From ${draft.fromLabel}${draft.reference ? ` · “${draft.reference}”` : ''}`, draft,
    });
    return cards;
  }
  try {
    if (SPEND.test(q)) {
      const s = await get<Spending>('/api/insights/spending?days=30');
      for (const c of s.categories.slice(0, 6)) {
        const vs = c.previous > 0 ? ` · ${pct(((c.amount - c.previous) / c.previous) * 100)} vs previous 30 days` : '';
        cards.push({
          kind: 'category', key: c.category, title: c.category, value: c.amount, share: s.spent > 0 ? (c.amount / s.spent) * 100 : 0,
          shareOf: 'of spending', meta: `${c.count} payment${c.count === 1 ? '' : 's'}${vs}`, to: '/payments',
        });
      }
    } else if (INVEST.test(q)) {
      const [p, market] = await Promise.all([get<Portfolio>('/api/invest/portfolio'), get<Instrument[]>('/api/market/instruments').catch(() => [] as Instrument[])]);
      const closes = new Map(market.map((m) => [m.symbol, m.closes]));
      for (const h of [...p.holdings].sort((a, b) => b.marketValue - a.marketValue).slice(0, 6)) {
        cards.push({
          kind: 'holding', key: h.symbol, title: h.name, value: h.marketValue, series: closes.get(h.symbol),
          meta: `${h.symbol} · ${h.quantity} shares · ${pct(h.unrealizedPct)}`, to: '/invest',
        });
      }
    } else if (ACCOUNTS.test(q)) {
      const accounts = await get<Account[]>('/api/accounts');
      const total = accounts.reduce((n, a) => n + Number(a.balance), 0);
      for (const a of accounts.slice(0, 6)) {
        const name = a.kind === 'SAVINGS' ? 'Savings' : 'Current';
        cards.push({
          kind: 'account', key: String(a.id), title: name, value: a.balance, share: total > 0 ? (Number(a.balance) / total) * 100 : 0,
          shareOf: 'of your cash', meta: `${maskAccount(a.number)} · ${a.currency} · ${a.status.toLowerCase()}`, to: `/accounts/${a.id}`,
        });
      }
    }
  } catch { /* cards are extra: the answer stands without them */ }
  return cards;
}

const FOOT: Record<CardKind, { icon: Icon; label: string }> = {
  transfer: { icon: ArrowLeftRight, label: 'Review transfer' },
  holding: { icon: LineChart, label: 'Portfolio' },
  account: { icon: Landmark, label: 'Account' },
  category: { icon: ReceiptText, label: 'Payments' },
};

/** A price line: the instrument's recent closes, scaled to fill the picture. */
function PriceLine({ values }: { values: number[] }) {
  const w = 260, h = 110;
  const lo = Math.min(...values), hi = Math.max(...values), span = hi - lo || 1;
  const pad = 18;
  const pts = values.map((v, i) => [pad + (i / (values.length - 1)) * (w - pad * 2), h - ((v - lo) / span) * (h - 16) - 8] as const);
  const line = pts.map(([x, y], i) => `${i ? 'L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`).join('');
  const [ex, ey] = pts[pts.length - 1];
  return (
    <svg className="rc-line" viewBox={`0 0 ${w} ${h}`} preserveAspectRatio="none">
      <path d={`${line}L${w - pad} ${h}L${pad} ${h}Z`} className="rc-line-area" />
      <path d={line} className="rc-line-stroke" vectorEffect="non-scaling-stroke" />
      <circle cx={ex} cy={ey} r="3.5" className="rc-line-dot" />
    </svg>
  );
}

/** A share of the whole, as a ring with the figure inside. */
function ShareRing({ value, of }: { value: number; of?: string }) {
  const r = 46, c = 2 * Math.PI * r;
  return (
    <span className="rc-ring">
      <svg viewBox="0 0 112 112">
        <circle cx="56" cy="56" r={r} className="rc-ring-track" />
        <circle cx="56" cy="56" r={r} className="rc-ring-arc" strokeDasharray={`${(Math.max(1, value) / 100) * c} ${c}`} />
      </svg>
      <span className="rc-ring-n">{Math.round(value)}<small>%</small></span>
      {of && <span className="rc-ring-of">{of}</span>}
    </span>
  );
}

function ResultCard({ c, onOpen }: { c: Card; onOpen: (c: Card) => void }) {
  const Foot = FOOT[c.kind];
  return (
    <button type="button" className={`rc rc-${c.kind}`} onClick={() => onOpen(c)}>
      <span className="rc-art" aria-hidden="true">
        {c.kind === 'transfer' && c.draft ? (
          <span className="rc-amount"><Money v={c.value} /><small>{c.draft.fromLabel} → {c.draft.toLabel}</small></span>
        ) : c.series && c.series.length > 1 ? (
          <PriceLine values={c.series} />
        ) : c.share !== undefined ? (
          <ShareRing value={c.share} of={c.shareOf} />
        ) : null}
      </span>
      <span className="rc-body">
        <span className="rc-row"><span className="rc-title">{c.title}</span><span className="rc-val"><Money v={c.value} whole /></span></span>
        <span className="rc-meta">{c.meta}</span>
      </span>
      <span className="rc-foot">
        <span><Foot.icon aria-hidden="true" /> {Foot.label}</span>
        <span className="rc-go" aria-hidden="true"><ArrowUpRight /></span>
      </span>
    </button>
  );
}

/* ---------------------------------------------------------------- the window */
function AssistantWindow({ open, seed, onSeedUsed, onClose }: { open: boolean; seed?: string; onSeedUsed: () => void; onClose: () => void }) {
  const { me } = useAuth();
  const nav = useNavigate();
  const store = `fc.assistant.${me?.id ?? 'anon'}`;
  const status = useApi<AssistantStatus>(open ? '/api/assistant/status' : null);
  const [chats, setChats] = useState<Chat[]>(() => loadChats(store));
  const [activeId, setActiveId] = useState(newId);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [text, setText] = useState('');
  const [failure, setFailure] = useState<Failure | null>(null);
  const [left, setLeft] = useState<number | null>(null);
  const [slow, setSlow] = useState(false);
  const [side, setSide] = useState(() => typeof window === 'undefined' || window.innerWidth > 900);
  const [renaming, setRenaming] = useState(false);
  const [copied, setCopied] = useState<number | null>(null);
  const [more, setMore] = useState(false);
  const input = useRef<HTMLTextAreaElement>(null);
  const moreRef = useRef<HTMLDivElement>(null);
  const log = useRef<HTMLDivElement>(null);

  const active = chats.find((c) => c.id === activeId);
  const msgs = active?.msgs ?? [];
  const busy = busyId !== null;
  const thinking = busyId === activeId;

  useEffect(() => { try { sessionStorage.setItem(store, JSON.stringify(chats.slice(0, 20))); } catch { /* session only */ } }, [chats, store]);
  useEffect(() => { if (status.data) setLeft(status.data.remainingToday); }, [status.data]);
  useEffect(() => { if (open) window.setTimeout(() => input.current?.focus(), 260); }, [open, activeId]);
  // Groq's free tier allows a few requests a minute; the server may wait for the window to reopen.
  useEffect(() => {
    if (!busy) { setSlow(false); return; }
    const t = window.setTimeout(() => setSlow(true), 5000);
    return () => window.clearTimeout(t);
  }, [busy]);
  useEffect(() => { log.current?.scrollTo({ top: log.current.scrollHeight, behavior: 'smooth' }); }, [msgs.length, thinking, failure]);
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || (e.target as HTMLElement).closest('.ask-rename')) return;
      if (more) setMore(false); else onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose, more]);
  // The "+" menu closes on any click outside it.
  useEffect(() => {
    if (!more) return;
    const onDown = (e: MouseEvent) => { if (!moreRef.current?.contains(e.target as Node)) setMore(false); };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
  }, [more]);

  /** Writes a conversation and moves it to the top of Recent chats. */
  const write = useCallback((id: string, next: Msg[]) => {
    setChats((cs) => {
      const was = cs.find((c) => c.id === id);
      const firstQ = next.find((m) => m.role === 'user')?.content ?? 'New chat';
      return [{ id, title: was?.title ?? titleFrom(firstQ), msgs: next, at: Date.now() }, ...cs.filter((c) => c.id !== id)];
    });
  }, []);

  const ask = useCallback(async (question: string, history: Msg[], id: string) => {
    const q = question.trim();
    if (!q || busyId) return;
    const convo: Msg[] = [...history, { role: 'user', content: q }];
    write(id, convo);
    setText('');
    if (input.current) input.current.style.height = 'auto';
    setFailure(null);
    setBusyId(id);
    try {
      const r = await post<AssistantReply>('/api/assistant/ask', { messages: convo.map(({ role, content }) => ({ role, content })) });
      const cards = await cardsFor(q, r.data.draft);
      write(id, [...convo, { role: 'assistant', content: r.data.answer, draft: r.data.draft, suggestions: r.data.suggestions, cards }]);
      setLeft(r.data.remainingToday);
    } catch (e) {
      const quota = e instanceof ApiError && e.code === 'ai-quota';
      setFailure({ message: (e as Error).message, retry: !quota });
      if (quota) setLeft(0);
    } finally {
      setBusyId(null);
      window.setTimeout(() => input.current?.focus(), 0);
    }
  }, [busyId, write]);

  function newChat() {
    setActiveId(newId());
    setFailure(null);
    setRenaming(false);
    if (window.innerWidth <= 900) setSide(false);
  }

  // A question passed in from elsewhere in the app ("Ask about my spending") starts its own chat.
  useEffect(() => {
    if (!open || !seed || busy) return;
    const id = newId();
    setActiveId(id);
    onSeedUsed();
    ask(seed, [], id);
  }, [open, seed, busy, ask, onSeedUsed]);

  function go(to: string) { onClose(); nav(to); }
  function openCard(c: Card) {
    if (c.draft) { onClose(); nav('/transfer', { state: { draft: c.draft } }); }
    else if (c.to) go(c.to);
  }
  function rename(title: string) {
    const t = title.trim();
    if (t && active) setChats((cs) => cs.map((c) => (c.id === active.id ? { ...c, title: t } : c)));
    setRenaming(false);
  }
  function remove(id: string) {
    setChats((cs) => cs.filter((c) => c.id !== id));
    if (id === activeId) newChat();
  }
  async function copy(i: number, s: string) {
    try { await navigator.clipboard.writeText(s); setCopied(i); window.setTimeout(() => setCopied(null), 1500); } catch { /* clipboard blocked */ }
  }
  function pickChip(t: string) {
    setText(t);
    window.setTimeout(() => { const el = input.current; if (el) { el.focus(); el.setSelectionRange(t.length, t.length); } }, 0);
  }

  const enabled = status.data?.enabled ?? true;
  const first = me?.fullName.split(' ')[0];
  const last = msgs[msgs.length - 1];
  const followUps = !thinking && last?.role === 'assistant' ? last.suggestions ?? [] : [];
  const menu = followUps.length > 0 ? followUps : STARTERS;
  const out = left === 0;
  const hour = new Date().getHours();
  const greeting = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening';

  return (
    <div className={`ask ${open ? 'open' : ''}`} inert={!open}>
      <div className="ask-scrim" onClick={onClose} aria-hidden="true" />
      <div className={`ask-win ${side ? 'side-open' : ''}`} role="dialog" aria-modal="true" aria-labelledby="ask-h">
        {/* ------------------------------------------------ sidebar */}
        <aside className="ask-side" aria-label="Chats">
          <div className="ask-brand">
            <span className="ask-mark" aria-hidden="true"><AiMark size={32} /></span>
            <span>Ask FinCore</span>
            <button className="ask-ib" onClick={() => setSide(false)} aria-label="Hide sidebar" title="Hide sidebar"><PanelLeft aria-hidden="true" /></button>
          </div>

          <button className="ask-new" onClick={newChat}><Plus aria-hidden="true" /> New chat</button>

          <nav className="ask-links" aria-label="FinCore">
            {LINKS.map((l) => <button key={l.to} onClick={() => go(l.to)}><l.icon aria-hidden="true" /> {l.label}</button>)}
          </nav>

          <div className="ask-recent">
            <h3>Recent chats</h3>
            {chats.length === 0 ? <p className="ask-none">Your conversations appear here until you sign out.</p> : (
              <ul>
                {chats.map((c) => (
                  <li key={c.id} className={c.id === activeId ? 'on' : ''}>
                    <button className="ask-chat" onClick={() => { setActiveId(c.id); setFailure(null); setRenaming(false); if (window.innerWidth <= 900) setSide(false); }} aria-current={c.id === activeId ? 'true' : undefined}>
                      <span>{c.title}</span>
                    </button>
                    <button className="ask-del" onClick={() => remove(c.id)} aria-label={`Delete “${c.title}”`}><Trash2 aria-hidden="true" /></button>
                  </li>
                ))}
              </ul>
            )}
          </div>

          <div className="ask-me">
            <Avatar name={me?.fullName ?? ''} size={34} />
            <b>{me?.fullName}</b>
          </div>
        </aside>
        <div className="ask-side-scrim" onClick={() => setSide(false)} aria-hidden="true" />

        {/* ------------------------------------------------ conversation */}
        <section className="ask-main">
          <header className="ask-head">
            {!side && <button className="ask-ib dark" onClick={() => setSide(true)} aria-label="Show chats" title="Show chats"><PanelLeft aria-hidden="true" /></button>}
            {renaming && active ? (
              <input className="ask-rename" defaultValue={active.title} autoFocus aria-label="Chat title" maxLength={80}
                onBlur={(e) => rename(e.target.value)}
                onKeyDown={(e) => { if (e.key === 'Enter') rename(e.currentTarget.value); if (e.key === 'Escape') setRenaming(false); }} />
            ) : (
              <h2 id="ask-h">{active?.title ?? 'New chat'}</h2>
            )}
            {active && !renaming && <button className="ask-edit" onClick={() => setRenaming(true)} aria-label="Rename chat" title="Rename"><Pencil aria-hidden="true" /></button>}
            <button className="ask-close" onClick={onClose} title="Close (Esc)"><X aria-hidden="true" /> Close</button>
          </header>

          <div className="ask-log" ref={log} aria-live="polite">
            <div className="ask-col">
              {!enabled ? (
                <div className="ask-off">
                  <b>AI is switched off</b>
                  <p>Ask FinCore runs on a free Groq API key. To turn it on:</p>
                  <ol>
                    <li>Create a free key at <span className="mono">console.groq.com</span></li>
                    <li>Add <span className="mono">GROQ_API_KEY=…</span> to <span className="mono">.env</span></li>
                    <li>Restart <span className="mono">./run-local.sh</span></li>
                  </ol>
                </div>
              ) : msgs.length === 0 && !thinking ? (
                <div className="ask-empty">
                  <h3>{greeting}, {first}.</h3>
                  <p>Ask about balances, spending, payments or your portfolio. Answers come from your own FinCore data.</p>
                  <ul className="ask-starters">
                    {STARTERS.map((q) => (
                      <li key={q}>
                        <button onClick={() => ask(q, [], activeId)} disabled={busy || out}>
                          <span>{q}</span><span className="rc-go" aria-hidden="true"><ArrowUpRight /></span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </div>
              ) : msgs.map((m, i) => {
                if (m.role === 'user') return <div key={i} className="msg-user">{m.content}</div>;
                // With cards, the answer reads as in a magazine: the lead sentence, the cards, then the detail.
                const hasCards = !!m.cards?.length;
                const [lead, rest] = hasCards ? splitLead(m.content) : [m.content, ''];
                return (
                <div key={i} className="msg-ai">
                  <div className="msg-text"><Rich text={lead} /></div>
                  {hasCards && (
                    <div className="rc-row-wrap"><div className="rc-strip">{m.cards!.map((c) => <ResultCard key={c.key} c={c} onOpen={openCard} />)}</div></div>
                  )}
                  {rest && <div className="msg-text"><Rich text={rest} /></div>}
                  {m.draft && <p className="msg-note">Nothing is sent until you review and confirm the transfer.</p>}
                  <div className="msg-acts">
                    <button onClick={() => copy(i, m.content)}>{copied === i ? <Check aria-hidden="true" /> : <Copy aria-hidden="true" />} {copied === i ? 'Copied' : 'Copy'}</button>
                    {i === msgs.length - 1 && i > 0 && (
                      <button onClick={() => ask(msgs[i - 1].content, msgs.slice(0, i - 1), activeId)} disabled={busy || out}><RotateCw aria-hidden="true" /> Try again</button>
                    )}
                  </div>
                </div>
                );
              })}

              {thinking && <div className="msg-ai thinking" aria-label="Thinking"><i /><i /><i /><span>{slow ? 'Waiting for a free slot on the AI service…' : 'Reading your accounts…'}</span></div>}
              {failure && (
                <div className="ask-fail" role="alert">
                  <span>{failure.message}</span>
                  {failure.retry && last?.role === 'user' && <button className="link" onClick={() => ask(last.content, msgs.slice(0, -1), activeId)}>Try again</button>}
                </div>
              )}
            </div>
          </div>

          {enabled && (
            <form className="ask-compose" onSubmit={(e) => { e.preventDefault(); ask(text, msgs, activeId); }}>
              <div className="ask-box">
                <label className="sr" htmlFor="ask-input">Your question</label>
                <textarea id="ask-input" ref={input} rows={1} value={text} maxLength={2000} disabled={out}
                  placeholder={out ? 'You’ve used today’s questions' : 'Ask about your money…'}
                  onChange={(e) => { setText(e.target.value); e.target.style.height = 'auto'; e.target.style.height = `${Math.min(e.target.scrollHeight, 160)}px`; }}
                  onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); ask(text, msgs, activeId); } }} />
                <div className="ask-tools">
                  {CHIPS.map((c) => <button type="button" key={c.label} className="ask-chip" onClick={() => pickChip(c.text)} disabled={out}><c.icon aria-hidden="true" /> {c.label}</button>)}
                  <div className="ask-more-wrap" ref={moreRef}>
                    <button type="button" className="ask-chip round" onClick={() => setMore((o) => !o)} disabled={out || busy}
                      aria-label={followUps.length ? 'Follow-up questions' : 'More questions'} aria-expanded={more} aria-haspopup="menu"><Plus aria-hidden="true" /></button>
                    {more && (
                      <div className="ask-more" role="menu">
                        <span className="ask-more-h">{followUps.length ? 'Ask next' : 'Try asking'}</span>
                        {menu.map((q) => (
                          <button key={q} role="menuitem" type="button" onClick={() => { setMore(false); ask(q, followUps.length ? msgs : [], activeId); }}>{q}</button>
                        ))}
                      </div>
                    )}
                  </div>
                  <button type="submit" className="ask-send" disabled={busy || out || !text.trim()} aria-label="Send"><ArrowUp aria-hidden="true" /></button>
                </div>
              </div>
              <p className="ask-foot">
                {left !== null && <>{left} of {status.data?.dailyLimit ?? 25} questions left today · </>}
                Answers can be wrong. Nothing moves without your confirmation.
              </p>
            </form>
          )}
        </section>
      </div>
    </div>
  );
}

/** Splits an answer into its first paragraph and the rest. A list is never split from its heading. */
function splitLead(text: string): [string, string] {
  const lines = text.split('\n');
  const i = lines.findIndex((l) => l.trim() !== '');
  if (i < 0) return [text, ''];
  const restLines = lines.slice(i + 1);
  const listNext = /^\s*([-•*]|\d+[.)])\s+/.test(restLines.find((l) => l.trim() !== '') ?? '');
  const first = lines[i].trim();
  if (listNext && first.endsWith(':')) return [text, ''];
  return [first, restLines.join('\n').trim()];
}

/** The model's light formatting, rendered as elements: **bold**, "- " bullets, numbered lines. Never raw HTML. */
function Rich({ text }: { text: string }) {
  const blocks: ReactNode[] = [];
  let list: { ordered: boolean; items: string[] } | null = null;
  const flush = () => {
    if (!list) return;
    const Tag = list.ordered ? 'ol' : 'ul';
    blocks.push(<Tag key={blocks.length}>{list.items.map((t, i) => <li key={i}>{inline(t)}</li>)}</Tag>);
    list = null;
  };
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    const bullet = /^[-•*]\s+(.*)$/.exec(line);
    const num = /^\d+[.)]\s+(.*)$/.exec(line);
    if (bullet || num) {
      const ordered = !!num;
      if (!list || list.ordered !== ordered) { flush(); list = { ordered, items: [] }; }
      list.items.push((bullet ?? num)![1]);
    } else {
      flush();
      if (line) blocks.push(<p key={blocks.length}>{inline(line)}</p>);
    }
  }
  flush();
  return <>{blocks}</>;
}

function inline(s: string): ReactNode[] {
  return s.split(/(\*\*[^*]+\*\*)/g).map((part, i) => (part.startsWith('**') && part.endsWith('**') ? <strong key={i}>{part.slice(2, -2)}</strong> : part.replace(/\*\*/g, '')));
}
