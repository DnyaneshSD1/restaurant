import { Link } from 'react-router';
import { SignOut } from '~/components/shell';
import { useMe } from '~/lib/session';

/** For signed-in customers: their orders and addresses. Nothing for anyone else. */
export function CustomerNav() {
  const me = useMe();
  if (me.data?.experience.kind !== 'CUSTOMER') return null;
  return (
    <nav aria-label="Your account" className="mb-6 flex flex-wrap items-center justify-end gap-x-4 text-sm">
      <Link to="/orders" className="min-h-12 content-center font-semibold underline">My orders</Link>
      <Link to="/addresses" className="min-h-12 content-center font-semibold underline">Addresses</Link>
      <Link to="/account" className="min-h-12 content-center font-semibold underline">Account</Link>
      <SignOut />
    </nav>
  );
}
