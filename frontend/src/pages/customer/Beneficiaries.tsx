import { Trash2, UserPlus } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { del, post } from '../../api/client';
import type { Beneficiary } from '../../api/types';
import { Confirm, DialogSubject, Empty, ErrorNote, SkeletonRows, useToast } from '../../components/ui';
import { date } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Beneficiaries() {
  const toast = useToast();
  const list = useApi<Beneficiary[]>('/api/beneficiaries');
  const [f, setF] = useState({ accountNumber: '', nickname: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const [removing, setRemoving] = useState<Beneficiary | null>(null);
  const valid = /^FC\d{10}$/.test(f.accountNumber.trim().toUpperCase()) && f.nickname.trim().length > 0;

  async function add(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await post('/api/beneficiaries', { accountNumber: f.accountNumber.trim().toUpperCase(), nickname: f.nickname.trim() });
      toast('success', `${f.nickname.trim()} added`);
      setF({ accountNumber: '', nickname: '' });
      list.reload();
    } catch (err) {
      setError(err as Error);
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (!removing) return;
    setBusy(true);
    try {
      await del(`/api/beneficiaries/${removing.id}`);
      toast('success', `${removing.nickname} removed`);
      list.reload();
    } catch (err) {
      toast('error', (err as Error).message);
    } finally {
      setBusy(false);
      setRemoving(null);
    }
  }

  return (
    <div className="page">
      <div className="page-head"><div><h1>Beneficiaries</h1><p>People you can send money to. Large payments to someone added in the last 24 hours are reviewed.</p></div></div>
      <div className="split">
        <section className="panel">
          <ErrorNote error={list.error} retry={list.reload} />
          <div className="table-wrap"><table>
            <thead><tr><th>Name</th><th>Account</th><th>Added</th><th /></tr></thead>
            <tbody>
              {list.loading ? <SkeletonRows rows={3} cols={4} /> : list.data?.length === 0 ? (
                <tr><td colSpan={4}><Empty title="No beneficiaries yet">Add someone with their FinCore account number to send them money.</Empty></td></tr>
              ) : list.data?.map((b) => (
                <tr key={b.id}>
                  <td>{b.nickname}</td>
                  <td className="mono muted">{b.accountNumberMasked}</td>
                  <td className="muted when">{date(b.createdAt)}</td>
                  <td className="num"><button className="btn ghost small" onClick={() => setRemoving(b)} aria-label={`Remove ${b.nickname}`}><Trash2 aria-hidden="true" /></button></td>
                </tr>
              ))}
            </tbody>
          </table></div>
        </section>
        <aside className="panel sticky">
          <div className="panel-head"><h2>Add a beneficiary</h2></div>
          <form className="panel-pad form" onSubmit={add} noValidate>
            <label className="field"><span>Account number</span><input className="input mono" placeholder="FC4000000003" spellCheck={false} autoComplete="off" value={f.accountNumber} onChange={(e) => setF({ ...f, accountNumber: e.target.value })} /></label>
            <label className="field"><span>Name to show</span><input className="input" maxLength={60} value={f.nickname} onChange={(e) => setF({ ...f, nickname: e.target.value })} /></label>
            <ErrorNote error={error} />
            <button className="btn primary" disabled={!valid || busy}><UserPlus aria-hidden="true" /> {busy ? 'Adding…' : 'Add beneficiary'}</button>
            <p className="faint" style={{ fontSize: 12 }}>Demo accounts: Biswanath FC4000000003, Priya FC4000000004.</p>
          </form>
        </aside>
      </div>
      <Confirm open={!!removing} title="Remove beneficiary" confirmLabel="Remove beneficiary" tone="danger" busy={busy} onConfirm={remove} onClose={() => setRemoving(null)}>
        {removing && <DialogSubject name={removing.nickname} meta={`Account ${removing.accountNumberMasked}`} />}
        <p className="dlg-text">You won't be able to send them money until you add them again. Past payments stay in your history.</p>
      </Confirm>
    </div>
  );
}
