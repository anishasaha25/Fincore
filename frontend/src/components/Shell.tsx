import {
  ArrowLeftRight, BookUser, ChartLine, ClipboardList, EllipsisVertical, FileCheck2, Gauge, House, Landmark, LineChart, LogOut, Moon,
  PanelLeftClose, PanelLeftOpen, ReceiptText, ScrollText, ShieldAlert, Sun, Undo2, Users,
} from 'lucide-react';
import { useEffect, useRef, useState, type ComponentType } from 'react';
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import type { Overview } from '../api/types';
import { useAuth } from '../auth/auth';
import { useApi } from '../lib/useApi';
import { useTheme } from '../lib/theme';
import { ASK_SHORTCUT, AssistantProvider, useAssistant } from './Assistant';
import { AiIcon } from './AiMark';
import { Avatar } from './ui';

export function Mark() {
  return (
    <svg viewBox="0 0 32 32" aria-hidden="true">
      <rect width="32" height="32" rx="9" style={{ fill: 'var(--text)' }} />
      <path d="M11 9.5h10M11 16h7M11 9.5v13" strokeWidth="2.4" fill="none" strokeLinecap="round" strokeLinejoin="round" style={{ stroke: 'var(--bg)' }} />
      <circle cx="21.5" cy="21.5" r="2" style={{ fill: 'var(--accent-text)' }} />
    </svg>
  );
}

type Icon = ComponentType<{ 'aria-hidden'?: boolean | 'true' }>;
type Page = { to: string; label: string; icon: Icon; end?: boolean; count?: number; hot?: boolean; also?: RegExp };
type Section = { id: string; title: string; icon: Icon; pages: Page[] };

/**
 * Two-level navigation: the rail holds sections, the panel holds the current section's pages.
 * Collapsing hides the panel and keeps the rail.
 */
function sectionsFor(staff: boolean, ops?: Overview): Section[] {
  if (staff) {
    return [
      { id: 'ops', title: 'Operations', icon: Gauge, pages: [
        { to: '/ops', label: 'Overview', icon: Gauge, end: true },
        { to: '/ops/transactions', label: 'Transactions', icon: ArrowLeftRight },
      ] },
      { id: 'review', title: 'Review', icon: ShieldAlert, pages: [
        { to: '/ops/fraud', label: 'Fraud review', icon: ShieldAlert, count: ops?.openFlags, hot: true },
        { to: '/ops/refunds', label: 'Refunds', icon: Undo2, count: ops?.pendingRefunds },
        { to: '/ops/recon', label: 'Reconciliation', icon: FileCheck2 },
      ] },
      { id: 'admin', title: 'Administration', icon: Users, pages: [
        { to: '/ops/customers', label: 'Customers', icon: Users },
        { to: '/ops/audit', label: 'Audit log', icon: ScrollText },
      ] },
    ];
  }
  return [
    { id: 'banking', title: 'Banking', icon: Landmark, pages: [
      { to: '/', label: 'Home', icon: House, end: true, also: /^\/accounts\// },
      { to: '/payments', label: 'Payments', icon: ReceiptText },
      { to: '/transfer', label: 'Send money', icon: ArrowLeftRight },
      { to: '/beneficiaries', label: 'Beneficiaries', icon: BookUser },
    ] },
    { id: 'investing', title: 'Investing', icon: ChartLine, pages: [
      { to: '/invest', label: 'Portfolio', icon: LineChart },
      { to: '/orders', label: 'Orders', icon: ClipboardList },
    ] },
  ];
}

const matches = (p: Page, path: string) => (p.end ? path === p.to : path === p.to || path.startsWith(p.to + '/')) || !!p.also?.test(path);

const SIDE_KEY = 'fc.side';
function readCollapsed() {
  try { return localStorage.getItem(SIDE_KEY) === 'collapsed'; } catch { return false; }
}

export function Shell() {
  const { me, logout } = useAuth();
  const nav = useNavigate();
  const { pathname } = useLocation();
  const { theme, toggle } = useTheme();
  const [collapsed, setCollapsed] = useState(readCollapsed);
  const [menu, setMenu] = useState(false);
  const staff = me?.role === 'ADMIN' || me?.role === 'AUDITOR';
  const ops = useApi<Overview>(staff ? '/api/admin/overview' : null, 30000);
  const sections = sectionsFor(staff, ops.data ?? undefined);
  const current = sections.find((s) => s.pages.some((p) => matches(p, pathname))) ?? sections[0];
  const name = me?.fullName ?? '';
  const role = me?.role === 'AUDITOR' ? 'Auditor · read only' : me?.role === 'ADMIN' ? 'Administrator' : 'Personal banking';

  useEffect(() => {
    try { localStorage.setItem(SIDE_KEY, collapsed ? 'collapsed' : 'open'); } catch { /* not persisted in private mode */ }
  }, [collapsed]);

  // "[" toggles the panel, as in most desktop apps, unless the person is typing.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement;
      if (e.key !== '[' || e.metaKey || e.ctrlKey || e.altKey || t.closest('input, textarea, select, [contenteditable]')) return;
      setCollapsed((c) => !c);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  return (
    <AssistantProvider enabled={!staff}>
    <div className={`shell ${collapsed ? 'collapsed' : ''}`}>
      <a className="skip" href="#main">Skip to content</a>
      <aside className="side">
        <div className="rail">
          <Link className="rail-logo" to={staff ? '/ops' : '/'} aria-label="FinCore home"><Mark /></Link>
          <nav className="rail-nav" aria-label="Sections">
            {sections.map((s) => {
              const waiting = s.pages.some((p) => p.hot && p.count);
              return (
                <button key={s.id} type="button" className={`rail-btn ${s.id === current.id ? 'on' : ''}`} data-label={s.title}
                  aria-label={s.title} aria-current={s.id === current.id ? 'true' : undefined}
                  onClick={() => { nav(s.pages[0].to); setCollapsed(false); }}>
                  <s.icon aria-hidden="true" />
                  {waiting && <i className="rail-dot" aria-hidden="true" />}
                </button>
              );
            })}
            {!staff && <><span className="rail-sep" aria-hidden="true" /><AskRailButton /></>}
          </nav>
          <div className="rail-foot">
            {collapsed && (
              <button type="button" className="rail-btn" data-label="Expand sidebar" aria-label="Expand sidebar" onClick={() => setCollapsed(false)}>
                <PanelLeftOpen aria-hidden="true" />
              </button>
            )}
            <button type="button" className="rail-btn" data-label={theme === 'dark' ? 'Light theme' : 'Dark theme'}
              aria-label={theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'} onClick={toggle}>
              {theme === 'dark' ? <Sun aria-hidden="true" /> : <Moon aria-hidden="true" />}
            </button>
            <button type="button" className="rail-me" aria-label="Account menu" aria-haspopup="menu" aria-expanded={menu} onClick={() => setMenu((m) => !m)}>
              <Avatar name={name} size={34} dot />
            </button>
          </div>
        </div>

        <div className="panel-side">
          <div className="panel-top">
            <h2>{current.title}</h2>
            <button type="button" className="icon-btn" aria-label="Collapse sidebar" title="Collapse  [" onClick={() => setCollapsed(true)}>
              <PanelLeftClose aria-hidden="true" />
            </button>
          </div>
          <nav className="side-nav" aria-label={current.title}>
            {sections.map((s) => (
              <div key={s.id} className="side-group" data-current={s.id === current.id}>
                {s.pages.map((p) => (
                  <NavLink key={p.to} to={p.to} end={p.end} data-label={p.label}
                    className={({ isActive }) => (isActive || p.also?.test(pathname) ? 'active' : '')}>
                    <p.icon aria-hidden="true" />
                    <span className="label">{p.label}</span>
                    {p.count ? <span className={`count ${p.hot ? 'hot' : ''}`} aria-label={`${p.count} waiting`}>{p.count}</span> : null}
                  </NavLink>
                ))}
              </div>
            ))}
          </nav>
          <div className="panel-foot">
            <div className="me">
              <b>{name}</b>
              <span>{me?.email}</span>
            </div>
            <button type="button" className="icon-btn" aria-label="Account menu" aria-haspopup="menu" aria-expanded={menu} onClick={() => setMenu((m) => !m)}>
              <EllipsisVertical aria-hidden="true" />
            </button>
          </div>
        </div>

        <UserMenu open={menu} onClose={() => setMenu(false)} name={name} email={me?.email ?? ''} role={role}
          theme={theme} onTheme={(e) => { toggle(e); setMenu(false); }}
          collapsed={collapsed} onCollapse={() => { setCollapsed((c) => !c); setMenu(false); }}
          onSignOut={() => { logout(); nav('/login'); }} />
      </aside>

      <main className="main" id="main" tabIndex={-1}>
        <div className="route" key={pathname}>
          <Outlet />
        </div>
      </main>
      {!staff && <AskFab />}
    </div>
    </AssistantProvider>
  );
}

function AskRailButton() {
  const ask = useAssistant();
  return (
    <button type="button" className="rail-btn ask-btn" data-label={`Ask FinCore  ${ASK_SHORTCUT}`} aria-label="Ask FinCore" onClick={() => ask()}>
      <AiIcon size={19} />
    </button>
  );
}

function AskFab() {
  const ask = useAssistant();
  return (
    <button type="button" className="ask-fab" aria-label="Ask FinCore" onClick={() => ask()}>
      <AiIcon size={17} /> Ask
    </button>
  );
}

function UserMenu({ open, onClose, name, email, role, theme, onTheme, collapsed, onCollapse, onSignOut }: {
  open: boolean; onClose: () => void; name: string; email: string; role: string; theme: 'dark' | 'light';
  onTheme: (e: React.MouseEvent) => void; collapsed: boolean; onCollapse: () => void; onSignOut: () => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    ref.current?.querySelector<HTMLButtonElement>('[role="menuitem"]')?.focus();
    const onDown = (e: MouseEvent) => {
      const t = e.target as HTMLElement;
      if (!ref.current?.contains(t) && !t.closest('[aria-haspopup="menu"]')) onClose();
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        const items = [...(ref.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]') ?? [])];
        const i = items.indexOf(document.activeElement as HTMLButtonElement);
        items[(i + (e.key === 'ArrowDown' ? 1 : items.length - 1)) % items.length]?.focus();
        e.preventDefault();
      }
    };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open, onClose]);
  if (!open) return null;
  return (
    <div className="user-menu" ref={ref} role="menu" aria-label="Account">
      <div className="um-head">
        <Avatar name={name} size={38} />
        <div><b>{name}</b><span>{email}</span><span>{role}</span></div>
      </div>
      <button role="menuitem" onClick={onTheme}>{theme === 'dark' ? <Sun aria-hidden="true" /> : <Moon aria-hidden="true" />} {theme === 'dark' ? 'Light theme' : 'Dark theme'}</button>
      <button role="menuitem" className="desk" onClick={onCollapse}>{collapsed ? <PanelLeftOpen aria-hidden="true" /> : <PanelLeftClose aria-hidden="true" />} {collapsed ? 'Expand sidebar' : 'Collapse sidebar'}<kbd>[</kbd></button>
      <hr />
      <button role="menuitem" onClick={onSignOut}><LogOut aria-hidden="true" /> Sign out</button>
    </div>
  );
}
