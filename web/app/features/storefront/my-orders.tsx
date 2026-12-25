import { Link } from 'react-router';
import { PagedList } from '~/components/paged';
import { statusWords } from '~/features/restaurant/shared';
import { api, body } from '~/lib/api';
import { formatMoney, when } from '~/lib/format';

const how = { DINE_IN: 'At the table', TAKEAWAY: 'Pick up', DELIVERY: 'Delivery' };

/** Every order this person has placed, at every restaurant, newest first. */
export function MyOrders() {
  return (
    <PagedList queryKey={['orders', 'history']} empty="You have not ordered yet. Scan the code at a restaurant, or open its link, to start."
      load={(cursor) => body(api.GET('/me/orders', { params: { query: { cursor } } }))}>
      {(o) => (
        <li key={o.id}>
        <Link to={`/orders/${o.id}`} className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 py-4">
          <span>
            <span className="block font-bold">{o.restaurantName}</span>
            <span className="text-ink-soft">{o.branchName} · {how[o.fulfilment]} · {o.items} {o.items === 1 ? 'item' : 'items'} · {when(o.createdAt)}</span>
          </span>
          <span className="text-right">
            <span className="block font-bold">{formatMoney(o.total)}</span>
            <span className="text-ink-soft">{statusWords[o.status]}{(o.status === 'COMPLETED' || o.status === 'DELIVERED') && !o.reviewed ? ' · Add a review' : ''}</span>
          </span>
        </Link>
        </li>
      )}
    </PagedList>
  );
}
