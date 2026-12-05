import { useState, type FormEvent } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { ApiError, post } from '../api/client';
import { useAuth } from '../auth/auth';
import { Mark } from '../components/Shell';
import { ErrorNote } from '../components/ui';

export function Register() {
  const { login } = useAuth();
  const nav = useNavigate();
  const prefill = (useLocation().state as { email?: string } | null)?.email ?? '';
  const [f, setF] = useState({ fullName: '', email: prefill, password: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    setFieldErrors({});
    try {
      await post('/api/auth/register', f);
      await login(f.email, f.password);
      await post('/api/accounts', { kind: 'SAVINGS' });
      nav('/', { replace: true });
    } catch (err) {
      if (err instanceof ApiError && err.body.errors) setFieldErrors(err.body.errors as Record<string, string>);
      setError(err as Error);
    } finally {
      setBusy(false);
    }
  }

  const set = (k: keyof typeof f) => (e: React.ChangeEvent<HTMLInputElement>) => setF({ ...f, [k]: e.target.value });
  return (
    <div className="auth">
      <aside className="auth-art" aria-label="FinCore">
        <img src="/img/tea-hills.jpg" alt="" />
        <Link className="org" to="/login" aria-label="FinCore home"><Mark /><span className="org-name">FinCore</span></Link>
        <div>
          <blockquote>A savings account the moment you sign up. A current account whenever you need one.</blockquote>
          <small>Photo: Ravi Pinisetti on Unsplash</small>
        </div>
      </aside>
      <div className="auth-form">
        <h1>Open your account</h1>
        <p className="muted" style={{ margin: '6px 0 28px' }}>Takes a minute. Your savings account opens straight away.</p>
        <form className="form" onSubmit={submit} noValidate>
          <label className="field">
            <span>Full name</span>
            <input className="input" autoComplete="name" required value={f.fullName} onChange={set('fullName')} aria-invalid={!!fieldErrors.fullName} />
            {fieldErrors.fullName && <span className="hint loss">Use letters, spaces, apostrophes or hyphens</span>}
          </label>
          <label className="field">
            <span>Email</span>
            <input className="input" type="email" autoComplete="email" spellCheck={false} name="email" required value={f.email} onChange={set('email')} aria-invalid={!!fieldErrors.email} />
          </label>
          <label className="field">
            <span>Password</span>
            <input className="input" type="password" autoComplete="new-password" required minLength={12} value={f.password} onChange={set('password')} aria-invalid={!!fieldErrors.password} />
            <span className="hint">At least 12 characters</span>
          </label>
          <ErrorNote error={error} />
          <button className="btn primary" disabled={busy}>{busy ? 'Opening account…' : 'Open account'}</button>
        </form>
        <p className="muted" style={{ marginTop: 20 }}>Already a customer? <Link to="/login#signin">Log in</Link></p>
      </div>
    </div>
  );
}
