import { ChevronDown, ChevronRight } from 'lucide-react';
import { Fragment, useEffect, useState } from 'react';
import { get } from '../../api/client';
import type { AuditPage, AuditRow } from '../../api/types';
import { activate, Empty, ErrorNote, SkeletonRows } from '../../components/ui';
import { dateTime } from '../../lib/format';

const TYPES = ['', 'transaction', 'account', 'customer', 'fraud_flag', 'fraud_rule', 'refund_request', 'recon_run', 'order', 'beneficiary'];

function pretty(s?: string) {
  if (!s) return '—';
  try { return JSON.stringify(JSON.parse(s), null, 2); } catch { return s; }
}

export function Audit() {
  const [type, setType] = useState('');
  const [rows, setRows] = useState<AuditRow[]>([]);
  const [next, setNext] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<Error | null>(null);
  const [open, setOpen] = useState<number | null>(null);

  async function load(before?: number) {
    setLoading(true);
    try {
      const p = await get<AuditPage>(`/api/admin/audit-logs?size=50${type ? `&entityType=${type}` : ''}${before ? `&before=${before}` : ''}`);
      setRows((r) => (before ? [...r, ...p.items] : p.items));
      setNext(p.nextBefore);
      setError(null);
    } catch (e) {
      setError(e as Error);
    } finally {
      setLoading(false);
    }
  }
  useEffect(() => { void load(); }, [type]);

  return (
    <div className="page">
      <div className="page-head"><div><h1>Audit log</h1><p>Append-only. Each row is written in the same database transaction as the change it records.</p></div></div>
      <section className="panel">
        <div className="panel-head">
          <select className="select" style={{ width: 'auto' }} value={type} onChange={(e) => setType(e.target.value)} aria-label="Entity type">
            {TYPES.map((t) => <option key={t} value={t}>{t ? t.replace('_', ' ') : 'All entities'}</option>)}
          </select>
        </div>
        <ErrorNote error={error} retry={() => load()} />
        <div className="table-wrap"><table className="dense">
          <thead><tr><th /><th>When</th><th>Action</th><th>Entity</th><th>Actor</th><th>Correlation</th></tr></thead>
          <tbody>
            {loading && rows.length === 0 ? <SkeletonRows rows={12} cols={6} /> : rows.length === 0 ? (
              <tr><td colSpan={6}><Empty title="No entries for this filter" /></td></tr>
            ) : rows.map((r) => (
              <Fragment key={r.id}>
                <tr className="clickable" tabIndex={0} onKeyDown={activate} onClick={() => setOpen(open === r.id ? null : r.id)} aria-expanded={open === r.id}>
                  <td style={{ width: 28 }}>{open === r.id ? <ChevronDown size={15} aria-hidden="true" /> : <ChevronRight size={15} aria-hidden="true" />}</td>
                  <td className="muted">{dateTime(r.createdAt)}</td>
                  <td className="mono">{r.action}</td>
                  <td>{r.entityType.replace('_', ' ')} <span className="mono faint">{r.entityId.length > 12 ? r.entityId.slice(0, 8) : r.entityId}</span></td>
                  <td>{r.actorRole ? `${r.actorRole.toLowerCase()} #${r.actorId}` : 'system'}</td>
                  <td className="mono faint">{r.correlationId?.slice(0, 8) ?? '—'}</td>
                </tr>
                {open === r.id && (
                  <tr><td colSpan={6} style={{ background: 'var(--panel-2)' }}>
                    <div className="grid cols-2" style={{ padding: '8px 0' }}>
                      <div><div className="cell-sub" style={{ marginBottom: 4 }}>Before</div><pre className="json">{pretty(r.beforeState)}</pre></div>
                      <div><div className="cell-sub" style={{ marginBottom: 4 }}>After</div><pre className="json">{pretty(r.afterState)}</pre></div>
                    </div>
                  </td></tr>
                )}
              </Fragment>
            ))}
          </tbody>
        </table></div>
        {next && <div className="table-foot"><button className="btn small" disabled={loading} onClick={() => load(next)}>{loading ? 'Loading…' : 'Load older'}</button></div>}
      </section>
    </div>
  );
}
