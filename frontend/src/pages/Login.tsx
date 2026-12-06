import { ArrowRight, ChartLine, Copy, KeyRound, Landmark, Lock, Scale, ScanSearch, Send } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/auth';
import { Mark } from '../components/Shell';
import { Avatar, ErrorNote, Modal, useToast } from '../components/ui';

/** The seeded people (backend DemoSeeder), one per role. */
const PEOPLE = [
  { group: 'Bank as a customer', email: 'anisha@fincore.local', name: 'Anisha Saha', role: '', what: 'Accounts, transfers and a traded portfolio' },
  { group: 'Bank as a customer', email: 'biswanath@fincore.local', name: 'Biswanath Saha', role: '', what: 'A refund request waiting for review' },
  { group: 'Run the bank', email: 'admin@fincore.local', name: 'Manasi Saha', role: 'Admin', what: 'Clears fraud flags, approves refunds' },
  { group: 'Run the bank', email: 'auditor@fincore.local', name: 'Sattwik Sarkar', role: 'Auditor', what: 'Sees everything, changes nothing' },
];
const DEMO_PASSWORD = 'FinCore-Demo-2026';

const SERVICES = [
  { id: 'banking', icon: Landmark, title: 'Accounts', text: 'Savings and current accounts with balances you can trace line by line to the ledger.', chips: ['Savings and current', 'Per-account limits', 'Full history'] },
  { id: 'payments', icon: Send, title: 'Payments', text: 'Send money between your accounts or to saved beneficiaries, and watch each payment move through its states.', chips: ['Beneficiaries', 'Live status track', 'Refund requests'] },
  { id: 'investing', icon: ChartLine, title: 'Investing', text: 'Trade a simulated market at live-updating prices, with cost basis and profit and loss worked out for you.', chips: ['Market orders', 'Unrealized and realized P&L', 'Sector allocation'] },
  { id: 'operations', icon: ScanSearch, title: 'Operations', text: 'A back office for the people who run it: fraud review, refunds, statement reconciliation and an audit trail.', chips: ['Fraud rules', 'Reconciliation', 'Audit log'] },
];

/** The public front door: a landing page, with sign-in and the demo profiles in a dialog. */
export function Login() {
  const { login } = useAuth();
  const nav = useNavigate();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [signup, setSignup] = useState('');
  const [busy, setBusy] = useState(false);
  const [busyAs, setBusyAs] = useState<string | null>(null);
  const toast = useToast();
  const [error, setError] = useState<Error | null>(null);
  const [dialog, setDialog] = useState<null | 'demo' | 'email'>(null);
  const [scrolled, setScrolled] = useState(false);
  const [heroReady, setHeroReady] = useState(false);

  // /login#signin (linked from the sign-up page) opens the sign-in dialog straight away.
  useEffect(() => {
    if (window.location.hash === '#signin') setDialog('email');
  }, []);

  useEffect(() => {
    const onScroll = () => setScrolled(window.scrollY > 24);
    onScroll();
    window.addEventListener('scroll', onScroll, { passive: true });
    return () => window.removeEventListener('scroll', onScroll);
  }, []);

  async function submit(e?: FormEvent, creds?: { email: string; password: string }) {
    e?.preventDefault();
    setBusy(true);
    setBusyAs(creds?.email ?? null);
    setError(null);
    try {
      const me = await login(creds?.email ?? email, creds?.password ?? password);
      nav(me.role === 'CUSTOMER' ? '/' : '/ops', { replace: true });
    } catch (err) {
      setError(err as Error);
    } finally {
      setBusy(false);
      setBusyAs(null);
    }
  }

  async function copyPassword() {
    try {
      await navigator.clipboard.writeText(DEMO_PASSWORD);
      toast('success', 'Demo password copied');
    } catch {
      toast('info', `Password: ${DEMO_PASSWORD}`);
    }
  }

  function open(which: 'demo' | 'email') {
    setError(null);
    setDialog(which);
  }

  return (
    <div className="landing theme-dark">
      <header className={`l-nav ${scrolled ? 'scrolled' : ''}`}>
        <a className="org" href="#top" aria-label="FinCore, back to top"><Mark /><span className="org-name">FinCore</span></a>
        <nav className="l-links" aria-label="Sections">
          <a href="#banking">Accounts</a>
          <a href="#payments">Payments</a>
          <a href="#investing">Investing</a>
          <a href="#security">Security</a>
        </nav>
        <div className="l-right">
          <button className="l-login" onClick={() => open('email')}>Log in</button>
          <Link className="btn primary" to="/register">Open account</Link>
        </div>
      </header>

      <main id="top">
        <section className="hero" aria-labelledby="hero-h">
          <div className="hero-media" aria-hidden="true">
            <img src="/img/hero-hills.jpg" alt="" className={heroReady ? 'loaded' : ''} onLoad={() => setHeroReady(true)} ref={(el) => { if (el?.complete) setHeroReady(true); }} />
          </div>
          <div className="hero-copy">
            <h1 id="hero-h">Banking that balances to the rupee</h1>
            <p className="hero-sub">Accounts, payments and investing on one double-entry ledger. Every transfer is safe to retry, and every statement reconciles.</p>
            <div className="hero-actions">
              <form className="hero-cta glass" onSubmit={(e) => { e.preventDefault(); nav('/register', { state: { email: signup } }); }}>
                <label className="sr" htmlFor="hero-email">Email</label>
                <input id="hero-email" type="email" autoComplete="email" spellCheck={false} placeholder="Enter your email" value={signup} onChange={(e) => setSignup(e.target.value)} />
                <button className="btn primary" type="submit">Open account</button>
              </form>
              <button className="btn glass" onClick={() => open('demo')}>Launch demo</button>
            </div>
            <p className="hero-note">A portfolio project: accounts, money and market prices are simulated.</p>
          </div>

          <div className="shot-tilt">
            <figure className="shot">
              <div className="shot-bar" aria-hidden="true"><i /><i /><i /><span>FinCore · Home</span></div>
              <img src="/img/app-home.jpg" width="2400" height="1500" loading="lazy" alt="The FinCore home screen: cash balance across accounts, an investments chart and recent payments." />
            </figure>
          </div>
        </section>

        <section className="l-section" aria-labelledby="svc-h">
          <div className="l-head">
            <h2 id="svc-h">Everything your money does, in one place</h2>
            <p>One login for day-to-day banking and investing, with a back office behind it that keeps every rupee accounted for.</p>
          </div>
          <div className="svc-grid">
            {SERVICES.map(({ id, icon: Icon, title, text, chips }) => (
              <article key={id} id={id} className="svc"
                onPointerMove={(e) => { const r = e.currentTarget.getBoundingClientRect(); e.currentTarget.style.setProperty('--mx', `${e.clientX - r.left}px`); }}>
                <span className="svc-icon" aria-hidden="true"><Icon /></span>
                <h3>{title}</h3>
                <p>{text}</p>
                <div className="chips">{chips.map((c) => <span key={c}>{c}</span>)}</div>
              </article>
            ))}
          </div>
        </section>

        <section className="band" id="security" aria-labelledby="sec-h">
          <div className="band-media" aria-hidden="true"><img src="/img/tea-hills.jpg" alt="" loading="lazy" /></div>
          <div className="band-inner">
            <div className="l-head">
              <h2 id="sec-h">Built so money can't move twice</h2>
              <p>The guarantees live in the database, not in good intentions.</p>
            </div>
            <div className="facts">
              <div className="fact glass">
                <KeyRound aria-hidden="true" />
                <h3>Safe to retry</h3>
                <p>Every transfer carries a request key. Press send twice, or lose the network mid-request, and the second attempt returns the first result.</p>
              </div>
              <div className="fact glass">
                <Lock aria-hidden="true" />
                <h3>Locked in order</h3>
                <p>Both accounts are locked in a fixed order before the balance check, so two transfers at the same moment can't overdraw an account.</p>
              </div>
              <div className="fact glass">
                <Scale aria-hidden="true" />
                <h3>Double-entry, reconciled</h3>
                <p>Every movement is a balanced debit and credit. Statements are matched line by line, and anything that doesn't match is flagged.</p>
              </div>
            </div>
          </div>
        </section>

        <section className="l-cta" aria-labelledby="cta-h">
          <h2 id="cta-h">See it with real data</h2>
          <p>Four demo profiles are seeded locally: two customers, an administrator and a read-only auditor.</p>
          <div className="row" style={{ justifyContent: 'center' }}>
            <button className="btn primary" style={{ height: 46, padding: '0 24px' }} onClick={() => open('demo')}>Launch demo</button>
            <Link className="btn" style={{ height: 46, padding: '0 24px' }} to="/register">Open an account</Link>
          </div>
        </section>
      </main>

      <footer className="l-foot">
        <span>FinCore · a portfolio banking platform. Not a real bank.</span>
        <span>
          Photos from Unsplash by <a href="https://unsplash.com/@ditholak" target="_blank" rel="noreferrer">Aryanditho Rakasiwi</a> and <a href="https://unsplash.com/@ravipinisetti" target="_blank" rel="noreferrer">Ravi Pinisetti</a>
        </span>
      </footer>

      <Modal
        open={dialog !== null}
        onClose={() => { if (!busy) setDialog(null); }}
        media="/img/hero-hills.jpg"
        title="Sign in"
        description={dialog === 'email' ? 'With the email and password you signed up with.' : 'Step into one of four seeded accounts.'}
      >
        <div className="swap" key={dialog ?? 'none'}>
          {dialog === 'email' ? (
            <form className="form" onSubmit={submit}>
              <label className="field">
                <span>Email</span>
                <input className="input" type="email" autoComplete="username" spellCheck={false} name="email" required autoFocus data-autofocus value={email} onChange={(e) => setEmail(e.target.value)} />
              </label>
              <label className="field">
                <span>Password</span>
                <input className="input" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
              </label>
              <ErrorNote error={error} />
              <button className="btn primary" type="submit" disabled={busy} style={{ height: 44 }}>{busy ? 'Signing in…' : 'Sign in'}</button>
              <div className="modal-alt">
                <button type="button" className="link" onClick={() => { setError(null); setDialog('demo'); }}>Use a demo account instead</button>
                <Link to="/register">Open an account</Link>
              </div>
            </form>
          ) : (
            <>
              <div className="people">
                {PEOPLE.map((p, i) => (
                  <div key={p.email} style={{ display: 'contents' }}>
                    {(i === 0 || PEOPLE[i - 1].group !== p.group) && <div className="people-group">{p.group}</div>}
                    <button type="button" className="person" disabled={busy} aria-busy={busyAs === p.email}
                      onClick={() => submit(undefined, { email: p.email, password: DEMO_PASSWORD })}>
                      <Avatar name={p.name} size={38} />
                      <span className="p-text">
                        <span className="p-name">{p.name}{p.role && <span className="p-role">{p.role}</span>}</span>
                        <span className="p-what">{p.what}</span>
                      </span>
                      <span className="p-go" aria-hidden="true">{busyAs === p.email ? 'Signing in…' : <ArrowRight size={16} />}</span>
                    </button>
                  </div>
                ))}
              </div>
              <ErrorNote error={error} />
              <div className="modal-alt">
                <span className="faint">
                  Password for all four: <span className="mono">{DEMO_PASSWORD}</span>
                  <button type="button" className="btn ghost icon small-icon" onClick={copyPassword} aria-label="Copy the demo password" title="Copy"><Copy aria-hidden="true" /></button>
                </span>
                <button type="button" className="link" onClick={() => { setError(null); setDialog('email'); }}>Sign in with email</button>
              </div>
            </>
          )}
        </div>
      </Modal>
    </div>
  );
}
