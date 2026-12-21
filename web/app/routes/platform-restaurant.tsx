import { useParams } from 'react-router';
import { RestaurantDetail } from '~/features/platform/screens';

export default function Page() {
  return <RestaurantDetail id={useParams().id!} />;
}
