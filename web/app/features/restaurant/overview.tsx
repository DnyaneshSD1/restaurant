import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Notice } from '~/components/ui';
import { api, body, unwrap } from '~/lib/api';
import { useCan, type Me } from '~/lib/session';
import { formatMoney } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { useBranches, useTables } from './shared';

const plans = { BASIC: 'Basic', PRO: 'Pro', ELITE: 'Elite', ELITE_PLUS: 'Elite Plus' };
const states = { TRIAL: 'Free trial', ACTIVE: 'Active', GRACE: 'Payment due', EXPIRED: 'Expired' };
// Grouped by the part before the dot in each feature code.
const areas: [string, string][] = [
  ['menu', 'Menu'], ['orders', 'Ordering'], ['qr', 'QR ordering'], ['tables', 'Tables'], ['kitchen', 'Kitchen display'], ['staff', 'Employees'], ['billing', 'Billing'],
  ['inventory', 'Inventory'], ['delivery', 'Own delivery'], ['payments', 'Online payments'], ['register', 'Cash register'], ['integrations', 'Zomato and Swiggy'], ['analytics', 'Reports'], ['ai', 'AI insights'],
];

export function RestaurantOverview({ me }: { me: Me }) {
  const q = useQuery({ queryKey: ['entitlements'], queryFn: () => unwrap(api.GET('/me/entitlements')) });
  return (
    <>
      <h1 className="text-3xl font-bold">{me.experience.restaurantName}</h1>
      <QueryView query={q}>{(e) => (
        <>
          <p className="mb-6 text-lg text-ink-soft">{plans[e.plan]} plan, {states[e.subscriptionStatus].toLowerCase()}</p>
          {e.subscriptionStatus === 'GRACE' && <div className="mb-6"><Notice tone="error">Your last payment did not go through. New orders stop when the grace period ends.</Notice></div>}
          {e.subscriptionStatus === 'EXPIRED' && <div className="mb-6"><Notice tone="error">Your subscription has expired. You can finish open orders and bills, but not take new ones.</Notice></div>}
          <Today />
          <Setup />
          <h2 className="mb-3 text-xl font-bold">What your plan includes</h2>
          <ul className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-3">
            {areas.map(([code, name]) => {
              const mine = e.features.filter((f) => f.feature.startsWith(`${code}.`));
              const open = mine.some((f) => f.included);
              const from = mine.find((f) => !f.included)?.lowestPlan;
              return (
                <li key={code} className="flex min-h-16 items-center justify-between gap-3 bg-surface px-4">
                  <span className={open ? 'font-semibold' : 'text-ink-soft'}>{name}</span>
                  <span className="text-sm">{open ? 'Included' : from ? `Locked. Needs ${plans[from]}` : 'Not included'}</span>
                </li>
              );
            })}
          </ul>
        </>
      )}</QueryView>
    </>
  );
}

/** What is left before the first order. It goes away once everything is done. */
function Setup() {
  const can = useCan();
  const allowed = can('branch.manage') && can('menu.manage') && can('table.manage');
  const branches = useBranches();
  const tables = useTables();
  const items = useQuery({ queryKey: ['menu', 'any'], enabled: allowed, queryFn: () => body(api.GET('/menu/items', { params: { query: { limit: 1 } } })) });
  const codes = useQuery({ queryKey: ['qr-codes'], enabled: allowed, retry: false, queryFn: () => unwrap(api.GET('/qr-codes')) });
  const orders = useQuery({ queryKey: ['orders', 'any'], enabled: allowed, queryFn: () => body(api.GET('/orders', { params: { query: { limit: 1 } } })) });
  if (!allowed || !branches.data || !tables.data || !items.data || !orders.data || codes.isPending) return null;
  const steps: [string, string, boolean][] = [
    ['Open a branch', '/restaurant/branches', branches.data.some((b) => b.status === 'OPEN')],
    ['Add your menu', '/restaurant/menu', items.data.data.length > 0],
    ['Add your tables', '/restaurant/tables', tables.data.length > 0],
    ...(codes.data ? [['Make a QR code for a table', '/restaurant/tables', codes.data.some((c) => c.tableId)] as [string, string, boolean]] : []),
    ['Place a test order', '/restaurant/orders/new', orders.data.data.length > 0],
  ];
  if (steps.every(([, , done]) => done)) return null;
  return (
    <section aria-label="Getting ready" className="mb-10">
      <h2 className="mb-3 text-xl font-bold">Getting ready for your first order</h2>
      <ol className="divide-y divide-line rounded-card border border-line bg-surface">
        {steps.map(([label, to, done]) => <li key={label} className="flex min-h-14 items-center justify-between gap-3 px-4"><Link to={to} className="flex min-h-12 items-center font-semibold underline">{label}</Link><span className={done ? 'text-ready' : 'text-ink-soft'}>{done ? 'Done' : 'To do'}</span></li>)}
      </ol>
    </section>
  );
}

/** Today's takings and orders, counted in India's time, refreshed as bills are paid. */
function Today() {
  const can = useCan();
  const poll = usePollWhenOffline(60_000);
  const q = useQuery({ queryKey: ['dashboard'], enabled: can('report.basic'), refetchInterval: poll, queryFn: () => unwrap(api.GET('/dashboard')) });
  if (!can('report.basic')) return null;
  return (
    <section aria-labelledby="today" className="mb-10">
      <h2 id="today" className="mb-3 text-xl font-bold">Today</h2>
      <QueryView query={q}>{(d) => (
        <>
          <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-3 xl:grid-cols-6">
            {([['Paid today', formatMoney(d.revenueToday)], ['Orders', d.orders], ['Open', d.pending], ['Completed', d.completed], ['Cancelled', d.cancelled], ['Average bill', formatMoney(d.averageOrder)]] as const).map(([label, value]) => (
              <div key={label} className="bg-surface px-4 py-3"><dt className="text-sm text-ink-soft">{label}</dt><dd className="text-2xl font-bold">{value}</dd></div>
            ))}
          </dl>
          {d.bestSellers.length > 0 && (
            <>
              <h3 className="mb-2 mt-5 font-bold">Best sellers today</h3>
              <ol className="list-decimal space-y-1 pl-6">{d.bestSellers.map((b) => <li key={b.name}>{b.name}, {b.quantity} sold</li>)}</ol>
            </>
          )}
        </>
      )}</QueryView>
    </section>
  );
}
