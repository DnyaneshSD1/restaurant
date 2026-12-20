import { Link, useSearchParams } from 'react-router';
import { PlainPage, privateMeta } from '~/components/plain-page';
import { SignIn } from '~/features/auth/sign-in';
import { safeNext } from '~/lib/session';

export const meta = privateMeta('Sign in');

export default function Login() {
  const [params] = useSearchParams();
  return (
    <PlainPage title="Sign in">
      <SignIn next={safeNext(params.get('next'))} />
      <p className="mt-8 border-t border-line pt-6">New restaurant? <Link to="/register" className="font-semibold underline">Register it here</Link></p>
    </PlainPage>
  );
}
