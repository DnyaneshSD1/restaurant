import { useQuery } from '@tanstack/react-query';
import { api, unwrap, type Schemas } from '~/lib/api';

export type Status = Schemas['Order']['status'];
export const useBranches = () => useQuery({ queryKey: ['branches'], queryFn: () => unwrap(api.GET('/branches')) });
export const useTables = (branchId?: string) => useQuery({ queryKey: ['tables', branchId ?? 'all'], queryFn: () => unwrap(api.GET('/tables', { params: { query: { branchId } } })) });

export const statusWords: Record<Status, string> = {
  CREATED: 'New, not confirmed', CONFIRMED: 'Confirmed', ACCEPTED: 'Accepted by the kitchen', PREPARING: 'Being prepared', READY: 'Ready', OUT_FOR_DELIVERY: 'Out for delivery',
  DELIVERED: 'Delivered', COMPLETED: 'Completed', CANCELLED: 'Cancelled', REJECTED: 'Rejected', REFUNDED: 'Refunded',
};
export const statusLook: Partial<Record<Status, string>> = { CREATED: 'bg-new text-on-new', CONFIRMED: 'bg-new text-on-new', ACCEPTED: 'bg-accepted text-on-accepted', PREPARING: 'bg-preparing text-on-preparing', READY: 'bg-ready text-on-ready' };
export const finished: Status[] = ['COMPLETED', 'CANCELLED', 'REJECTED', 'REFUNDED'];
/** Where an order goes, in words for people. */
const apps: Partial<Record<Schemas['Order']['source'], string>> = { ZOMATO: 'Zomato', SWIGGY: 'Swiggy' };
/** Where an order goes. A delivery app's order is named by the app and its own order ID, as the rider will say it. */
export const place = (o: Schemas['Order']) => (o.externalRef ? `${apps[o.source] ?? o.collectedBy?.replace(/ rider$/, '') ?? 'App'} ${o.externalRef}`
  : o.tableLabel ? `Table ${o.tableLabel}` : o.fulfilment === 'TAKEAWAY' ? 'Takeaway' : 'Delivery');
