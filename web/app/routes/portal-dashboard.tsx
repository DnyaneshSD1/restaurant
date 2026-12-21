import { RestaurantOverview } from '~/features/restaurant/overview';
import { useMe } from '~/lib/session';

export default function Dashboard() {
  const me = useMe();
  return me.data ? <RestaurantOverview me={me.data} /> : null;
}
