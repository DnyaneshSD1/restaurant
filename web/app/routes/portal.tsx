import { Outlet } from 'react-router';
import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { portalLinks, Shell } from '~/components/shell';

export const meta = privateMeta('Your restaurant');
export default function Portal() {
  return <Guard allow={['PORTAL', 'WAITER', 'KITCHEN', 'TILL']}>{(me) => <Shell me={me} name={me.experience.restaurantName ?? ''} links={portalLinks(me)}><Outlet /></Shell>}</Guard>;
}
