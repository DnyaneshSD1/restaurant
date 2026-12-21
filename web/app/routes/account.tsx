import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { platformLinks, portalLinks, Shell } from '~/components/shell';
import { Account } from '~/features/account/account';

export const meta = privateMeta('My account');
export default function AccountPage() {
  return (
    <Guard>{(me) => (
      <Shell me={me} name={me.experience.kind === 'PLATFORM' ? 'Super Admin' : me.experience.restaurantName ?? 'Restaurant platform'}
        links={me.experience.homeScreen === 'PLATFORM' ? platformLinks : me.experience.kind === 'STAFF' && me.experience.homeScreen !== 'DELIVERY' ? portalLinks(me) : []}><Account me={me} /></Shell>
    )}</Guard>
  );
}
