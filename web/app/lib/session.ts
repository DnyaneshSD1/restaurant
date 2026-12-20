import { useQuery } from '@tanstack/react-query';
import { api, rememberCsrf, unwrap, type Schemas } from './api';

export type Me = Schemas['Me'];
export type HomeScreen = Schemas['Experience']['homeScreen'];

export const homePath: Record<HomeScreen, string> = {
  PLATFORM: '/super-admin/dashboard', PORTAL: '/restaurant/dashboard', CUSTOMER: '/account',
  // These open their own screens from Phase 4 on. Until then, staff land on a page that says so.
  WAITER: '/start', KITCHEN: '/start', TILL: '/start', DELIVERY: '/start',
};

export function useMe() {
  return useQuery({
    queryKey: ['me'], retry: false, staleTime: 60_000,
    queryFn: async () => {
      const me = await unwrap(api.GET('/me'));
      rememberCsrf(me.csrfToken);
      return me;
    },
  });
}

/** Keeps people inside the site after sign-in, whatever the link said. */
export function safeNext(next: string | null): string | null {
  return next && /^\/(?![/\\])/.test(next) ? next : null;
}
