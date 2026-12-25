import type { ReactNode } from 'react';
import { Loading, Notice } from '~/components/ui';
import { SignIn } from '~/features/auth/sign-in';
import { useMe, type Me } from '~/lib/session';

/** Customer pages: a code to the phone signs in, and work accounts are sent away. */
export function CustomerGate({ why, children }: { why: string; children: (me: Me) => ReactNode }) {
  const me = useMe();
  if (me.isPending) return <Loading />;
  if (!me.data) {
    return <section className="max-w-md"><p className="mb-6 text-ink-soft">{why}</p><SignIn only="code" onDone={() => {}} /></section>;
  }
  if (me.data.experience.kind !== 'CUSTOMER') return <Notice>This page is for customers. You are signed in to your work account.</Notice>;
  return <>{children(me.data)}</>;
}
