import { useParams } from 'react-router';
import { privateMeta } from '~/components/plain-page';
import { CustomerGate } from '~/features/storefront/customer-gate';
import { CustomerNav } from '~/features/storefront/customer-nav';
import { Tracking } from '~/features/storefront/tracking';
import { LiveProvider } from '~/lib/live';

export const meta = privateMeta('Your order');
export default function OrderTracking() {
  const id = useParams().id!;
  return (
    <main className="mx-auto max-w-2xl px-5 py-8">
      <CustomerNav />
      <CustomerGate why="Confirm your mobile number to see this order.">{() => <LiveProvider><Tracking id={id} /></LiveProvider>}</CustomerGate>
    </main>
  );
}
