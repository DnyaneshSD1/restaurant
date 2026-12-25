import { useQuery } from '@tanstack/react-query';
import { QueryView } from '~/components/query-view';
import { PageTitle } from '~/components/ui';
import { ColumnChart, Stat, shortMoney } from '~/features/analytics/charts';
import { span } from '~/features/analytics/period';
import { api, unwrap } from '~/lib/api';
import { formatMoney, when } from '~/lib/format';

const PLANS: Record<string, string> = { BASIC: 'Basic', PRO: 'Pro', ELITE: 'Elite', ELITE_PLUS: 'Elite Plus' };

/** How the platform is doing as a whole. Totals only: no restaurant's own figures appear here. */
export function PlatformAnalytics() {
  const q = useQuery({ queryKey: ['admin', 'analytics'], queryFn: () => unwrap(api.GET('/admin/analytics')) });
  return (
    <>
      <PageTitle>Analytics</PageTitle>
      <QueryView query={q}>{(a) => (
        <div className="space-y-8">
          <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-4">
            <Stat label="Restaurants" value={a.restaurants} note={`${a.activeRestaurants} active, ${a.orderingRestaurants} took orders in ${span(a.from, a.to)}`} />
            <Stat label="Orders across restaurants" value={a.orders.toLocaleString('en-IN')} note={span(a.from, a.to)} />
            <Stat label="Sales through the platform" value={formatMoney(a.sales)} note={`Average order ${formatMoney(a.averageOrder)}`} />
            <Stat label="Assistant questions" value={a.setQuestions + a.modelQuestions} note={`${a.modelQuestions} typed; ${a.openRecommendations} open suggestions`} />
          </dl>
          {a.orders > 0 && <ColumnChart title="Orders by day, all restaurants" valueName="Orders" format={(n) => Math.round(n).toLocaleString('en-IN')}
            bars={a.days.map((d) => { const label = span(d.day, d.day); return { key: d.day, label, short: label, value: d.orders, detail: shortMoney(d.sales) }; })} />}
          <div className="grid gap-6 md:grid-cols-2">
            <section aria-labelledby="plans"><h2 id="plans" className="mb-2 text-xl font-bold">Plans</h2>
              <table className="w-full rounded-card border border-line bg-surface text-left"><tbody>{a.plans.map((p) => <tr key={p.plan} className="border-b border-line/40"><td className="px-4 py-2">{PLANS[p.plan] ?? p.plan}</td><td className="px-4 py-2 text-right tabular-nums">{p.restaurants}</td></tr>)}</tbody></table>
            </section>
            <section aria-labelledby="jobs"><h2 id="jobs" className="mb-2 text-xl font-bold">Nightly work</h2>
              <ul className="space-y-2">
                <li>Forecasts: {a.lastForecastRun ? `last run ${when(a.lastForecastRun.startedAt)}, ${a.lastForecastRun.outcome === 'OK' ? `${a.lastForecastRun.restaurants} restaurants, ${a.lastForecastRun.shown} dishes shown` : a.lastForecastRun.outcome === 'FAILED' ? 'finished with a problem; see the job log' : 'still running'}` : 'not run yet'}.</li>
                <li>Sales summaries: {a.summariesAsOf ? `up to ${when(a.summariesAsOf)}` : 'not run yet'}.</li>
              </ul>
            </section>
          </div>
          <p className="text-sm text-ink-soft">Totals across restaurants only. A restaurant&apos;s own figures stay with that restaurant.</p>
        </div>
      )}</QueryView>
    </>
  );
}
