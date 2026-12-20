import { PlainPage, privateMeta } from '~/components/plain-page';
import { SignIn } from '~/features/auth/sign-in';

export const meta = privateMeta('Super Admin sign-in');
export default () => <PlainPage title="Super Admin"><SignIn only="email" /></PlainPage>;
