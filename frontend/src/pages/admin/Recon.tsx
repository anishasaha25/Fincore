import { Download, Upload } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { ApiError, download, request } from '../../api/client';
import type { CustomerDetail, CustomerRow, Missing, ReconLine, ReconRun } from '../../api/types';
import { useAuth } from '../../auth/auth';
import { activate, Empty, ErrorNote, Money, Note, Pill, Skeleton, SkeletonRows, useToast } from '../../components/ui';
import { date, dateTime, titleCase } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Recon() {
  const { me } = useAuth();
  const runs = useApi<ReconRun[]>('/api/admin/recon/runs');
  const [selected, setSelected] = useState<number | null>(null);
  const run = selected ?? runs.data?.[0]?.id ?? null;

  return (
    <div className="page">
      <div className="page-head"><div><h1>Reconciliation</h1><p>Compare a bank statement with the ledger. Rows match exactly on reference, then on amount within two days.</p></div></div>
      {me?.role === 'ADMIN' && <UploadPanel onDone={(id) => { runs.reload(); setSelected(id); }} />}
      <section className="panel section">
        <div className="panel-head"><h2>Runs</h2></div>
        <ErrorNote error={runs.error} retry={runs.reload} />
        <div className="table-wrap"><table className="dense">
          <thead><tr><th>Run</th><th>Account</th><th>Statement</th><th className="num">Rows</th><th className="num">Exact</th><th className="num">Fuzzy</th><th className="num">Unmatched</th><th className="num">Duplicates</th><th className="num">Missing</th><th className="num">Time</th></tr></thead>
          <tbody>
            {runs.loading ? <SkeletonRows rows={3} cols={10} /> : runs.data?.length === 0 ? (
              <tr><td colSpan={10}><Empty title="No runs yet">Download a sample statement above, then upload it to see every outcome.</Empty></td></tr>
            ) : runs.data?.map((r) => (
              <tr key={r.id} className={`clickable ${run === r.id ? 'selected' : ''}`} tabIndex={0} onKeyDown={activate} onClick={() => setSelected(r.id)}>
                <td>#{r.id}<div className="cell-sub">{dateTime(r.createdAt)}</div></td>
                <td className="mono">{r.accountNumber}</td>
                <td>{r.fileName}<div className="cell-sub">{date(r.periodFrom)} to {date(r.periodTo)}</div></td>
                <td className="num">{r.rowCount.toLocaleString('en-IN')}</td>
                <td className="num gain">{r.matchedExact.toLocaleString('en-IN')}</td>
                <td className="num" style={{ color: 'var(--pending)' }}>{r.matchedFuzzy.toLocaleString('en-IN')}</td>
                <td className={`num ${r.unmatched ? 'loss' : 'faint'}`}>{r.unmatched}</td>
                <td className={`num ${r.duplicates ? 'loss' : 'faint'}`}>{r.duplicates}</td>
                <td className={`num ${r.missingFromStatement ? 'loss' : 'faint'}`}>{r.missingFromStatement}</td>
                <td className="num muted">{r.durationMs} ms</td>
              </tr>
            ))}
          </tbody>
        </table></div>
      </section>
      {run && <RunDetail id={run} />}
    </div>
  );
}

function UploadPanel({ onDone }: { onDone: (id: number) => void }) {
  const toast = useToast();
  const customers = useApi<CustomerRow[]>('/api/admin/customers');
  const [cust, setCust] = useState('');
  const custId = cust || String(customers.data?.find((c) => c.role === 'CUSTOMER' && c.accounts > 0)?.id ?? '');
  const detail = useApi<CustomerDetail>(custId ? `/api/admin/customers/${custId}` : null);
  const [acct, setAcct] = useState('');
  const acctId = detail.data?.accounts.some((a) => String(a.id) === acct) ? acct : String(detail.data?.accounts[0]?.id ?? '');
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!file || !acctId) return;
    setBusy(true);
    setError(null);
    const form = new FormData();
    form.append('file', file);
    try {
      const r = await request<ReconRun>(`/api/admin/recon/runs?accountId=${acctId}`, { form });
      toast('success', `Reconciled ${r.data.rowCount} rows in ${r.data.durationMs} ms`);
      onDone(r.data.id);
    } catch (err) {
      setError(err as Error);
    } finally {
      setBusy(false);
    }
  }

  async function sample() {
    try {
      await download(`/api/admin/recon/sample-statement.csv?accountId=${acctId}&days=120`, `statement-${acctId}.csv`);
    } catch (err) {
      toast('error', err instanceof ApiError ? err.message : 'Could not build a sample');
    }
  }

  return (
    <section className="panel">
      <div className="panel-head"><h2>New run</h2></div>
      <form className="panel-pad" onSubmit={submit}>
        <div className="grid cols-3" style={{ alignItems: 'end' }}>
          <label className="field"><span>Customer</span>
            <select className="select" value={custId} onChange={(e) => { setCust(e.target.value); setAcct(''); }}>
              {customers.data?.filter((c) => c.role === 'CUSTOMER').map((c) => <option key={c.id} value={c.id}>{c.fullName}</option>)}
            </select>
          </label>
          <label className="field"><span>Account</span>
            {detail.loading ? <Skeleton h={36} /> : (
              <select className="select" value={acctId} onChange={(e) => setAcct(e.target.value)}>
                {detail.data?.accounts.map((a) => <option key={a.id} value={a.id}>{a.number}</option>)}
              </select>
            )}
          </label>
          <label className="field"><span>Statement (CSV: date, amount, reference)</span>
            <input className="input" type="file" accept=".csv,text/csv" onChange={(e) => setFile(e.target.files?.[0] ?? null)} style={{ paddingTop: 6 }} />
          </label>
        </div>
        {error && <div style={{ marginTop: 12 }}><ErrorNote error={error} /></div>}
        <div className="row between" style={{ marginTop: 16 }}>
          <button type="button" className="btn ghost" onClick={sample} disabled={!acctId}><Download aria-hidden="true" /> Download a sample statement for this account</button>
          <button className="btn primary" disabled={!file || !acctId || busy}><Upload aria-hidden="true" /> {busy ? 'Reconciling…' : 'Run reconciliation'}</button>
        </div>
      </form>
    </section>
  );
}

function RunDetail({ id }: { id: number }) {
  const [outcome, setOutcome] = useState('');
  const lines = useApi<ReconLine[]>(`/api/admin/recon/runs/${id}/lines${outcome ? `?outcome=${outcome}` : ''}`);
  const missing = useApi<Missing[]>(`/api/admin/recon/runs/${id}/missing`);
  const toast = useToast();

  return (
    <div className="split-wide section">
      <section className="panel">
        <div className="panel-head">
          <h2>Run #{id}: statement lines</h2>
          <div className="row">
            <select className="select" style={{ width: 'auto', height: 30 }} value={outcome} onChange={(e) => setOutcome(e.target.value)} aria-label="Outcome">
              <option value="">All outcomes</option>
              {['EXACT', 'FUZZY', 'UNMATCHED', 'DUPLICATE'].map((o) => <option key={o} value={o}>{titleCase(o)}</option>)}
            </select>
            <button className="btn small" onClick={() => download(`/api/admin/recon/runs/${id}/report.csv`, `recon-run-${id}.csv`).catch((e) => toast('error', e.message))}><Download aria-hidden="true" /> Export report</button>
          </div>
        </div>
        <div className="table-wrap" style={{ maxHeight: 520, overflowY: 'auto' }}><table className="dense">
          <thead><tr><th>Line</th><th>Date</th><th>Reference</th><th className="num">Amount</th><th>Outcome</th><th>Matched to</th></tr></thead>
          <tbody>
            {lines.loading ? <SkeletonRows rows={8} cols={6} /> : lines.data?.slice(0, 500).map((l) => (
              <tr key={l.lineNo}>
                <td className="faint">{l.lineNo}</td>
                <td className="muted when">{date(l.valueDate)}</td>
                <td className="mono">{l.reference ?? <span className="faint">none</span>}</td>
                <td className="num"><Money v={l.amount} sign colour={l.amount > 0} /></td>
                <td><Pill s={l.outcome} />{l.note && <div className="cell-sub">{l.note}</div>}</td>
                <td className="mono muted">{l.ref ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table></div>
        {lines.data && lines.data.length > 500 && <div className="table-foot faint">Showing 500 of {lines.data.length.toLocaleString('en-IN')}. Export the report for every line.</div>}
      </section>
      <section className="panel">
        <div className="panel-head"><h2>In the ledger, not on the statement</h2></div>
        {missing.data?.length === 0 ? <div className="panel-pad"><Note kind="success">Every ledger entry in the statement period appears on the statement.</Note></div> : (
          <div className="table-wrap" style={{ maxHeight: 520, overflowY: 'auto' }}><table className="dense">
            <thead><tr><th>Date</th><th>Reference</th><th className="num">Amount</th></tr></thead>
            <tbody>{missing.loading ? <SkeletonRows rows={4} cols={3} /> : missing.data?.map((m) => (
              <tr key={m.transactionId}><td className="muted">{date(m.date)}</td><td className="mono">{m.ref}<div className="cell-sub">{titleCase(m.kind)}</div></td><td className="num"><Money v={m.amount} sign colour={m.amount > 0} /></td></tr>
            ))}</tbody>
          </table></div>
        )}
      </section>
    </div>
  );
}
