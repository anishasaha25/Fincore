import { X } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { newKey, post } from '../../api/client';
import type { CustomerDetail, CustomerRow } from '../../api/types';
import { useAuth } from '../../auth/auth';
import { activate, Confirm, DialogSubject, Empty, ErrorNote, IdemKey, Money, Pill, Skeleton, SkeletonRows, useToast } from '../../components/ui';
import { date } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Customers() {
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState('');
  const list = useApi<CustomerRow[]>(`/api/admin/customers${q ? `?q=${encodeURIComponent(q)}` : ''}`);
  const selected = params.get('id');

  return (
    <div className="page">
      <div className="page-head"><div><h1>Customers</h1><p>Profiles, accounts and access.</p></div></div>
      <div className={selected ? 'split' : ''}>
        <section className="panel">
          <div className="panel-head"><input className="input" type="search" style={{ maxWidth: 320 }} placeholder="Search by name or email…" spellCheck={false} value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search customers" /></div>
          <ErrorNote error={list.error} retry={list.reload} />
          <div className="table-wrap"><table>
            <thead><tr><th>Name</th><th>Role</th><th className="num">Accounts</th><th className="num">Total balance</th><th className="num">Open flags</th><th>Status</th><th>Joined</th></tr></thead>
            <tbody>
              {list.loading ? <SkeletonRows rows={6} cols={7} /> : list.data?.length === 0 ? (
                <tr><td colSpan={7}><Empty title="No one matches that search" /></td></tr>
              ) : list.data?.map((c) => (
                <tr key={c.id} className={`clickable ${selected === String(c.id) ? 'selected' : ''}`} tabIndex={0} onKeyDown={activate} onClick={() => setParams({ id: String(c.id) })}>
                  <td>{c.fullName}<div className="cell-sub">{c.email}</div></td>
                  <td className="muted">{c.role === 'CUSTOMER' ? 'Customer' : c.role === 'ADMIN' ? 'Admin' : 'Auditor'}</td>
                  <td className="num">{c.accounts}</td>
                  <td className="num"><Money v={c.totalBalance} /></td>
                  <td className={`num ${c.openFlags ? 'loss' : 'faint'}`}>{c.openFlags || '—'}</td>
                  <td><Pill s={c.status} /></td>
                  <td className="muted">{date(c.createdAt)}</td>
                </tr>
              ))}
            </tbody>
          </table></div>
        </section>
        {selected && <Detail id={selected} onClose={() => setParams({})} onChange={list.reload} />}
      </div>
    </div>
  );
}

function Detail({ id, onClose, onChange }: { id: string; onClose: () => void; onChange: () => void }) {
  const { me } = useAuth();
  const toast = useToast();
  const d = useApi<CustomerDetail>(`/api/admin/customers/${id}`);
  const [statusDlg, setStatusDlg] = useState(false);
  const [dep, setDep] = useState({ account: '', amount: '', reference: '' });
  const [key, setKey] = useState(newKey);
  const [busy, setBusy] = useState(false);
  const admin = me?.role === 'ADMIN';
  const c = d.data?.customer;
  const suspend = c?.status === 'ACTIVE';

  async function setStatus() {
    setBusy(true);
    try {
      await post(`/api/admin/customers/${id}/status`, { status: suspend ? 'SUSPENDED' : 'ACTIVE' });
      toast('success', suspend ? `${c?.fullName} suspended. Their sessions were revoked.` : `${c?.fullName} restored`);
      d.reload();
      onChange();
    } catch (e) {
      toast('error', (e as Error).message);
    } finally {
      setBusy(false);
      setStatusDlg(false);
    }
  }

  async function deposit(e: FormEvent) {
    e.preventDefault();
    const account = dep.account || String(d.data?.accounts[0]?.id ?? '');
    setBusy(true);
    try {
      const r = await post(`/api/admin/accounts/${account}/deposits`, { amount: dep.amount, reference: dep.reference || 'Branch deposit' }, key);
      toast('success', r.replayed ? 'Already deposited: not repeated' : 'Deposit posted');
      setDep({ account, amount: '', reference: '' });
      setKey(newKey());
      d.reload();
      onChange();
    } catch (err) {
      toast('error', (err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <aside className="panel sticky" aria-labelledby="cd-h">
      <div className="panel-head">
        <h2 id="cd-h">{c?.fullName ?? 'Customer'}</h2>
        <button className="btn ghost small" onClick={onClose} aria-label="Close"><X aria-hidden="true" /></button>
      </div>
      <div className="panel-pad form">
        <ErrorNote error={d.error} />
        {!d.data ? <Skeleton h={160} /> : (
          <>
            <dl className="summary">
              <dt>Email</dt><dd>{c!.email}</dd>
              <dt>Status</dt><dd><Pill s={c!.status} /></dd>
              <dt>Customer since</dt><dd>{date(c!.createdAt)}</dd>
            </dl>
            <table className="dense">
              <thead><tr><th>Account</th><th className="num">Balance</th></tr></thead>
              <tbody>{d.data.accounts.length === 0 ? <tr><td colSpan={2} className="faint">No accounts</td></tr> : d.data.accounts.map((a) => (
                <tr key={a.id}><td className="mono">{a.number}<div className="cell-sub">{a.kind === 'SAVINGS' ? 'Savings' : 'Current'}</div></td><td className="num"><Money v={a.balance} /></td></tr>
              ))}</tbody>
            </table>
            {admin && c!.role === 'CUSTOMER' && d.data.accounts.length > 0 && (
              <form className="form" onSubmit={deposit}>
                <h3>Deposit funds</h3>
                <select className="select" value={dep.account || String(d.data.accounts[0].id)} onChange={(e) => setDep({ ...dep, account: e.target.value })} aria-label="Account">
                  {d.data.accounts.map((a) => <option key={a.id} value={a.id}>{a.number}</option>)}
                </select>
                <input className="input" inputMode="decimal" placeholder="Amount (₹)" value={dep.amount} onChange={(e) => setDep({ ...dep, amount: e.target.value.trim() })} aria-label="Amount" />
                <input className="input" placeholder="Reference" value={dep.reference} onChange={(e) => setDep({ ...dep, reference: e.target.value })} aria-label="Reference" />
                <div className="row between"><IdemKey value={key} /><button className="btn primary" disabled={busy || !/^\d+(\.\d{1,2})?$/.test(dep.amount) || Number(dep.amount) <= 0}>Post deposit</button></div>
              </form>
            )}
            {admin && c!.role === 'CUSTOMER' && (
              <button className={`btn ${suspend ? 'danger' : 'ok'}`} onClick={() => setStatusDlg(true)}>{suspend ? 'Suspend customer' : 'Restore access'}</button>
            )}
          </>
        )}
      </div>
      <Confirm open={statusDlg} title={suspend ? 'Suspend customer' : 'Restore access'} confirmLabel={suspend ? 'Suspend' : 'Restore access'}
        tone={suspend ? 'danger' : 'ok'} busy={busy} onConfirm={setStatus} onClose={() => setStatusDlg(false)}>
        {c && <DialogSubject name={c.fullName} meta={c.email} />}
        <p className="dlg-text">{suspend ? 'They are signed out everywhere, and transfers and orders are refused until you restore access. Balances are not changed.' : 'They can sign in and move money again.'}</p>
      </Confirm>
    </aside>
  );
}
