import { useParams } from 'react-router';
import { privateMeta } from '~/components/plain-page';
import { QrOrder } from '~/features/guest/qr-order';

export const meta = privateMeta('Order at your table');
export default function Guest() {
  return <QrOrder publicId={useParams().publicId!} />;
}
