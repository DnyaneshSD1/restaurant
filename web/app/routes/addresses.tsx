import { privateMeta } from '~/components/plain-page';
import { Addresses } from '~/features/storefront/addresses';
import { CustomerGate } from '~/features/storefront/customer-gate';
import { CustomerNav } from '~/features/storefront/customer-nav';

export const meta = privateMeta('Saved addresses');
export default function AddressesPage() {
  return (
    <main className="mx-auto max-w-2xl px-5 py-8">
      <CustomerNav />
      <h1 className="mb-6 text-3xl font-bold">Saved addresses</h1>
      <CustomerGate why="Confirm your mobile number to see your addresses.">{() => <Addresses />}</CustomerGate>
    </main>
  );
}
