import { ArrowUpRight, ChevronRight, LineChart as TradeIcon, Plus, UserPlus } from 'lucide-react';
import { Link, useNavigate } from 'react-router-dom';
import { post } from '../../api/client';
import type { Account, PerfPoint, Portfolio, Spending, Transfer } from '../../api/types';
import { ASK_SHORTCUT, useAssistant } from '../../components/Assistant';
import { AiIcon } from '../../components/AiMark';
import { useAuth } from '../../auth/auth';
import { LineChart, Ring } from '../../components/charts';
import { Rosette } from '../../components/guilloche';
import { activate, CategoryTag, Empty, ErrorNote, Money, Skeleton, SkeletonRows, Track, useToast } from '../../components/ui';
import { dateTime, maskAccount, pct } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Overview() {
  const { me } = useAuth();
  const nav = useNavigate();
  const toast = useToast();
  const accounts = useApi<Account[]>('/api/accounts');
  const payments = useApi<Transfer[]>('/api/transfers?limit=8');
  const portfolio = useApi<Portfolio>('/api/invest/portfolio', 10000);
  const perf = useApi<PerfPoint[]>('/api/invest/performance?days=90');
  const spend = useApi<Spending>('/api/insights/spending?days=30', 30000);
  const ask = useAssistant();

  const total = accounts.data?.reduce((s, a) => s + Number(a.balance), 0) ?? 0;
  const byId = new Map(accounts.data?.map((a) => [a.id, a]) ?? []);
  const first = me?.fullName.split(' ')[0];

  async function openCurrent() {
    try {
      await post('/api/accounts', { kind: 'CURRENT' });
      toast('success', 'Current account opened');
      accounts.reload();
    } catch (e) {
      toast('error', (e as Error).message);
    }
  }

  return (
    <div className="page">
      <div className="page-head">
        <h1>Welcome, {first}</h1>
      </div>

      <div className="actions">
        <Link className="btn primary" to="/transfer"><ArrowUpRight aria-hidden="true" /> Send money</Link>
        <Link className="btn" to="/beneficiaries"><UserPlus aria-hidden="true" /> Add beneficiary</Link>
        <Link className="btn" to="/invest"><TradeIcon aria-hidden="true" /> Trade</Link>
        <button className="btn ask-pill" onClick={() => ask()}><AiIcon size={16} /> Ask FinCore <kbd>{ASK_SHORTCUT}</kbd></button>
      </div>

      <div className="split-even">
        <section className="panel leaf" aria-labelledby="acc-h">
          <div className="leaf-head">
            <div>
              <h2 id="acc-h">Cash balance</h2>
              <div className="balance-big" style={{ marginTop: 4 }}>{accounts.loading ? <Skeleton h={36} w={240} /> : <Money v={total} />}</div>
            </div>
          </div>
          <div className="leaf-meta">
            <span>{accounts.data ? `${accounts.data.length} ${accounts.data.length === 1 ? 'account' : 'accounts'}` : ' '}</span>
          </div>
          <ErrorNote error={accounts.error} retry={accounts.reload} />
          <ul className="acct-list" aria-label="Accounts">
            {accounts.loading ? (
              <li style={{ padding: 12 }}><Skeleton h={34} /></li>
            ) : accounts.data?.map((a) => (
              <li key={a.id}>
                <Link to={`/accounts/${a.id}`}>
                  <span className="seal"><Rosette seed={a.number} size={26} layers={3} /></span>
                  <span>
                    <span className="acct-name">{a.kind === 'SAVINGS' ? 'Savings' : 'Current'}</span>
                    <span className="acct-no"> · {maskAccount(a.number)}</span>
                  </span>
                  <span className="num"><Money v={a.balance} /> <ChevronRight size={15} aria-hidden="true" style={{ verticalAlign: -2, color: 'var(--text-4)' }} /></span>
                </Link>
              </li>
            ))}
          </ul>
          <div className="leaf-foot">
            <span className="faint">Savings and current accounts, each with its own limits</span>
            <button className="btn small" onClick={openCurrent}><Plus aria-hidden="true" /> Open account</button>
          </div>
        </section>

        <section className="panel leaf" aria-labelledby="pf-h">
          <div className="leaf-head">
            <div>
              <h2 id="pf-h">Investments</h2>
              <div className="balance-big" style={{ marginTop: 4 }}>{portfolio.data ? <Money v={portfolio.data.marketValue} /> : <Skeleton h={36} w={220} />}</div>
            </div>
            <Link className="btn small" to="/invest">View portfolio</Link>
          </div>
          {portfolio.data && (
            <div className="leaf-meta">
              <span><Money v={portfolio.data.unrealized} sign colour /> <span className="faint">({pct(portfolio.data.unrealizedPct)}) unrealized</span></span>
              <span><Money v={portfolio.data.dayChange} sign colour /> <span className="faint">today</span></span>
            </div>
          )}
          <div style={{ padding: '14px 22px 18px', marginTop: 'auto' }}>
            {perf.data && perf.data.length > 1 ? (
              <LineChart height={150} data={perf.data.map((p) => ({ date: p.date, a: Number(p.value), b: Number(p.invested) }))} aLabel="Value" bLabel="Invested" />
            ) : perf.loading ? <Skeleton h={150} /> : null}
          </div>
        </section>
      </div>

      <div className="split-wide section">
        <section className="panel" aria-labelledby="pay-h">
          <div className="panel-head"><h2 id="pay-h">Recent payments</h2><Link to="/payments">View all</Link></div>
          <ErrorNote error={payments.error} retry={payments.reload} />
          <div className="table-wrap">
            <table>
              <thead><tr><th>Date</th><th>Details</th><th>Status</th><th className="num">Amount</th></tr></thead>
              <tbody>
                {payments.loading ? <SkeletonRows rows={6} cols={4} /> : payments.data?.length === 0 ? (
                  <tr><td colSpan={4}><Empty title="No payments yet">Send money between your accounts or to a beneficiary.</Empty></td></tr>
                ) : payments.data?.map((t) => {
                  const out = byId.has(t.fromAccountId) && !byId.has(t.toAccountId);
                  const into = !byId.has(t.fromAccountId) && byId.has(t.toAccountId);
                  return (
                    <tr key={t.id} className="clickable" tabIndex={0} onKeyDown={activate} onClick={() => nav(`/payments?id=${t.id}`)}>
                      <td className="muted">{dateTime(t.createdAt)}</td>
                      <td><span style={{ color: 'var(--text)' }}>{t.reference ?? (t.kind === 'TRANSFER' ? 'Transfer' : t.kind.charAt(0) + t.kind.slice(1).toLowerCase())}</span><div className="cell-sub"><CategoryTag category={t.category} source={t.categorySource} /> <span className="mono">{t.ref}</span></div></td>
                      <td><Track status={t.status} failureCode={t.failureCode} /></td>
                      <td className={`num ${t.status === 'FAILED' ? 'void' : ''}`} style={{ color: into ? undefined : 'var(--text)' }}><Money v={out ? -t.amount : t.amount} sign={into || out} colour={into && t.status !== 'FAILED'} /></td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </section>

        <div className="stack">
        <SpendingCard s={spend.data} loading={spend.loading} onAsk={() => ask('Where did most of my money go in the last 30 days, and how does it compare with the 30 days before?')} />
        <section className="panel" aria-labelledby="alloc-h">
          <div className="panel-head"><h2 id="alloc-h">Allocation</h2><Link to="/invest">Details</Link></div>
          <div className="panel-pad" style={{ paddingTop: 4 }}>
            {portfolio.data?.bySector.length ? <Ring slices={portfolio.data.bySector} /> : portfolio.loading ? <Skeleton h={150} /> : (
              <Empty title="No holdings yet" action={<Link className="btn small" to="/invest">Browse the market</Link>} />
            )}
          </div>
        </section>
        </div>
      </div>
    </div>
  );
}

function SpendingCard({ s, loading, onAsk }: { s: Spending | null; loading: boolean; onAsk: () => void }) {
  const top = s?.categories.filter((c) => c.amount > 0).slice(0, 6) ?? [];
  const max = Math.max(1, ...top.map((c) => c.amount));
  const delta = s ? s.spent - s.previousSpent : 0;
  return (
    <section className="panel spend" aria-labelledby="spend-h">
      <div className="panel-head">
        <h2 id="spend-h">Spending, last 30 days</h2>
        {s?.aiEnabled && <button className="link" onClick={onAsk}>Ask about it</button>}
      </div>
      <div className="panel-pad" style={{ paddingTop: 0 }}>
        {loading || !s ? <Skeleton h={120} /> : (
          <>
            <div className="spend-total">
              <Money v={s.spent} />
              {s.previousSpent > 0 && (
                <span className={delta > 0 ? 'loss' : 'gain'}>
                  {delta > 0 ? '▲' : '▼'} <Money v={Math.abs(delta)} /> {delta > 0 ? 'more' : 'less'} than the 30 days before
                </span>
              )}
            </div>
            {top.length === 0 ? <p className="faint" style={{ marginTop: 8 }}>No spending in the last 30 days.</p> : (
              <ul className="spend-bars">
                {top.map((c) => (
                  <li key={c.category}>
                    <div className="spend-row"><CategoryTag category={c.category} source={c.ai ? 'AI' : undefined} /><span className="num"><Money v={c.amount} /></span></div>
                    <div className="spend-track"><i style={{ width: `${(c.amount / max) * 100}%` }} /></div>
                  </li>
                ))}
              </ul>
            )}
            <p className="spend-note">
              {s.aiEnabled ? 'Sorted by rules first, then by AI for free-text references.' : 'Turn on AI (GROQ_API_KEY) to categorise free-text payments.'}
              {s.uncategorised > 0 && ` ${s.uncategorised} not categorised yet.`}
            </p>
          </>
        )}
      </div>
    </section>
  );
}
