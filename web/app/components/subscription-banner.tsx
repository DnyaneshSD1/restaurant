import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { api, unwrap } from '~/lib/api';
import { useCan } from '~/lib/session';

/** Everyone at the restaurant sees when the subscription is in grace or has ended; the owner gets the way to pay. */
export function SubscriptionBanner() {
  const can = useCan();
  const q = useQuery({ queryKey: ['entitlements'], staleTime: 60_000, queryFn: () => unwrap(api.GET('/me/entitlements')) });
  const status = q.data?.subscriptionStatus;
  if (status !== 'GRACE' && status !== 'EXPIRED') return null;
  return (
    <div role="status" className="mb-6 rounded-card border border-danger bg-surface p-4">
      <p className="font-semibold">{status === 'GRACE' ? 'The subscription renewal is unpaid. New orders will stop soon.' : 'The subscription has ended. New orders have stopped; open orders and bills can still be finished.'}</p>
      {can('subscription.manage') ? <Link to="/restaurant/subscription" className="underline">Pay the open invoice</Link> : <p className="text-ink-soft">The owner can renew it under Subscription.</p>}
    </div>
  );
}
