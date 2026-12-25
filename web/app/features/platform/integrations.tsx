import { useQuery } from '@tanstack/react-query';
import { QueryView } from '~/components/query-view';
import { PageTitle } from '~/components/ui';
import { api, unwrap } from '~/lib/api';
import { when } from '~/lib/format';

const apps: Record<string, string> = { ZOMATO: 'Zomato', SWIGGY: 'Swiggy', MIDDLEWARE: 'Middleware' };
const states: Record<string, string> = { AWAITING_APPROVAL: 'Waiting for approval', ACTIVE: 'Connected', PAUSED: 'Paused', DISABLED: 'Disconnected' };

/** Which restaurants asked for which delivery app, to hand over when an app approves the platform; and who uses Borzo. */
export function PlatformIntegrations() {
  const q = useQuery({ queryKey: ['admin', 'integrations'], queryFn: () => unwrap(api.GET('/admin/integrations')) });
  return (
    <>
      <PageTitle>Integrations</PageTitle>
      <QueryView query={q}>{(d) => (
        <div className="space-y-8">
          <section aria-labelledby="apps">
            <h2 id="apps" className="mb-2 text-xl font-bold">Delivery app requests</h2>
            <p className="mb-3 text-ink-soft">No delivery app has approved the platform yet. These wait until one does.</p>
            {d.connections.length === 0 ? <p className="text-ink-soft">No requests yet.</p> : (
              <div className="overflow-x-auto"><table className="w-full text-left">
                <thead><tr className="border-b border-line"><th className="py-2 pr-4">Restaurant</th><th className="pr-4">Branch</th><th className="pr-4">App</th><th className="pr-4">ID on the app</th><th className="pr-4">State</th><th>Asked</th></tr></thead>
                <tbody>{d.connections.map((c, i) => <tr key={i} className="border-b border-line"><td className="py-2 pr-4">{c.restaurantName}</td><td className="pr-4">{c.branchName}</td><td className="pr-4">{apps[c.provider] ?? c.provider}</td><td className="pr-4">{c.outletRef}</td><td className="pr-4">{states[c.status] ?? c.status}</td><td>{when(c.requestedAt)}</td></tr>)}</tbody>
              </table></div>
            )}
          </section>
          <section aria-labelledby="riders">
            <h2 id="riders" className="mb-3 text-xl font-bold">Rider services</h2>
            {d.riders.length === 0 ? <p className="text-ink-soft">No restaurant has connected one.</p> : (
              <ul className="divide-y divide-line rounded-card border border-line bg-surface">
                {d.riders.map((r, i) => <li key={i} className="px-4 py-3"><strong>{r.restaurantName}</strong> · Borzo, {r.mode === 'live' ? 'live' : 'test'} · {states[r.status] ?? r.status} since {when(r.connectedAt)}</li>)}
              </ul>
            )}
          </section>
        </div>
      )}</QueryView>
    </>
  );
}
