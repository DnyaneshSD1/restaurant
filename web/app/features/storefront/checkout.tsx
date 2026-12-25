import { useNavigate } from 'react-router';
import { useState } from 'react';
import { Loading, Notice } from '~/components/ui';
import { SignIn } from '~/features/auth/sign-in';
import type { Cart } from '~/features/restaurant/menu-picker';
import { PlaceOrder } from '~/features/restaurant/place-order';
import type { Schemas } from '~/lib/api';
import { useMe } from '~/lib/session';
import { DeliveryAddressChooser } from './delivery-address';
import type { Fulfilment } from './storefront';

/** Sign in with a code, say where a delivery goes, then place the order and follow it. */
export function Checkout({ cart, branchId, fulfilment, payOnline }: { cart: Cart; branchId: string; fulfilment: Fulfilment; payOnline: boolean }) {
  const me = useMe();
  const navigate = useNavigate();
  const [address, setAddress] = useState<Schemas['DeliveryAddress'] | undefined>();
  if (cart.lines.length === 0) return <p className="text-ink-soft">Nothing here yet. Add dishes from the menu.</p>;
  if (me.isPending) return <Loading />;
  if (!me.data) {
    return (
      <div className="max-w-md">
        <p className="mb-4 text-ink-soft">Confirm your mobile number to place the order. The restaurant uses it to reach you about this order.</p>
        <SignIn only="code" onDone={() => {}} />
      </div>
    );
  }
  if (me.data.experience.kind !== 'CUSTOMER') {
    return <Notice>You are signed in to your work account. Sign out, or use another phone, to order as a customer.</Notice>;
  }
  const delivery = fulfilment === 'DELIVERY';
  return (
    <div className="space-y-6">
      {delivery && <DeliveryAddressChooser me={me.data} value={address} onChange={setAddress} />}
      <PlaceOrder cart={cart} label="Place order" missing={delivery && !address ? 'Choose where to deliver first.' : undefined}
        where={{ branchId, fulfilment, deliveryAddress: delivery ? address : undefined }}
        onPlaced={(o) => navigate(`/orders/${o.id}`)} />
      <p className="text-sm text-ink-soft">
        {payOnline ? 'You can pay online once the restaurant has your order, or pay when you ' : 'Pay the restaurant when you '}
        {delivery ? 'receive it.' : 'collect it.'}
      </p>
    </div>
  );
}
