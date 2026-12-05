import { useState, type FormEvent } from 'react';
import { ApiError, newKey, post } from '../../api/client';
import type { Account, Instrument, Order, PerfPoint, Portfolio } from '../../api/types';
import { LineChart, Ring, Sparkline } from '../../components/charts';
import { activate, Confirm, DialogAmount, DialogRows, Empty, ErrorNote, IdemKey, Money, Note, Skeleton, SkeletonRows, useToast } from '../../components/ui';
import { maskAccount, money, pct, quantity } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Invest() {
  const market = useApi<Instrument[]>('/api/market/instruments', 5000);
  const portfolio = useApi<Portfolio>('/api/invest/portfolio', 5000);
  const accounts = useApi<Account[]>('/api/accounts');
  const [days, setDays] = useState(90);
  const perf = useApi<PerfPoint[]>(`/api/invest/performance?days=${days}`);
  const [symbol, setSymbol] = useState('INFY');
  const p = portfolio.data;

  return (
    <div className="page">
      <div className="page-head"><div><h1>Investments</h1><p>Simulated market. Prices update every few seconds; orders fill at the price shown.</p></div></div>

      <dl className="figures" aria-label="Portfolio summary">
        <div className="figure"><dt>Market value</dt><dd>{p ? <Money v={p.marketValue} /> : <Skeleton h={22} w={140} />}</dd></div>
        <div className="figure"><dt>Unrealized P&amp;L</dt><dd>{p ? <Money v={p.unrealized} sign colour /> : <Skeleton h={22} w={120} />}</dd>{p && <div className={`sub ${p.unrealized >= 0 ? 'gain' : 'loss'}`}>{pct(p.unrealizedPct)} on cost</div>}</div>
        <div className="figure"><dt>Today</dt><dd>{p ? <Money v={p.dayChange} sign colour /> : <Skeleton h={22} w={100} />}</dd></div>
        <div className="figure"><dt>Realized to date</dt><dd>{p ? <Money v={p.realized} sign colour /> : <Skeleton h={22} w={100} />}</dd></div>
        <div className="figure"><dt>Invested</dt><dd>{p ? <Money v={p.costBasis} /> : <Skeleton h={22} w={120} />}</dd></div>
      </dl>

      <div className="split section">
        <section className="panel" aria-labelledby="mk-h">
          <div className="panel-head"><h2 id="mk-h">Market</h2><span className="faint">Select a row to trade</span></div>
          <ErrorNote error={market.error} retry={market.reload} />
          <div className="table-wrap"><table className="dense">
            <thead><tr><th>Instrument</th><th>30 days</th><th className="num">Price</th><th className="num">Change</th><th className="num">Held</th></tr></thead>
            <tbody>
              {market.loading ? <SkeletonRows rows={12} cols={5} /> : market.data?.map((i) => {
                const held = p?.holdings.find((h) => h.symbol === i.symbol && Number(h.quantity) > 0);
                return (
                  <tr key={i.symbol} className={`clickable ${symbol === i.symbol ? 'selected' : ''}`} tabIndex={0} onKeyDown={activate} onClick={() => setSymbol(i.symbol)} aria-selected={symbol === i.symbol}>
                    <td><span className="mono">{i.symbol}</span><div className="cell-sub">{i.name} · {i.sector}</div></td>
                    <td><Sparkline values={i.closes.map(Number)} /></td>
                    <td className="num"><Money v={i.lastPrice} /></td>
                    <td className={`num ${Number(i.changePct) >= 0 ? 'gain' : 'loss'}`}>{pct(i.changePct)}</td>
                    <td className="num muted">{held ? quantity(held.quantity) : '—'}</td>
                  </tr>
                );
              })}
            </tbody>
          </table></div>
        </section>
        <Ticket symbol={symbol} market={market.data ?? []} portfolio={p} accounts={accounts.data ?? []} onFilled={() => { portfolio.reload(); accounts.reload(); perf.reload(); }} />
      </div>

      <div className="split-wide section">
        <section className="panel" aria-labelledby="perf-h">
          <div className="panel-head">
            <h2 id="perf-h">Performance</h2>
            <div className="segmented" role="group" aria-label="Range">
              {[30, 90, 180].map((d) => <button key={d} aria-pressed={days === d} onClick={() => setDays(d)}>{d} days</button>)}
            </div>
          </div>
          <div className="panel-pad">
            {perf.loading && !perf.data ? <Skeleton h={220} /> : perf.data && perf.data.length > 1 ? (
              <LineChart data={perf.data.map((x) => ({ date: x.date, a: Number(x.value), b: Number(x.invested) }))} aLabel="Value" bLabel="Invested" />
            ) : <Empty title="No history yet">Your first order starts the performance history.</Empty>}
          </div>
        </section>
        <section className="panel" aria-labelledby="al-h">
          <div className="panel-head"><h2 id="al-h">Allocation by sector</h2></div>
          <div className="panel-pad">{p?.bySector.length ? <Ring slices={p.bySector.map((s) => ({ ...s, value: Number(s.value), pct: Number(s.pct) }))} /> : <Empty title="No holdings" />}</div>
        </section>
      </div>

      <section className="panel section" aria-labelledby="h-h">
        <div className="panel-head"><h2 id="h-h">Holdings</h2><span className="faint">Weighted-average cost</span></div>
        <div className="table-wrap"><table>
          <thead><tr><th>Instrument</th><th className="num">Qty</th><th className="num">Avg cost</th><th className="num">Price</th><th className="num">Value</th><th className="num">Unrealized</th><th className="num">Realized</th><th className="num">Weight</th></tr></thead>
          <tbody>
            {!p ? <SkeletonRows rows={5} cols={8} /> : p.holdings.length === 0 ? (
              <tr><td colSpan={8}><Empty title="No holdings yet">Pick an instrument in the market table and place a buy order.</Empty></td></tr>
            ) : p.holdings.map((h) => (
              <tr key={h.symbol} className="clickable" tabIndex={0} onKeyDown={activate} onClick={() => setSymbol(h.symbol)}>
                <td><span className="mono">{h.symbol}</span><div className="cell-sub">{h.sector}</div></td>
                <td className="num">{quantity(h.quantity)}</td>
                <td className="num muted"><Money v={h.avgCost} /></td>
                <td className="num"><Money v={h.lastPrice} /></td>
                <td className="num"><Money v={h.marketValue} /></td>
                <td className="num"><Money v={h.unrealized} sign colour /><div className={`cell-sub ${h.unrealized >= 0 ? 'gain' : 'loss'}`}>{pct(h.unrealizedPct)}</div></td>
                <td className="num"><Money v={h.realized} sign colour /></td>
                <td className="num muted">{Number(h.weightPct).toFixed(1)}%</td>
              </tr>
            ))}
          </tbody>
        </table></div>
      </section>
    </div>
  );
}

function Ticket({ symbol, market, portfolio, accounts, onFilled }: {
  symbol: string; market: Instrument[]; portfolio: Portfolio | null; accounts: Account[]; onFilled: () => void;
}) {
  const toast = useToast();
  const [side, setSide] = useState<'BUY' | 'SELL'>('BUY');
  const [qty, setQty] = useState('1');
  const [acct, setAcct] = useState('');
  const [key, setKey] = useState(newKey);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ ok: boolean; text: string } | null>(null);

  const inst = market.find((m) => m.symbol === symbol);
  const account = accounts.find((a) => String(a.id) === acct) ?? accounts[0];
  const held = Number(portfolio?.holdings.find((h) => h.symbol === symbol)?.quantity ?? 0);
  const q = Number(qty);
  const est = inst ? q * Number(inst.lastPrice) : 0;
  const qtyError = !/^\d+$/.test(qty) || q < 1 ? 'Whole shares only, at least 1' : side === 'SELL' && q > held ? `You hold ${held}` : side === 'BUY' && account && est > Number(account.balance) ? 'More than the cash in this account' : null;

  function review(e: FormEvent) {
    e.preventDefault();
    if (!qtyError && account) setConfirm(true);
  }

  async function place() {
    setBusy(true);
    try {
      const r = await post<Order>('/api/invest/orders', { accountId: account.id, symbol, side, quantity: q }, key);
      setResult({ ok: true, text: `${side === 'BUY' ? 'Bought' : 'Sold'} ${q} ${symbol} at ₹${money(r.data.fillPrice)}${r.replayed ? ' (already placed, not repeated)' : ''}` });
      toast('success', `Order filled: ${side.toLowerCase()} ${q} ${symbol}`);
      setKey(newKey());
      onFilled();
    } catch (err) {
      setResult({ ok: false, text: err instanceof ApiError ? err.message : 'Order failed' });
      setKey(newKey());
    } finally {
      setBusy(false);
      setConfirm(false);
    }
  }

  return (
    <aside className="panel sticky" aria-labelledby="tk-h">
      <div className="panel-head">
        <div><h2 id="tk-h"><span className="mono">{symbol}</span></h2><div className="cell-sub">{inst?.name}</div></div>
        <div className="num">{inst ? <><div style={{ fontSize: 18, fontWeight: 500 }}><Money v={inst.lastPrice} /></div><div className={`cell-sub ${Number(inst.changePct) >= 0 ? 'gain' : 'loss'}`}>{pct(inst.changePct)}</div></> : <Skeleton w={80} />}</div>
      </div>
      <form className="panel-pad form" onSubmit={review} noValidate>
        <div className="segmented" role="group" aria-label="Side" style={{ width: '100%' }}>
          <button type="button" className="buy" style={{ flex: 1 }} aria-pressed={side === 'BUY'} onClick={() => setSide('BUY')}>Buy</button>
          <button type="button" className="sell" style={{ flex: 1 }} aria-pressed={side === 'SELL'} onClick={() => setSide('SELL')}>Sell</button>
        </div>
        <label className="field">
          <span>Quantity</span>
          <input className="input amount" inputMode="numeric" value={qty} onChange={(e) => setQty(e.target.value.trim())} aria-invalid={!!qtyError} />
          {qtyError ? <span className="hint loss">{qtyError}</span> : <span className="hint">You hold {held} · market order</span>}
        </label>
        <label className="field">
          <span>{side === 'BUY' ? 'Pay from' : 'Credit to'}</span>
          <select className="select" value={account ? String(account.id) : ''} onChange={(e) => setAcct(e.target.value)}>
            {accounts.map((a) => <option key={a.id} value={a.id}>{a.number} · ₹{money(a.balance)}</option>)}
          </select>
        </label>
        <dl className="summary">
          <dt>Estimated {side === 'BUY' ? 'cost' : 'proceeds'}</dt><dd><Money v={est} /></dd>
        </dl>
        {result && <Note kind={result.ok ? 'success' : 'error'}>{result.text}</Note>}
        <button className={`btn ${side === 'BUY' ? 'ok' : 'danger'}`} disabled={!!qtyError || !inst || !account}>Review {side === 'BUY' ? 'buy' : 'sell'} order</button>
        <IdemKey value={key} />
      </form>
      <Confirm open={confirm} title={`${side === 'BUY' ? 'Buy' : 'Sell'} ${q} ${symbol}`} description={inst ? `${inst.name} · market order` : undefined}
        confirmLabel={`${side === 'BUY' ? 'Buy' : 'Sell'} for ₹${money(est)}`} tone={side === 'BUY' ? 'ok' : 'danger'} busy={busy} onConfirm={place} onClose={() => setConfirm(false)}>
        <DialogAmount label={side === 'BUY' ? 'Estimated cost' : 'Estimated proceeds'} v={est} />
        <DialogRows rows={[
          ['Price now', inst ? <Money v={inst.lastPrice} /> : ''],
          ['Quantity', q],
          [side === 'BUY' ? 'Pay from' : 'Paid into', account ? `${account.kind === 'SAVINGS' ? 'Savings' : 'Current'} ${maskAccount(account.number)}` : ''],
        ]} />
        <p className="dlg-small">The order fills at the price when it reaches the server, which may differ slightly from the price shown.</p>
      </Confirm>
    </aside>
  );
}
