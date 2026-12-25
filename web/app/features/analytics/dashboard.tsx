import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link } from 'react-router';
import { QueryView } from '~/components/query-view';
import { api, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { useFeature } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { ColumnChart, Stat, hourName, shortMoney, type Bar } from './charts';
import { change, DASHBOARD_PRESETS, PeriodFilter, span, usePeriod } from './period';

export const METHODS: Record<string, string> = { CASH: 'Cash', UPI: 'UPI', CREDIT_CARD: 'Credit card', DEBIT_CARD: 'Debit card', NET_BANKING: 'Net banking', WALLET: 'Wallet', PAYMENT_LINK: 'Payment link', ONLINE: 'Online' };

/** Sales and orders for a day or up to a month, read live. Widgets the plan leaves out say which plan has them. */
export function Dashboard() {
  const can = useCan();
  const period = usePeriod(DASHBOARD_PRESETS, 'today');
  const poll = usePollWhenOffline(60_000);
  const live = period.to === period.today;
  const q = useQuery({
    queryKey: ['dashboard', period.from, period.to, period.branchId], enabled: can('report.basic'), refetchInterval: live ? poll : false,
    queryFn: () => unwrap(api.GET('/dashboard', { params: { query: { from: period.from, to: period.to, branchId: period.branchId } } })),
  });
  if (!can('report.basic')) return null;
  return (
    <section aria-labelledby="sales-heading" className="mb-10">
      <h2 id="sales-heading" className="mb-3 text-xl font-bold">Sales and orders</h2>
      <PeriodFilter period={period} presets={DASHBOARD_PRESETS} maxDays={31} label="Dashboard period" />
      <QueryView query={q}>{(d) => <Figures d={d} />}</QueryView>
    </section>
  );
}

function Figures({ d }: { d: Schemas['Dashboard'] }) {
  const can = useCan();
  const before = span(d.previous.from, d.previous.to);
  const salesChange = change(d.sales, d.previous.sales);
  const bars: Bar[] = d.trend.map((p) => {
    const at = new Date(p.at);
    const hour = Number(new Intl.DateTimeFormat('en-GB', { hour: 'numeric', hourCycle: 'h23', timeZone: 'Asia/Kolkata' }).format(at));
    const day = new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'short', timeZone: 'Asia/Kolkata' }).format(at);
    return d.trendBy === 'HOUR'
      ? { key: p.at, label: `${hourName(hour)}–${hourName(hour + 1)}`, short: hourName(hour), value: p.sales, detail: `${p.orders} orders` }
      : { key: p.at, label: day, short: day, value: p.sales, detail: `${p.orders} orders` };
  });
  return (
    <div className="space-y-6">
      <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-5">
        <Stat label={`Sales, ${span(d.from, d.to)}`} value={formatMoney(d.sales)} note={salesChange ? `${salesChange} on ${before}` : `Nothing to compare with on ${before}`} />
        <Stat label="Net sales" value={formatMoney(d.netSales)} note="Before GST and delivery" />
        <Stat label="Paid" value={formatMoney(d.paid)} note={`${d.bills} ${d.bills === 1 ? 'bill' : 'bills'} settled, after bill discounts`} />
        <Stat label="Orders" value={d.orders} note={`${d.pending} open, ${d.completed} completed, ${d.cancelled} cancelled`} />
        <Stat label="Average order" value={formatMoney(d.averageOrder)} note={d.previous.averageOrder ? `${formatMoney(d.previous.averageOrder)} on ${before}` : undefined} />
      </dl>
      {d.sales > 0 ? <ColumnChart title={d.trendBy === 'HOUR' ? 'Sales by hour' : 'Sales by day'} bars={bars} format={shortMoney} valueName="Sales" />
        : <p className="text-ink-soft">No sales in this period yet.</p>}
      <div className="grid gap-6 lg:grid-cols-2">
        <section aria-labelledby="best">
          <h3 id="best" className="mb-2 font-bold">Best sellers</h3>
          {d.bestSellers.length === 0 ? <p className="text-ink-soft">Nothing sold yet.</p> : (
            <ol className="divide-y divide-line rounded-card border border-line bg-surface">
              {d.bestSellers.map((b, i) => <li key={b.menuItemId} className="flex justify-between gap-3 px-4 py-2"><span>{i + 1}. {b.name}</span><span className="tabular-nums">{b.quantity} sold, {formatMoney(b.revenue)}</span></li>)}
            </ol>
          )}
        </section>
        <section aria-labelledby="paid">
          <h3 id="paid" className="mb-2 font-bold">Payments taken</h3>
          {d.payments.length === 0 ? <p className="text-ink-soft">No payments recorded in this period.</p> : (
            <table className="w-full rounded-card border border-line bg-surface text-left">
              <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Method</th><th className="px-4 py-2 text-right">Payments</th><th className="px-4 py-2 text-right">Amount</th></tr></thead>
              <tbody>{d.payments.map((p) => (
                <tr key={p.method} className="border-b border-line/40"><td className="px-4 py-2">{METHODS[p.method] ?? p.method}</td><td className="px-4 py-2 text-right tabular-nums">{p.payments}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{formatMoney(p.amount)}{p.refunded > 0 && <span className="block text-sm text-ink-soft">{formatMoney(p.refunded)} refunded</span>}</td></tr>
              ))}</tbody>
            </table>
          )}
        </section>
      </div>
      <Widget feature="inventory.alerts" what="Low-stock alerts" shown={d.lowStock}>{(rows) => (
        <section aria-labelledby="low">
          <h3 id="low" className="mb-2 font-bold">Low stock</h3>
          {rows.length === 0 ? <p className="text-ink-soft">Nothing is below its reorder level.</p> : (
            <ul className="divide-y divide-line rounded-card border border-line bg-surface">
              {rows.map((s) => <li key={`${s.branchId}-${s.ingredientId}`} className="flex justify-between gap-3 px-4 py-2"><span>{s.name} <span className="text-ink-soft">at {s.branch}</span></span>
                <span className="tabular-nums">{s.quantity} {s.unit}{s.reorderLevel != null && <span className="text-ink-soft"> (reorder at {s.reorderLevel})</span>}</span></li>)}
            </ul>
          )}
          {can('inventory.view') && <Link to="/restaurant/inventory" className="mt-2 inline-flex min-h-12 items-center underline">Open inventory</Link>}
        </section>
      )}</Widget>
      <Widget feature="analytics.branch" what="Branch performance" shown={d.branches}>{(rows) => rows.length < 2 ? null : (
        <section aria-labelledby="branches">
          <h3 id="branches" className="mb-2 font-bold">Branches</h3>
          <table className="w-full rounded-card border border-line bg-surface text-left">
            <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Branch</th><th className="px-4 py-2 text-right">Orders</th><th className="px-4 py-2 text-right">Sales</th><th className="px-4 py-2 text-right">Average</th><th className="px-4 py-2 text-right">Against {before}</th></tr></thead>
            <tbody>{rows.map((b) => (
              <tr key={b.branchId} className="border-b border-line/40"><td className="px-4 py-2">{b.name}</td><td className="px-4 py-2 text-right tabular-nums">{b.orders}</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(b.sales)}</td>
                <td className="px-4 py-2 text-right tabular-nums">{formatMoney(b.averageOrder)}</td><td className="px-4 py-2 text-right tabular-nums">{change(b.sales, b.previousSales) ?? 'No sales before'}</td></tr>
            ))}</tbody>
          </table>
        </section>
      )}</Widget>
      <Widget feature="analytics.staff" what="Employee activity" shown={d.staff}>{(rows) => (
        <section aria-labelledby="staff">
          <h3 id="staff" className="mb-2 font-bold">Employee activity</h3>
          {rows.length === 0 ? <p className="text-ink-soft">No orders, payments or clock-ins in this period.</p> : (
            <table className="w-full rounded-card border border-line bg-surface text-left">
              <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Name</th><th className="px-4 py-2 text-right">Orders entered</th><th className="px-4 py-2 text-right">Payments taken</th><th className="px-4 py-2 text-right">Hours clocked in</th></tr></thead>
              <tbody>{rows.map((s) => (
                <tr key={s.membershipId} className="border-b border-line/40"><td className="px-4 py-2">{s.name}</td><td className="px-4 py-2 text-right tabular-nums">{s.ordersTaken}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{s.paymentsTaken > 0 ? `${s.paymentsTaken}, ${formatMoney(s.amountTaken)}` : '0'}</td><td className="px-4 py-2 text-right tabular-nums">{(s.minutesWorked / 60).toFixed(1)}</td></tr>
              ))}</tbody>
            </table>
          )}
        </section>
      )}</Widget>
      <p className="text-sm text-ink-soft">Updated {formatTime(d.generatedAt)}. Sales are what customers were charged on orders that still stand, GST and delivery included.
        {can('report.revenue') && <> Longer periods are in <Link to="/restaurant/reports" className="underline">Reports</Link>.</>}</p>
    </div>
  );
}

/** Shows a widget the plan includes; otherwise one line saying which plan has it. */
function Widget<T>({ feature, what, shown, children }: { feature: string; what: string; shown: T[] | null | undefined; children: (rows: T[]) => ReactNode }) {
  const f = useFeature(feature);
  if (shown != null) return <>{children(shown)}</>;
  if (f.loading) return null;
  return <p className="rounded-card border border-dashed border-line px-4 py-3 text-ink-soft">{what}: included from the {f.lowestPlan ?? 'next'} plan.</p>;
}
