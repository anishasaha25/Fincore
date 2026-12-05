import type { Order } from '../../api/types';
import { Empty, ErrorNote, Money, Pill, SkeletonRows } from '../../components/ui';
import { dateTime, quantity, titleCase } from '../../lib/format';
import { useApi } from '../../lib/useApi';

export function Orders() {
  const orders = useApi<Order[]>('/api/invest/orders?limit=200');
  return (
    <div className="page">
      <div className="page-head"><div><h1>Orders</h1><p>Every buy and sell, including rejected ones.</p></div></div>
      <section className="panel">
        <ErrorNote error={orders.error} retry={orders.reload} />
        <div className="table-wrap"><table>
          <thead><tr><th>When</th><th>Order</th><th className="num">Qty</th><th className="num">Fill price</th><th className="num">Amount</th><th className="num">Realized</th><th>Status</th></tr></thead>
          <tbody>
            {orders.loading ? <SkeletonRows rows={10} cols={7} /> : orders.data?.length === 0 ? (
              <tr><td colSpan={7}><Empty title="No orders yet" /></td></tr>
            ) : orders.data?.map((o) => (
              <tr key={o.id}>
                <td className="muted">{dateTime(o.createdAt)}</td>
                <td><span className={o.side === 'BUY' ? 'gain' : 'loss'}>{o.side === 'BUY' ? 'Buy' : 'Sell'}</span> <span className="mono">{o.symbol}</span></td>
                <td className="num">{quantity(o.quantity)}</td>
                <td className="num"><Money v={o.fillPrice} /></td>
                <td className="num">{o.amount != null ? <Money v={o.amount} /> : <span className="faint">—</span>}</td>
                <td className="num">{o.realizedPnl != null ? <Money v={o.realizedPnl} sign colour /> : <span className="faint">—</span>}</td>
                <td>{o.status === 'REJECTED' ? <Pill s="REJECTED" label={`Rejected · ${titleCase(o.rejectCode ?? '')}`} /> : <Pill s="FILLED" />}</td>
              </tr>
            ))}
          </tbody>
        </table></div>
      </section>
    </div>
  );
}
