import { Outlet } from 'react-router';
import { Guard } from '~/components/guard';
import { privateMeta } from '~/components/plain-page';
import { platformLinks, Shell } from '~/components/shell';

export const meta = privateMeta('Super Admin');
export default function Platform() {
  return <Guard allow={['PLATFORM']}>{(me) => <Shell me={me} name="Super Admin" links={platformLinks}><Outlet /></Shell>}</Guard>;
}
