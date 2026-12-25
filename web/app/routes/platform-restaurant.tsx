import { useParams } from 'react-router';
import { RestaurantSubscription } from '~/features/platform/billing';
import { RestaurantDetail } from '~/features/platform/screens';

export default function Page() {
  const id = useParams().id!;
  return <><RestaurantSubscription id={id} /><RestaurantDetail id={id} /></>;
}
