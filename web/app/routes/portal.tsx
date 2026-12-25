import { Outlet } from 'react-router';
import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { portalLinks, Shell } from '~/components/shell';
import { SubscriptionBanner } from '~/components/subscription-banner';
import { LiveProvider } from '~/lib/live';

export const meta = privateMeta('Your restaurant');
export default function Portal() {
  return <Guard allow={['PORTAL', 'WAITER', 'KITCHEN', 'TILL', 'DELIVERY']}>{(me) => <LiveProvider><Shell me={me} name={me.experience.restaurantName ?? ''} links={portalLinks(me)} bell><SubscriptionBanner /><Outlet /></Shell></LiveProvider>}</Guard>;
}
