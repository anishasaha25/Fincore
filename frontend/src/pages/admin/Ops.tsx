import { Link, useNavigate } from 'react-router-dom';
import type { Flag, Overview, TxnRow } from '../../api/types';
import { Bars } from '../../components/charts';
import { activate, Empty, ErrorNote, Money, Pill, Skeleton, SkeletonRows, Track } from '../../components/ui';
import { ago, dateTime, titleCase } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Ops() {
  const nav = useNavigate();
  const o = useApi<Overview>('/api/admin/overview', 10000);
  const flags = useApi<Flag[]>('/api/admin/fraud/flags?view=open', 10000);
  const txns = useApi<TxnRow[]>('/api/admin/transactions?size=8', 10000);
  const d = o.data;

  return (
    <div className="page">
      <div className="page-head"><div><h1>Operations</h1><p>Refreshes every 10 seconds.</p></div></div>
      <ErrorNote error={o.error} retry={o.reload} />
      <dl className="figures">
        <div className="figure"><dt>Transactions today</dt><dd>{d ? d.transactionsToday : <Skeleton h={22} w={60} />}</dd>{d && <div className="sub faint">{d.successRate}% succeeded</div>}</div>
        <div className="figure"><dt>Settled volume today</dt><dd>{d ? <Money v={d.volumeToday} whole /> : <Skeleton h={22} w={120} />}</dd></div>
        <div className="figure"><dt>Failed today</dt><dd className={d?.failedToday ? 'loss' : ''}>{d ? d.failedToday : <Skeleton h={22} w={40} />}</dd></div>
        <div className="figure"><dt>Flags to review</dt><dd><Link to="/ops/fraud" className={d?.openFlags ? 'loss' : ''}>{d ? d.openFlags : '–'}</Link></dd></div>
        <div className="figure"><dt>Refunds waiting</dt><dd><Link to="/ops/refunds" className={d?.pendingRefunds ? '' : 'muted'} style={d?.pendingRefunds ? { color: 'var(--pending)' } : undefined}>{d ? d.pendingRefunds : '–'}</Link></dd></div>
        <div className="figure"><dt>Event backlog</dt><dd>{d ? d.outboxPending : '–'}</dd>{d && <div className={`sub ${d.outboxDead ? 'loss' : 'faint'}`}>{d.outboxDead} dead-lettered</div>}</div>
      </dl>

      <div className="split-wide section">
        <section className="panel" aria-labelledby="vol-h">
          <div className="panel-head"><h2 id="vol-h">Settled volume, last 14 days</h2><span className="faint">Red dot: days with failures</span></div>
          <div className="panel-pad">{d ? <Bars days={d.last14Days.map((x) => ({ ...x, volume: Number(x.volume) }))} /> : <Skeleton h={180} />}</div>
        </section>
        <section className="panel" aria-labelledby="fl-h">
          <div className="panel-head"><h2 id="fl-h">Newest flags</h2><Link to="/ops/fraud" className="muted">Review queue</Link></div>
          <div className="table-wrap"><table className="dense">
            <tbody>
              {flags.loading ? <SkeletonRows rows={5} cols={3} /> : flags.data?.length === 0 ? (
                <tr><td><Empty title="Queue is clear" /></td></tr>
              ) : flags.data?.slice(0, 6).map((f) => (
                <tr key={f.id} className="clickable" tabIndex={0} onKeyDown={activate} onClick={() => nav(`/ops/fraud?id=${f.id}`)}>
                  <td><Pill s={f.severity} label={titleCase(f.severity)} /></td>
                  <td>{titleCase(f.ruleCode)}<div className="cell-sub">{f.customerName} · {ago(f.createdAt)}</div></td>
                  <td className="num"><Money v={f.amount} /></td>
                </tr>
              ))}
            </tbody>
          </table></div>
        </section>
      </div>

      <section className="panel section" aria-labelledby="tx-h">
        <div className="panel-head"><h2 id="tx-h">Latest transactions</h2><Link to="/ops/transactions" className="muted">Monitor</Link></div>
        <div className="table-wrap"><table className="dense">
          <thead><tr><th>When</th><th>Reference</th><th>Customer</th><th>Status</th><th className="num">Amount</th></tr></thead>
          <tbody>{txns.loading ? <SkeletonRows rows={8} cols={5} /> : txns.data?.map((t) => (
            <tr key={t.id}>
              <td className="muted">{dateTime(t.createdAt)}</td>
              <td><span className="mono">{t.ref}</span> <span className="cell-sub">{titleCase(t.kind)}</span></td>
              <td>{t.customerName}</td>
              <td><Track status={t.status} failureCode={t.failureCode} /></td>
              <td className={`num ${t.status === 'FAILED' ? 'void' : ''}`}><Money v={t.amount} /></td>
            </tr>
          ))}</tbody>
        </table></div>
      </section>
    </div>
  );
}
