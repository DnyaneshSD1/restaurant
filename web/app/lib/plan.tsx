import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Notice } from '~/components/ui';
import { api, unwrap } from './api';

const plans: Record<string, string> = { BASIC: 'Basic', PRO: 'Pro', ELITE: 'Elite', ELITE_PLUS: 'Elite Plus' };

/** Whether the restaurant's plan includes a feature. Screens use it to explain; the API decides. */
export function useFeature(code: string) {
  const q = useQuery({ queryKey: ['entitlements'], staleTime: 60_000, queryFn: () => unwrap(api.GET('/me/entitlements')) });
  const f = q.data?.features.find((x) => x.feature === code);
  return { loading: q.isPending, included: !!f?.included, lowestPlan: f?.lowestPlan ? plans[f.lowestPlan] ?? f.lowestPlan : undefined };
}

/** Shows the children when the plan includes the feature, and otherwise says which plan does. */
export function PlanGate({ feature, what, children }: { feature: string; what: string; children: ReactNode }) {
  const f = useFeature(feature);
  if (f.loading) return null;
  if (!f.included) return <Notice>{what} needs the {f.lowestPlan ?? 'next'} plan or higher.</Notice>;
  return <>{children}</>;
}
