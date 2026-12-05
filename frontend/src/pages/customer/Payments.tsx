import { X } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { post } from '../../api/client';
import type { Account, Refund, Transfer } from '../../api/types';
import { activate, CategoryTag, Empty, ErrorNote, Money, Note, Pill, Skeleton, SkeletonRows, Timeline, Track, useToast } from '../../components/ui';
import { dateTime, titleCase } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Payments() {
  const [params, setParams] = useSearchParams();
  const selected = params.get('id');
  const list = useApi<Transfer[]>('/api/transfers?limit=200');
  const accounts = useApi<Account[]>('/api/accounts');
  const refunds = useApi<Refund[]>('/api/refund-requests');
  const mine = new Map(accounts.data?.map((a) => [a.id, a]) ?? []);

  return (
    <div className="page">
      <div className="page-head"><div><h1>Payments</h1><p>Every transfer, deposit, trade settlement and reversal on your accounts.</p></div></div>
      <div className={selected ? 'split' : ''}>
        <section className="panel">
          <ErrorNote error={list.error} retry={list.reload} />
          <div className="table-wrap">
            <table>
              <thead><tr><th>When</th><th>Details</th><th>Route</th><th>Status</th><th className="num">Amount</th></tr></thead>
              <tbody>
                {list.loading ? <SkeletonRows rows={10} cols={5} /> : list.data?.length === 0 ? (
                  <tr><td colSpan={5}><Empty title="No payments yet" /></td></tr>
                ) : list.data?.map((t) => {
                  const out = mine.has(t.fromAccountId) && !mine.has(t.toAccountId);
                  const into = !mine.has(t.fromAccountId) && mine.has(t.toAccountId);
                  return (
                    <tr key={t.id} className={`clickable ${selected === t.id ? 'selected' : ''}`} tabIndex={0} onKeyDown={activate} onClick={() => setParams({ id: t.id })}>
                      <td className="muted">{dateTime(t.createdAt)}</td>
                      <td>{t.reference ?? titleCase(t.kind)}<div className="cell-sub"><CategoryTag category={t.category} source={t.categorySource} /> <span className="mono">{t.ref}</span></div></td>
                      <td className="muted">{into ? 'Incoming' : out ? 'Outgoing' : 'Between your accounts'}</td>
                      <td><Track status={t.status} failureCode={t.failureCode} /></td>
                      <td className={`num ${t.status === 'FAILED' ? 'void' : ''}`}><Money v={out ? -t.amount : t.amount} sign={into || out} colour={into && t.status !== 'FAILED'} /></td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </section>
        {selected && <Detail id={selected} mine={mine} onClose={() => setParams({})} refunds={refunds.data ?? []} onRefund={refunds.reload} />}
      </div>

      {!!refunds.data?.length && (
        <section className="panel section" aria-labelledby="rf-h">
          <div className="panel-head"><h2 id="rf-h">Your refund requests</h2></div>
          <div className="table-wrap"><table>
            <thead><tr><th>Raised</th><th>Payment</th><th>Reason</th><th>Status</th><th>Decision</th></tr></thead>
            <tbody>{refunds.data.map((r) => (
              <tr key={r.id}>
                <td className="muted">{dateTime(r.createdAt)}</td>
                <td><span className="mono">{r.ref}</span> · <Money v={r.amount} /></td>
                <td>{r.reason}</td>
                <td><Pill s={r.status} /></td>
                <td className="muted">{r.decisionNote ?? (r.status === 'PENDING' ? 'Waiting for review' : '—')}</td>
              </tr>
            ))}</tbody>
          </table></div>
        </section>
      )}
    </div>
  );
}

function Detail({ id, mine, onClose, refunds, onRefund }: { id: string; mine: Map<number, Account>; onClose: () => void; refunds: Refund[]; onRefund: () => void }) {
  const toast = useToast();
  const t = useApi<Transfer>(`/api/transfers/${id}`);
  const [reason, setReason] = useState('');
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const existing = refunds.find((r) => r.transactionId === id);
  const canDispute = t.data && t.data.kind === 'TRANSFER' && t.data.status === 'SUCCESS' && mine.has(t.data.fromAccountId) && !existing;

  async function dispute(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    try {
      await post(`/api/transfers/${id}/refund-requests`, { reason });
      toast('success', 'Refund requested. An operations reviewer will decide.');
      setOpen(false);
      onRefund();
    } catch (err) {
      toast('error', (err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <aside className="panel sticky" aria-labelledby="pd-h">
      <div className="panel-head">
        <h2 id="pd-h">Payment</h2>
        <button className="btn ghost small" onClick={onClose} aria-label="Close details"><X aria-hidden="true" /></button>
      </div>
      <div className="panel-pad form">
        <ErrorNote error={t.error} />
        {!t.data ? <Skeleton h={160} /> : (
          <>
            <div className="balance-big"><Money v={t.data.amount} /></div>
            <dl className="summary">
              <dt>Reference</dt><dd className="mono">{t.data.ref}</dd>
              <dt>Type</dt><dd>{titleCase(t.data.kind)}</dd>
              {t.data.reference && <><dt>Note</dt><dd>{t.data.reference}</dd></>}
              <dt>From</dt><dd className="mono">{mine.get(t.data.fromAccountId)?.number ?? 'External'}</dd>
              <dt>To</dt><dd className="mono">{mine.get(t.data.toAccountId)?.number ?? 'External'}</dd>
              <dt>Created</dt><dd>{dateTime(t.data.createdAt)}</dd>
            </dl>
            <h3>Status</h3>
            <Timeline status={t.data.status} history={t.data.history ?? []} failureCode={t.data.failureCode} />
            {existing && <Note kind="info">Refund {existing.status.toLowerCase()}{existing.decisionNote ? `: ${existing.decisionNote}` : ''}.</Note>}
            {canDispute && !open && <button className="btn" onClick={() => setOpen(true)}>Request a refund</button>}
            {open && (
              <form className="form" onSubmit={dispute}>
                <label className="field"><span>What went wrong?</span><textarea className="input" required maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} /></label>
                <div className="row end"><button type="button" className="btn" onClick={() => setOpen(false)}>Cancel</button><button className="btn primary" disabled={busy || !reason.trim()}>{busy ? 'Sending…' : 'Send request'}</button></div>
              </form>
            )}
          </>
        )}
      </div>
    </aside>
  );
}
