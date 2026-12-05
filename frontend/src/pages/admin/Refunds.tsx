import { useState } from 'react';
import { post } from '../../api/client';
import type { Refund } from '../../api/types';
import { useAuth } from '../../auth/auth';
import { Confirm, DialogAmount, DialogRows, Empty, ErrorNote, Money, Pill, SkeletonRows, useToast } from '../../components/ui';
import { dateTime } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Refunds() {
  const { me } = useAuth();
  const toast = useToast();
  const [status, setStatus] = useState('PENDING');
  const list = useApi<Refund[]>(`/api/admin/refunds?status=${status}`);
  const [act, setAct] = useState<{ r: Refund; approve: boolean } | null>(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);

  async function decide() {
    if (!act) return;
    setBusy(true);
    try {
      await post(`/api/admin/refunds/${act.r.id}/${act.approve ? 'approve' : 'reject'}`, { note: note || undefined });
      toast('success', act.approve ? `Refunded ₹${act.r.amount}. The payment was reversed.` : 'Request rejected');
      list.reload();
      setAct(null);
      setNote('');
    } catch (e) {
      toast('error', (e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="page">
      <div className="page-head">
        <div><h1>Refunds</h1><p>Customer disputes on settled transfers. Approving posts a reversal with compensating ledger entries.</p></div>
        <div className="segmented" role="group" aria-label="Filter">
          {[['PENDING', 'Waiting'], ['ALL', 'All']].map(([k, l]) => <button key={k} aria-pressed={status === k} onClick={() => setStatus(k)}>{l}</button>)}
        </div>
      </div>
      <section className="panel">
        <ErrorNote error={list.error} retry={list.reload} />
        <div className="table-wrap"><table>
          <thead><tr><th>Raised</th><th>Customer</th><th>Payment</th><th>Reason</th><th className="num">Amount</th><th>Status</th><th /></tr></thead>
          <tbody>
            {list.loading ? <SkeletonRows rows={4} cols={7} /> : list.data?.length === 0 ? (
              <tr><td colSpan={7}><Empty title="No refund requests waiting" /></td></tr>
            ) : list.data?.map((r) => (
              <tr key={r.id}>
                <td className="muted">{dateTime(r.createdAt)}</td>
                <td>{r.requestedBy}</td>
                <td className="mono">{r.ref}<div className="cell-sub">to {r.toAccount}</div></td>
                <td>{r.reason}{r.decisionNote && <div className="cell-sub">Decision: {r.decisionNote}</div>}</td>
                <td className="num"><Money v={r.amount} /></td>
                <td><Pill s={r.status} /></td>
                <td className="num">{r.status === 'PENDING' && me?.role === 'ADMIN' && (
                  <div className="row end">
                    <button className="btn small danger" onClick={() => setAct({ r, approve: false })}>Reject</button>
                    <button className="btn small ok" onClick={() => setAct({ r, approve: true })}>Approve</button>
                  </div>
                )}</td>
              </tr>
            ))}
          </tbody>
        </table></div>
      </section>
      <Confirm open={!!act} title={act?.approve ? 'Approve refund' : 'Reject refund'} confirmLabel={act?.approve ? 'Approve and reverse' : 'Reject refund'}
        tone={act?.approve ? 'ok' : 'danger'} busy={busy} onConfirm={decide} onClose={() => setAct(null)}>
        {act && (
          <>
            <DialogAmount label={act.approve ? 'Goes back to the customer' : 'Refund requested'} v={act.r.amount} />
            <DialogRows rows={[['Requested by', act.r.requestedBy], ['Payment', <span className="mono">{act.r.ref}</span>], ['Reason', act.r.reason]]} />
            {act.approve && <p className="dlg-small">Reversed from {act.r.toAccount}. If that account no longer holds the money, the reversal is refused and nothing changes.</p>}
          </>
        )}
        <label className="field"><span>Note {act?.approve ? <span className="hint">optional</span> : <span className="hint">required</span>}</span><textarea className="input" value={note} maxLength={200} onChange={(e) => setNote(e.target.value)} /></label>
      </Confirm>
    </div>
  );
}
