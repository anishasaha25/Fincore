import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { ApiError, get, newKey, post } from '../../api/client';
import type { Account, Beneficiary, Transfer as T, TransferDraft } from '../../api/types';
import { AiIcon } from '../../components/AiMark';
import { Confirm, DialogAmount, DialogRoute, DialogRows, ErrorNote, IdemKey, Money, Note, Skeleton, Timeline, useToast } from '../../components/ui';
import { maskAccount, money } from '../../lib/format';
import { useApi } from '../../lib/useApi';

type Result = { kind: 'ok'; t: T; replayed: boolean } | { kind: 'failed'; message: string; t: T | null };

export function TransferPage() {
  const toast = useToast();
  const accounts = useApi<Account[]>('/api/accounts');
  const benes = useApi<Beneficiary[]>('/api/beneficiaries');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
  const [reference, setReference] = useState('');
  const [key, setKey] = useState(newKey);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const draft = (useLocation().state as { draft?: TransferDraft } | null)?.draft;

  // A draft from Ask FinCore fills the form; the person still reviews and confirms it.
  useEffect(() => {
    if (!draft) return;
    setFrom(String(draft.fromAccountId));
    setTo(String(draft.toAccountId));
    setAmount(Number(draft.amount).toFixed(2));
    setReference(draft.reference ?? '');
  }, [draft]);

  const src = accounts.data?.find((a) => String(a.id) === from) ?? accounts.data?.[0];
  const fromId = from || (src ? String(src.id) : '');
  const destinations = useMemo(() => [
    ...(accounts.data ?? []).filter((a) => String(a.id) !== fromId).map((a) => ({ id: String(a.id), label: `My ${a.kind === 'SAVINGS' ? 'savings' : 'current'} ${a.number.slice(-4)}`, group: 'Your accounts' })),
    ...(benes.data ?? []).map((b) => ({ id: String(b.accountId), label: `${b.nickname} ${b.accountNumberMasked}`, group: 'Beneficiaries' })),
  ], [accounts.data, benes.data, fromId]);
  const toId = to && destinations.some((d) => d.id === to) ? to : '';
  const dest = destinations.find((d) => d.id === toId);

  const amt = Number(amount);
  const amountError = amount && (!/^\d+(\.\d{1,2})?$/.test(amount) || amt <= 0) ? 'Enter an amount with up to 2 decimal places' : src && amt > Number(src.balance) ? 'More than the available balance' : null;
  const canReview = !!src && !!toId && amt > 0 && !amountError;

  function review(e: FormEvent) {
    e.preventDefault();
    setError(null);
    if (canReview) setConfirming(true);
  }

  async function send() {
    setBusy(true);
    try {
      const r = await post<T>('/api/transfers', { fromAccountId: Number(fromId), toAccountId: Number(toId), amount, reference: reference || undefined }, key);
      const t = await get<T>(`/api/transfers/${r.data.id}`);
      setResult({ kind: 'ok', t, replayed: r.replayed });
      toast('success', r.replayed ? 'Already sent: no second payment was made' : `Sent ₹${money(amt)}`);
      accounts.reload();
    } catch (err) {
      if (err instanceof ApiError && err.body.transactionId) {
        const t = await get<T>(`/api/transfers/${err.body.transactionId}`).catch(() => null);
        setResult({ kind: 'failed', message: err.message, t });
      } else {
        setError(err as Error);
      }
    } finally {
      setBusy(false);
      setConfirming(false);
    }
  }

  function another() {
    setResult(null);
    setAmount('');
    setReference('');
    setKey(newKey());
  }

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>Send money</h1>
          <p>Between your accounts or to a saved beneficiary.</p>
        </div>
      </div>

      <div className="split">
        <section className="panel">
          {result ? (
            <div className="panel-pad form">
              {result.kind === 'ok' ? (
                <Note kind="success">{result.replayed ? 'This request was already processed. The original payment is shown; nothing was sent twice.' : 'Payment settled.'}</Note>
              ) : (
                <Note kind="error">{result.message}. The attempt is recorded, and no money moved.</Note>
              )}
              {result.t && (
                <>
                  <dl className="summary">
                    <dt>Amount</dt><dd><Money v={result.t.amount} /></dd>
                    <dt>Reference</dt><dd className="mono">{result.t.ref}</dd>
                  </dl>
                  <Timeline status={result.t.status} history={result.t.history ?? []} failureCode={result.t.failureCode} />
                </>
              )}
              <div className="row">
                <button className="btn primary" onClick={another}>Send another</button>
                <button className="btn" disabled={busy} onClick={send} title="Sends the same request again with the same key">Retry same request</button>
                <Link className="btn ghost" to="/payments">View payments</Link>
              </div>
            </div>
          ) : (
            <form className="panel-pad form" onSubmit={review} noValidate>
              {draft && (
                <div className="drafted"><AiIcon size={15} /> Drafted by Ask FinCore. Check the details, then review and confirm.</div>
              )}
              <label className="field">
                <span>From</span>
                {accounts.loading ? <Skeleton h={36} /> : (
                  <select className="select" value={fromId} onChange={(e) => setFrom(e.target.value)}>
                    {accounts.data?.map((a) => (
                      <option key={a.id} value={a.id}>{a.kind === 'SAVINGS' ? 'Savings' : 'Current'} {a.number} · ₹{money(a.balance)}</option>
                    ))}
                  </select>
                )}
              </label>
              <label className="field">
                <span>To</span>
                <select className="select" value={toId} onChange={(e) => setTo(e.target.value)}>
                  <option value="">Choose a destination</option>
                  {['Your accounts', 'Beneficiaries'].map((g) => {
                    const items = destinations.filter((d) => d.group === g);
                    return items.length ? (
                      <optgroup key={g} label={g}>
                        {items.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
                      </optgroup>
                    ) : null;
                  })}
                </select>
                <span className="hint">Paying someone new? <Link to="/beneficiaries">Add a beneficiary</Link> first.</span>
              </label>
              <label className="field">
                <span>Amount (₹)</span>
                <input className="input amount" inputMode="decimal" placeholder="0.00" value={amount} onChange={(e) => setAmount(e.target.value.trim())} aria-invalid={!!amountError} />
                {amountError ? <span className="hint loss">{amountError}</span> : src && <span className="hint">Available ₹{money(src.balance)}</span>}
              </label>
              <label className="field">
                <span>Reference <span className="faint">(optional)</span></span>
                <input className="input" maxLength={140} value={reference} onChange={(e) => setReference(e.target.value)} placeholder="What it's for…" />
              </label>
              <ErrorNote error={error} />
              <div className="row between">
                <IdemKey value={key} />
                <button className="btn primary" disabled={!canReview}>Review transfer</button>
              </div>
            </form>
          )}
        </section>

        <aside className="panel panel-pad sticky">
          <h2>How this payment is protected</h2>
          <ul className="muted" style={{ margin: '12px 0 0', paddingLeft: 18, display: 'grid', gap: 8, fontSize: 13 }}>
            <li>The request key is sent with the payment. Pressing send twice, or a network retry, can't move money twice.</li>
            <li>Both accounts are locked in a fixed order, so the balance check and the debit can't race another transfer.</li>
            <li>The debit and credit are written together. Either both happen or neither does.</li>
            <li>Screening for unusual activity runs after the payment settles, so it never slows the transfer down.</li>
          </ul>
        </aside>
      </div>

      <Confirm open={confirming} title="Send money" confirmLabel={`Send ₹${amt ? money(amt) : ''}`} busy={busy} onConfirm={send} onClose={() => setConfirming(false)} aside={<IdemKey value={key} />}>
        <DialogAmount label="You're sending" v={amt || 0} />
        <DialogRoute from={src ? `${src.kind === 'SAVINGS' ? 'Savings' : 'Current'} ${maskAccount(src.number)}` : ''} to={dest?.label ?? ''} />
        <DialogRows rows={[['Reference', reference || <span className="faint">None</span>], ['Arrives', 'Straight away']]} />
      </Confirm>
    </div>
  );
}
