import { useQuery } from '@tanstack/react-query';
import { api, rememberCsrf, unwrap, type Schemas } from './api';

export type Me = Schemas['Me'];
export type HomeScreen = Schemas['Experience']['homeScreen'];

export const homePath: Record<HomeScreen, string> = {
  PLATFORM: '/super-admin/dashboard', PORTAL: '/restaurant/dashboard', CUSTOMER: '/account',
  WAITER: '/restaurant/floor', KITCHEN: '/restaurant/kitchen', TILL: '/restaurant/billing', DELIVERY: '/restaurant/deliveries',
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

/** Hides what this person cannot use. The API decides for real. */
export function useCan() {
  const mine = useMe().data?.permissions ?? [];
  return (permission: string) => mine.includes(permission);
}
