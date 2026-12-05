import { ArrowLeft } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import { get, put } from '../../api/client';
import type { Account as Acct, Entry, EntryPage, Limits } from '../../api/types';
import { Avatar, CategoryTag, Empty, ErrorNote, Money, Pill, Skeleton, SkeletonRows, useToast } from '../../components/ui';
import { Rosette } from '../../components/guilloche';
import { dateTime, maskAccount } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function AccountPage() {
  const { id } = useParams();
  const toast = useToast();
  const acct = useApi<Acct>(`/api/accounts/${id}`);
  const limits = useApi<Limits>(`/api/accounts/${id}/limits`);
  const [entries, setEntries] = useState<Entry[]>([]);
  const [next, setNext] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<Error | null>(null);
  const [edit, setEdit] = useState<{ daily: string; perTxn: string } | null>(null);
  const [saving, setSaving] = useState(false);

  async function load(before?: number) {
    setLoading(true);
    try {
      const p = await get<EntryPage>(`/api/accounts/${id}/entries?size=25${before ? `&before=${before}` : ''}`);
      setEntries((e) => (before ? [...e, ...p.items] : p.items));
      setNext(p.nextBefore);
      setError(null);
    } catch (e) {
      setError(e as Error);
    } finally {
      setLoading(false);
    }
  }
  useEffect(() => { void load(); }, [id]);

  async function saveLimits(e: FormEvent) {
    e.preventDefault();
    if (!edit) return;
    setSaving(true);
    try {
      await put(`/api/accounts/${id}/limits`, { dailyLimit: edit.daily, perTxnLimit: edit.perTxn });
      toast('success', 'Limits updated');
      setEdit(null);
      limits.reload();
    } catch (err) {
      toast('error', (err as Error).message);
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className="page">
      <Link to="/" className="muted row" style={{ marginBottom: 12, textDecoration: 'none' }}><ArrowLeft size={15} aria-hidden="true" /> Overview</Link>
      <section className="panel" aria-label="Account" style={{ marginBottom: 20 }}>
        <div className="leaf-head" style={{ alignItems: 'center', paddingBottom: 20 }}>
          <div className="acct" style={{ gap: 16 }}>
            <span className="seal" style={{ width: 52, height: 52 }}>{acct.data && <Rosette seed={acct.data.number} size={40} layers={4} />}</span>
            <div>
              <h1>{acct.data ? (acct.data.kind === 'SAVINGS' ? 'Savings account' : 'Current account') : 'Account'}</h1>
              <p className="muted" style={{ fontSize: 14 }}>{acct.data ? <>{maskAccount(acct.data.number)} · <span className="mono">{acct.data.number}</span></> : '\u00a0'}</p>
            </div>
          </div>
          <div style={{ textAlign: 'right' }}>
            <div className="muted" style={{ fontSize: 14 }}>Available balance {acct.data && <Pill s={acct.data.status} />}</div>
            <div className="balance-big" style={{ marginTop: 2 }}>{acct.data ? <Money v={acct.data.balance} /> : <Skeleton h={36} w={220} />}</div>
          </div>
        </div>
      </section>
      <ErrorNote error={acct.error} />

      <div className="split">
        <section className="panel" aria-labelledby="hist-h">
          <div className="panel-head"><h2 id="hist-h">History</h2><span className="faint">Every line is one side of a double-entry pair</span></div>
          <ErrorNote error={error} retry={() => load()} />
          <div className="table-wrap">
            <table>
              <thead><tr><th>When</th><th>Counterparty</th><th>Reference</th><th className="num">Amount</th><th className="num">Balance</th></tr></thead>
              <tbody>
                {entries.length === 0 && loading ? <SkeletonRows rows={8} cols={5} /> : entries.length === 0 ? (
                  <tr><td colSpan={5}><Empty title="No activity yet">Deposits, transfers and trades on this account appear here.</Empty></td></tr>
                ) : entries.map((e) => (
                  <tr key={e.id}>
                    <td className="muted">{dateTime(e.createdAt)}</td>
                    <td><span className="acct"><Avatar name={personOf(e.counterparty)} size={30} /><span><span style={{ color: 'var(--text)' }}>{e.counterparty}</span><div className="cell-sub">{e.kind === 'TRADE' ? 'Trade settlement' : e.kind === 'REVERSAL' ? 'Reversal' : e.kind === 'DEPOSIT' ? 'Deposit' : 'Transfer'}</div></span></span></td>
                    <td>{e.reference ?? <span className="faint">—</span>}<div className="cell-sub"><CategoryTag category={e.category} source={e.categorySource} /> <span className="mono">{e.ref}</span></div></td>
                    <td className="num"><Money v={e.direction === 'DEBIT' ? -e.amount : e.amount} sign colour={e.direction === 'CREDIT'} /></td>
                    <td className="num muted"><Money v={e.balanceAfter} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {next && <div className="table-foot"><button className="btn small" disabled={loading} onClick={() => load(next)}>{loading ? 'Loading…' : 'Load older'}</button></div>}
        </section>

        <aside className="panel sticky" aria-labelledby="lim-h">
          <div className="panel-head"><h2 id="lim-h">Transfer limits</h2>{!edit && limits.data && <button className="btn small" onClick={() => setEdit({ daily: String(limits.data!.dailyLimit), perTxn: String(limits.data!.perTxnLimit) })}>Edit</button>}</div>
          <div className="panel-pad">
            {!limits.data ? <Skeleton h={48} /> : edit ? (
              <form className="form" onSubmit={saveLimits}>
                <label className="field"><span>Daily limit (₹)</span><input className="input" inputMode="decimal" value={edit.daily} onChange={(e) => setEdit({ ...edit, daily: e.target.value })} /></label>
                <label className="field"><span>Per transfer (₹)</span><input className="input" inputMode="decimal" value={edit.perTxn} onChange={(e) => setEdit({ ...edit, perTxn: e.target.value })} /><span className="hint">Can't be more than the daily limit</span></label>
                <div className="row end"><button type="button" className="btn" onClick={() => setEdit(null)}>Cancel</button><button className="btn primary" disabled={saving}>{saving ? 'Saving…' : 'Save limits'}</button></div>
              </form>
            ) : (
              <dl className="summary">
                <dt>Daily</dt><dd><Money v={limits.data.dailyLimit} /></dd>
                <dt>Per transfer</dt><dd><Money v={limits.data.perTxnLimit} /></dd>
              </dl>
            )}
            <p className="faint" style={{ fontSize: 12, marginTop: 12 }}>Limits are checked after the account is locked, so two transfers sent at the same moment can't add up past them.</p>
          </div>
        </aside>
      </div>
    </div>
  );
}

/** The person behind a counterparty label: "Anisha Saha ··0002" is Anisha Saha. */
function personOf(label: string) {
  return label.replace(/[^A-Za-z ]/g, ' ').trim().replace(/\s+/g, ' ');
}
