import { privateMeta } from '~/components/plain-page';
import { CustomerGate } from '~/features/storefront/customer-gate';
import { CustomerNav } from '~/features/storefront/customer-nav';
import { MyOrders } from '~/features/storefront/my-orders';

export const meta = privateMeta('My orders');
export default function MyOrdersPage() {
  return (
    <main className="mx-auto max-w-2xl px-5 py-8">
      <CustomerNav />
      <h1 className="mb-6 text-3xl font-bold">My orders</h1>
      <CustomerGate why="Confirm your mobile number to see your orders.">{() => <MyOrders />}</CustomerGate>
    </main>
  );
}
