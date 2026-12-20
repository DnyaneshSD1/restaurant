import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { portalLinks, Shell } from '~/components/shell';
import { RestaurantOverview } from '~/features/restaurant/overview';

export const meta = privateMeta('Restaurant overview');
export default function Portal() {
  return <Guard allow={['PORTAL']}>{(me) => <Shell me={me} name={me.experience.restaurantName ?? ''} links={portalLinks}><RestaurantOverview me={me} /></Shell>}</Guard>;
}
