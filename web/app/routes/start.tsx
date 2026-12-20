import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { Shell } from '~/components/shell';

export const meta = privateMeta('Start');
export default function Start() {
  return (
    <Guard allow={['WAITER', 'KITCHEN', 'TILL', 'DELIVERY']}>{(me) => (
      <Shell me={me} name={me.experience.restaurantName ?? ''} links={[['/start', 'Start']]}>
        <h1 className="text-3xl font-bold">Hello {me.fullName}</h1>
        <p className="mt-3">You are signed in as {me.experience.role} at {me.experience.restaurantName}. Your work screens are not open yet.</p>
      </Shell>
    )}</Guard>
  );
}
