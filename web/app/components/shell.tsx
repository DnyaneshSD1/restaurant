import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { NavLink, useNavigate } from 'react-router';
import { api, body } from '~/lib/api';
import type { Me } from '~/lib/session';
import { NotificationBell } from './notification-bell';

export function SignOut() {
  const queries = useQueryClient();
  const navigate = useNavigate();
  const signOut = useMutation({
    mutationFn: () => body(api.POST('/auth/sign-out')),
    // Leave even if the call fails: nobody should be stuck signed in on a shared tablet.
    // Forget everything only after the page has gone, or its guard would redirect at the same time.
    onSettled: async () => { await navigate('/login', { replace: true }); queries.clear(); },
  });
  return <button type="button" disabled={signOut.isPending} onClick={() => signOut.mutate()} className="min-h-12 px-3 text-left font-semibold underline">Sign out</button>;
}

/** Sidebar on wide screens, a scrolling row of links on phones. */
export function Shell({ me, name, links, bell, children }: { me: Me; name: string; links: [string, string][]; bell?: boolean; children: ReactNode }) {
  return (
    <div className="lg:grid lg:min-h-dvh lg:grid-cols-[15rem_minmax(0,1fr)]">
      <header className="border-b border-line bg-surface px-3 py-3 lg:flex lg:flex-col lg:border-b-0 lg:border-r lg:py-6">
        <div className="flex items-center justify-between gap-2 px-3"><p className="text-lg font-bold">{name}</p>{bell && <NotificationBell />}</div>
        <nav aria-label="Main" className="mt-2 flex gap-1 overflow-x-auto lg:mt-6 lg:flex-col">
          {[...links, ['/account', 'My account'] as [string, string]].map(([to, label]) => (
            <NavLink key={to} to={to} className={({ isActive }) => `flex min-h-12 shrink-0 items-center rounded-control px-3 font-semibold ${isActive ? 'bg-accent text-on-accent' : ''}`}>{label}</NavLink>
          ))}
        </nav>
        <div className="mt-2 flex items-center justify-between lg:mt-auto lg:block">
          <p className="px-3 text-sm text-ink-soft">{me.fullName ?? me.email ?? me.phone}</p>
          <SignOut />
        </div>
      </header>
      <main className="px-5 py-8 lg:px-10">{children}</main>
    </div>
  );
}
export const platformLinks: [string, string][] = [['/super-admin/dashboard', 'Overview'], ['/super-admin/analytics', 'Analytics'], ['/super-admin/registrations', 'Registrations'], ['/super-admin/restaurants', 'Restaurants'], ['/super-admin/billing', 'Billing'], ['/super-admin/integrations', 'Integrations'], ['/super-admin/support', 'Support'], ['/super-admin/audit-log', 'Audit log'], ['/super-admin/messages', 'Messages'], ['/super-admin/settings', 'Settings']];
/** Links people cannot use are left out. The API checks every call in any case. */
export const portalLinks = (me: Me): [string, string][] => ([
  ['/restaurant/dashboard', 'Overview', 'restaurant.manage'], ['/restaurant/floor', 'Floor', 'bill.request'], ['/restaurant/kitchen', 'Kitchen', 'kitchen.view'], ['/restaurant/billing', 'Billing', 'bill.view'], ['/restaurant/payments', 'Payments', 'payment.view'], ['/restaurant/payments', 'Payments', 'register.manage'], ['/restaurant/payments', 'Payments', 'gateway.manage'], ['/restaurant/orders', 'Orders', 'order.view'], ['/restaurant/deliveries', 'Deliveries', 'delivery.manage'], ['/restaurant/deliveries', 'My deliveries', 'delivery.perform'], ['/restaurant/integrations', 'Delivery apps', 'integration.manage'], ['/restaurant/reports', 'Reports', 'report.revenue'], ['/restaurant/insights', 'Insights', 'report.revenue'],
  ['/restaurant/inventory', 'Inventory', 'inventory.view'], ['/restaurant/purchasing', 'Purchasing', 'purchase.manage'], ['/restaurant/tables', 'Tables and QR', 'table.view'], ['/restaurant/menu', 'Menu', 'menu.manage'],
  ['/restaurant/employees', 'Employees', 'member.view'], ['/restaurant/branches', 'Branches', 'branch.manage'], ['/restaurant/settings', 'Settings', 'restaurant.manage'], ['/restaurant/subscription', 'Subscription', 'subscription.manage'], ['/restaurant/audit-log', 'Audit log', 'audit.view'], ['/restaurant/support', 'Support', 'restaurant.manage'],
] as const).filter(([to, , needs]) => me.permissions.includes(needs) || (to === '/restaurant/dashboard' && me.experience.homeScreen === 'PORTAL')).filter(([to], i, all) => all.findIndex(([t]) => t === to) === i).map(([to, label]) => [to, label]);
