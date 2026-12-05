import { ShieldAlert } from 'lucide-react';
import { useEffect, useState } from 'react';
import { get } from '../../api/client';
import type { TxnRow } from '../../api/types';
import { Empty, ErrorNote, Money, SkeletonRows, Track } from '../../components/ui';
import { dateTime, titleCase } from '../../lib/format';

export function Transactions() {
  const [f, setF] = useState({ status: '', kind: '', minAmount: '', q: '' });
  const [rows, setRows] = useState<TxnRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<Error | null>(null);
  const [more, setMore] = useState(false);

  const qs = (before?: string) => {
    const p = new URLSearchParams({ size: '100' });
    Object.entries(f).forEach(([k, v]) => v && p.set(k, v));
    if (before) p.set('before', before);
    return `/api/admin/transactions?${p}`;
  };

  async function load(before?: string) {
    setLoading(true);
    try {
      const page = await get<TxnRow[]>(qs(before));
      setRows((r) => (before ? [...r, ...page] : page));
      setMore(page.length === 100);
      setError(null);
    } catch (e) {
      setError(e as Error);
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    const id = window.setTimeout(() => void load(), 250); // debounce typing
    return () => window.clearTimeout(id);
  }, [f.status, f.kind, f.minAmount, f.q]);

  return (
    <div className="page">
      <div className="page-head"><div><h1>Transaction monitor</h1><p>Every money movement across all customers, newest first.</p></div></div>
      <section className="panel">
        <div className="panel-head">
          <div className="filters">
            <input className="input" type="search" placeholder="Reference, customer or account…" spellCheck={false} value={f.q} onChange={(e) => setF({ ...f, q: e.target.value })} aria-label="Search" />
            <select className="select" value={f.status} onChange={(e) => setF({ ...f, status: e.target.value })} aria-label="Status">
              <option value="">Any status</option>
              {['SUCCESS', 'FAILED', 'REVERSED', 'PROCESSING'].map((s) => <option key={s} value={s}>{s === 'SUCCESS' ? 'Settled' : titleCase(s)}</option>)}
            </select>
            <select className="select" value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })} aria-label="Type">
              <option value="">Any type</option>
              {['TRANSFER', 'DEPOSIT', 'TRADE', 'REVERSAL'].map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
            </select>
            <input className="input" inputMode="decimal" placeholder="Minimum ₹" value={f.minAmount} onChange={(e) => setF({ ...f, minAmount: e.target.value.replace(/[^\d.]/g, '') })} aria-label="Minimum amount" style={{ width: 120, minWidth: 0 }} />
          </div>
          <span className="faint">{rows.length} shown</span>
        </div>
        <ErrorNote error={error} retry={() => load()} />
        <div className="table-wrap"><table className="dense">
          <thead><tr><th>When</th><th>Reference</th><th>Customer</th><th>From → to</th><th>Status</th><th className="num">Amount</th><th /></tr></thead>
          <tbody>
            {loading && rows.length === 0 ? <SkeletonRows rows={12} cols={7} /> : rows.length === 0 ? (
              <tr><td colSpan={7}><Empty title="No transactions match">Clear a filter to widen the search.</Empty></td></tr>
            ) : rows.map((t) => (
              <tr key={t.id}>
                <td className="muted">{dateTime(t.createdAt)}</td>
                <td><span className="mono">{t.ref}</span><div className="cell-sub">{titleCase(t.kind)}</div></td>
                <td>{t.customerName}</td>
                <td className="mono muted" style={{ fontSize: 12 }}>{t.fromAccount} → {t.toAccount}</td>
                <td><Track status={t.status} failureCode={t.failureCode} /></td>
                <td className={`num ${t.status === 'FAILED' ? 'void' : ''}`}><Money v={t.amount} /></td>
                <td>{t.flags > 0 && <span className="loss" title={`${t.flags} fraud flag(s)`}><ShieldAlert size={15} aria-label={`${t.flags} flags`} /></span>}</td>
              </tr>
            ))}
          </tbody>
        </table></div>
        {more && <div className="table-foot"><button className="btn small" disabled={loading} onClick={() => load(rows[rows.length - 1].createdAt)}>{loading ? 'Loading…' : 'Load older'}</button></div>}
      </section>
    </div>
  );
}
