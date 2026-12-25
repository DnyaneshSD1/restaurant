import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Choice, linkButton, Notice, PageTitle } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime } from '~/lib/format';
import { PlanGate } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { ColumnChart, Heatmap, Stat, shortMoney, type Bar } from './charts';
import { change, daysBetween, PeriodFilter, REPORT_PRESETS, span, usePeriod } from './period';

const TABS = [['sales', 'Sales'], ['items', 'Dishes'], ['peaks', 'Busy times'], ['branches', 'Branches'], ['staff', 'Staff']] as const;
type Tab = (typeof TABS)[number][0];
type Period = ReturnType<typeof usePeriod>;
const WEEKDAY_NAMES = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

/** Elite reports over up to a year, read from the summary tables. Each can be downloaded as a spreadsheet file. */
export function Reports() {
  const can = useCan();
  const [tab, setTab] = useState<Tab>('sales');
  const period = usePeriod(REPORT_PRESETS, '30d');
  if (!can('report.revenue')) return <Notice>Reports are for owners and admins.</Notice>;
  return (
    <PlanGate feature="analytics.sales" what="Reports">
      <PageTitle>Reports</PageTitle>
      <PeriodFilter period={period} presets={REPORT_PRESETS} maxDays={tab === 'staff' ? 93 : 366} label="Report period" />
      <div role="tablist" aria-label="Reports" className="mb-6 flex flex-wrap gap-1">
        {TABS.map(([key, name]) => <button key={key} type="button" role="tab" aria-selected={tab === key} onClick={() => setTab(key)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === key ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{name}</button>)}
      </div>
      <div role="tabpanel" aria-label={TABS.find(([k]) => k === tab)![1]}>
        {tab === 'sales' && <Sales period={period} />}
        {tab === 'items' && <Items period={period} />}
        {tab === 'peaks' && <Peaks period={period} />}
        {tab === 'branches' && <PlanGate feature="analytics.branch" what="Comparing branches"><Branches period={period} /></PlanGate>}
        {tab === 'staff' && <PlanGate feature="analytics.staff" what="Staff reports"><Staff period={period} /></PlanGate>}
      </div>
    </PlanGate>
  );
}

const query = (p: Period, branch = true) => ({ from: p.from, to: p.to, ...(branch && p.branchId ? { branchId: p.branchId } : {}) });

function Download({ report, params, name }: { report: string; params: Record<string, string>; name: string }) {
  return <a className={linkButton} href={`/api/v1/reports/${report}/export?${new URLSearchParams(params)}`} download>Download {name} (CSV)</a>;
}

function AsOf({ at }: { at?: string | null }) {
  return <p className="mt-3 text-sm text-ink-soft">{at ? `Figures up to ${formatTime(at)}; today's orders appear within about a minute.` : 'Figures are being worked out; check back in a minute.'}</p>;
}

function Sales({ period }: { period: Period }) {
  const short = daysBetween(period.from, period.to) <= 2;
  const [by, setBy] = useState<'HOUR' | 'DAY' | 'WEEK' | 'MONTH'>('DAY');
  const grouping = by === 'HOUR' && !short ? 'DAY' : by;
  const params = { ...query(period), by: grouping };
  const q = useQuery({ queryKey: ['reports', 'sales', params], queryFn: () => unwrap(api.GET('/reports/sales', { params: { query: params } })) });
  return (
    <QueryView query={q}>{(r) => {
      const label = (at: string) => new Intl.DateTimeFormat('en-IN', grouping === 'HOUR' ? { hour: 'numeric', day: 'numeric', month: 'short', timeZone: 'Asia/Kolkata' }
        : grouping === 'MONTH' ? { month: 'short', year: 'numeric', timeZone: 'Asia/Kolkata' } : { day: 'numeric', month: 'short', timeZone: 'Asia/Kolkata' }).format(new Date(at));
      const bars: Bar[] = r.points.map((p) => ({ key: p.at!, label: grouping === 'WEEK' ? `Week of ${label(p.at!)}` : label(p.at!), short: label(p.at!), value: p.sales,
        detail: `${p.orders} orders${p.cancelled ? `, ${p.cancelled} cancelled` : ''}` }));
      const t = r.total, before = span(...prev(period));
      return (
        <div className="space-y-6">
          <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-4">
            <Stat label="Sales" value={formatMoney(t.sales)} note={change(t.sales, r.previousTotal.sales) ? `${change(t.sales, r.previousTotal.sales)} on ${before}` : undefined} />
            <Stat label="Net sales" value={formatMoney(t.net)} note={`After ${formatMoney(t.discount)} of discounts, before GST`} />
            <Stat label="Orders" value={t.orders} note={`${t.cancelled} cancelled${t.appOrders ? `, ${t.appOrders} from delivery apps` : ''}`} />
            <Stat label="Average order" value={formatMoney(t.orders ? Math.round(t.sales / t.orders) : 0)} note={`GST ${formatMoney(t.tax)}, delivery ${formatMoney(t.delivery)}`} />
          </dl>
          <div className="flex flex-wrap items-end justify-between gap-3">
            <div className="w-48"><Choice label="Group by" value={grouping} onChange={(e) => setBy(e.target.value as typeof by)}>
              {short && <option value="HOUR">Hour</option>}<option value="DAY">Day</option><option value="WEEK">Week</option><option value="MONTH">Month</option>
            </Choice></div>
            <Download report="sales" params={params} name="sales" />
          </div>
          {t.orders === 0 ? <p className="text-ink-soft">No sales in this period.</p> : <ColumnChart title={`Sales by ${grouping.toLowerCase()}, ${span(r.from, r.to)}`} bars={bars} format={shortMoney} valueName="Sales" />}
          <AsOf at={r.asOf} />
        </div>
      );
    }}</QueryView>
  );
}

function prev(p: Period): [string, string] {
  const n = daysBetween(p.from, p.to);
  const end = new Date(`${p.from}T00:00:00Z`); end.setUTCDate(end.getUTCDate() - 1);
  const start = new Date(end); start.setUTCDate(start.getUTCDate() - (n - 1));
  return [start.toISOString().slice(0, 10), end.toISOString().slice(0, 10)];
}

function Items({ period }: { period: Period }) {
  const params = query(period);
  const q = useQuery({ queryKey: ['reports', 'items', params], queryFn: () => unwrap(api.GET('/reports/items', { params: { query: params } })) });
  return (
    <QueryView query={q}>{(r) => (
      <div className="space-y-4">
        <div className="flex justify-end"><Download report="items" params={params} name="dishes" /></div>
        {r.items.length === 0 ? <p className="text-ink-soft">No dishes sold in this period.</p> : (
          <div className="overflow-x-auto"><table className="w-full rounded-card border border-line bg-surface text-left">
            <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Dish</th><th className="px-4 py-2 text-right">Plates</th><th className="px-4 py-2 text-right">Orders</th>
              <th className="px-4 py-2 text-right">Revenue</th><th className="px-4 py-2 text-right">Share</th><th className="px-4 py-2 text-right">Plates against the period before</th></tr></thead>
            <tbody>{r.items.map((i) => (
              <tr key={i.menuItemId} className="border-b border-line/40"><td className="px-4 py-2">{i.name}{i.category && <span className="block text-sm text-ink-soft">{i.category}</span>}</td>
                <td className="px-4 py-2 text-right tabular-nums">{i.quantity}</td><td className="px-4 py-2 text-right tabular-nums">{i.orders}</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(i.revenue)}</td>
                <td className="px-4 py-2 text-right tabular-nums">{i.share}%</td>
                <td className="px-4 py-2 text-right tabular-nums">{i.change == null ? (i.previousQuantity ? '' : 'New') : `${i.change > 0 ? '+' : ''}${i.change}% (${i.previousQuantity} before)`}</td></tr>
            ))}</tbody>
          </table></div>
        )}
        <p className="text-sm text-ink-soft">Revenue is before order-level discounts. Total {formatMoney(r.revenue)}.</p>
        <AsOf at={r.asOf} />
      </div>
    )}</QueryView>
  );
}

function Peaks({ period }: { period: Period }) {
  const params = query(period);
  const q = useQuery({ queryKey: ['reports', 'peaks', params], queryFn: () => unwrap(api.GET('/reports/peaks', { params: { query: params } })) });
  return (
    <QueryView query={q}>{(r) => {
      const busiest = r.weekdays[0], quietest = r.weekdays[r.weekdays.length - 1];
      return !busiest || !quietest ? <p className="text-ink-soft">No orders in this period.</p> : (
      <div className="space-y-6">
        <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2">
          <Stat label="Busiest day" value={WEEKDAY_NAMES[busiest.weekday - 1]} note={`${busiest.orders} orders and ${formatMoney(busiest.sales)} on an average ${WEEKDAY_NAMES[busiest.weekday - 1]}`} />
          <Stat label="Quietest day" value={WEEKDAY_NAMES[quietest.weekday - 1]} note={`${quietest.orders} orders, ${formatMoney(quietest.sales)}`} />
        </dl>
        <Heatmap title="Average orders by day and hour" cells={r.cells.map((c) => ({ weekday: c.weekday, hour: c.hour, value: c.orders, label: `${c.orders} orders, ${formatMoney(c.sales)}` }))}
          legend="Darker means busier. Averages are per day the restaurant had orders." />
        <div className="flex justify-end"><Download report="peaks" params={params} name="busy times" /></div>
        <AsOf at={r.asOf} />
      </div>
      );
    }}</QueryView>
  );
}

function Branches({ period }: { period: Period }) {
  const params = query(period, false);
  const q = useQuery({ queryKey: ['reports', 'branches', params], queryFn: () => unwrap(api.GET('/reports/branches', { params: { query: params } })) });
  return (
    <QueryView query={q}>{(r) => (
      <div className="space-y-4">
        <div className="flex justify-end"><Download report="branches" params={params} name="branches" /></div>
        <BranchTable rows={r.branches} />
        <AsOf at={r.asOf} />
      </div>
    )}</QueryView>
  );
}

function BranchTable({ rows }: { rows: Schemas['BranchLine'][] }) {
  return (
    <table className="w-full rounded-card border border-line bg-surface text-left">
      <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Branch</th><th className="px-4 py-2 text-right">Orders</th><th className="px-4 py-2 text-right">Cancelled</th>
        <th className="px-4 py-2 text-right">Sales</th><th className="px-4 py-2 text-right">Average</th><th className="px-4 py-2 text-right">Against the period before</th></tr></thead>
      <tbody>{rows.map((b) => (
        <tr key={b.branchId} className="border-b border-line/40"><td className="px-4 py-2">{b.name}</td><td className="px-4 py-2 text-right tabular-nums">{b.orders}</td><td className="px-4 py-2 text-right tabular-nums">{b.cancelled}</td>
          <td className="px-4 py-2 text-right tabular-nums">{formatMoney(b.sales)}</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(b.averageOrder)}</td>
          <td className="px-4 py-2 text-right tabular-nums">{change(b.sales, b.previousSales) ?? 'No sales before'}</td></tr>
      ))}</tbody>
    </table>
  );
}

function Staff({ period }: { period: Period }) {
  const params = query(period);
  const tooLong = daysBetween(period.from, period.to) > 93;
  const q = useQuery({ queryKey: ['reports', 'staff', params], enabled: !tooLong, queryFn: () => unwrap(api.GET('/reports/staff', { params: { query: params } })) });
  if (tooLong) return <Notice>Staff reports cover up to 93 days. Choose a shorter period.</Notice>;
  return (
    <QueryView query={q}>{(r) => (
      <div className="space-y-4">
        <div className="flex justify-end"><Download report="staff" params={params} name="staff" /></div>
        {r.staff.length === 0 ? <p className="text-ink-soft">No orders, payments or clock-ins in this period.</p> : (
          <table className="w-full rounded-card border border-line bg-surface text-left">
            <thead><tr className="border-b border-line text-sm text-ink-soft"><th className="px-4 py-2">Name</th><th className="px-4 py-2 text-right">Orders entered</th><th className="px-4 py-2 text-right">Payments taken</th>
              <th className="px-4 py-2 text-right">Amount taken</th><th className="px-4 py-2 text-right">Hours clocked in</th></tr></thead>
            <tbody>{r.staff.map((s) => (
              <tr key={s.membershipId} className="border-b border-line/40"><td className="px-4 py-2">{s.name}</td><td className="px-4 py-2 text-right tabular-nums">{s.ordersTaken}</td>
                <td className="px-4 py-2 text-right tabular-nums">{s.paymentsTaken}</td><td className="px-4 py-2 text-right tabular-nums">{formatMoney(s.amountTaken)}</td>
                <td className="px-4 py-2 text-right tabular-nums">{(s.minutesWorked / 60).toFixed(1)}</td></tr>
            ))}</tbody>
          </table>
        )}
      </div>
    )}</QueryView>
  );
}
