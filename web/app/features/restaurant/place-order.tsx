import { useMutation, useQuery } from '@tanstack/react-query';
import { useRef } from 'react';
import { Button, Notice } from '~/components/ui';
import { api, ApiError, unwrap, type Schemas } from '~/lib/api';
import { formatMoney } from '~/lib/format';
import { asInput, CartLines, type Cart } from './menu-picker';

type Where = Omit<Schemas['OrderInput'], 'lines'>;

/** The cart with the server's own total, for guests and employees alike. */
export function PlaceOrder({ cart, where, missing, label, onPlaced }: { cart: Cart; where: Where; missing?: string; label: string; onPlaced: (o: Schemas['Order']) => void }) {
  // One key per cart. If the answer gets lost, trying again returns the order that was already made.
  const key = useRef('');
  const lines = asInput(cart.lines);
  const quote = useQuery({ queryKey: ['quote', where, lines], enabled: lines.length > 0 && (where.fulfilment !== 'DELIVERY' || !!where.deliveryAddress), placeholderData: (old) => old, retry: false,
    queryFn: () => unwrap(api.POST('/orders/quote', { body: { ...where, lines } })) });
  const place = useMutation({
    mutationFn: () => {
      key.current ||= crypto.randomUUID();
      return unwrap(api.POST('/orders', { params: { header: { 'Idempotency-Key': key.current } }, body: { ...where, lines } }));
    },
    onSuccess: (o) => { key.current = ''; cart.clear(); onPlaced(o); },
    // A refusal means nothing was saved, so the next try is a new order.
    onError: (e) => { if (e instanceof ApiError && e.status >= 400 && e.status < 500) { key.current = ''; void quote.refetch(); } },
  });
  if (lines.length === 0) return <p className="text-ink-soft">Nothing here yet. Add dishes from the menu.</p>;
  const gone = cart.lines.filter((l) => quote.data?.unavailable.includes(l.item.id));
  return (
    <div className="space-y-4">
      <CartLines cart={cart} />
      {gone.length > 0 && <Notice tone="error">Sold out: {gone.map((l) => l.item.name).join(', ')}. Remove it to continue.</Notice>}
      {quote.isError && <Notice tone="error">{quote.error.message}</Notice>}
      {quote.data && !quote.isError && (
        <dl className="grid grid-cols-[1fr_auto] gap-y-1">
          <dt>Items</dt><dd className="text-right">{formatMoney(quote.data.subtotal)}</dd>
          {quote.data.tax > 0 && <><dt>GST</dt><dd className="text-right">{formatMoney(quote.data.tax)}</dd></>}
          {quote.data.delivery > 0 && <><dt>Delivery</dt><dd className="text-right">{formatMoney(quote.data.delivery)}</dd></>}
          <dt className="text-lg font-bold">Total</dt><dd className="text-right text-lg font-bold">{formatMoney(quote.data.total)}</dd>
        </dl>
      )}
      {place.isError && <Notice tone="error">{place.error.message}</Notice>}
      {missing && <p className="font-semibold">{missing}</p>}
      <Button className="w-full" busy={place.isPending} disabled={!!missing || gone.length > 0 || !quote.data || quote.isError} onClick={() => place.mutate()}>{label}</Button>
    </div>
  );
}
