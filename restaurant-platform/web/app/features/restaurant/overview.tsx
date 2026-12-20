import { useQuery } from '@tanstack/react-query';
import { QueryView } from '~/components/query-view';
import { Notice } from '~/components/ui';
import { api, unwrap } from '~/lib/api';
import type { Me } from '~/lib/session';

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
