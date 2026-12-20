import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router';
import { ApiError } from '~/lib/api';
import { homePath, useMe, type HomeScreen, type Me } from '~/lib/session';
import { Button, Loading, Notice } from './ui';

/** Sends people where they belong. The API makes the real decision on every call. */
export function Guard({ allow, children }: { allow?: HomeScreen[]; children: (me: Me) => ReactNode }) {
  const me = useMe();
  const { pathname } = useLocation();
  if (me.isPending) return <main className="mx-auto max-w-3xl px-5 py-10"><Loading /></main>;
  if (me.isError) {
    if (me.error instanceof ApiError && me.error.status === 401) return <Navigate to={`/login?next=${encodeURIComponent(pathname)}`} replace />;
    return (
      <main className="mx-auto max-w-xl space-y-4 px-5 py-20">
        <Notice tone="error">{me.error.message}</Notice>
        <Button onClick={() => void me.refetch()}>Try again</Button>
      </main>
    );
  }
  if (allow && !allow.includes(me.data.experience.homeScreen)) return <Navigate to={homePath[me.data.experience.homeScreen]} replace />;
  return <>{children(me.data)}</>;
}
