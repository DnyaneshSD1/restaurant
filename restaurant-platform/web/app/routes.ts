import { index, route, type RouteConfig } from '@react-router/dev/routes';

export default [
  index('routes/home.tsx'),
  route('robots.txt', 'routes/robots.ts'),
  route('sitemap.xml', 'routes/sitemap.ts'),
  route('login', 'routes/login.tsx'),
  route('forgot-password', 'routes/forgot-password.tsx'),
  route('reset-password', 'routes/reset-password.tsx'),
  route('invite', 'routes/invite.tsx'),
  route('register', 'routes/register.tsx'),
  route('account', 'routes/account.tsx'),
  route('start', 'routes/start.tsx'),
  route('restaurant/dashboard', 'routes/portal.tsx'),
  route('super-admin/login', 'routes/platform-login.tsx'),
  route('super-admin', 'routes/platform.tsx', [
    route('dashboard', 'routes/platform-dashboard.tsx'),
    route('registrations', 'routes/platform-registrations.tsx'),
    route('restaurants', 'routes/platform-restaurants.tsx'),
    route('restaurants/new', 'routes/platform-new-restaurant.tsx'),
    route('audit-log', 'routes/platform-audit-log.tsx'),
    route('settings', 'routes/platform-settings.tsx'),
  ]),
  // A working reference for designers and developers. Never in a production build.
  ...(process.env.NODE_ENV === 'production' ? [] : [route('design', 'routes/design.tsx')]),
  route('*', 'routes/not-found.tsx'),
] satisfies RouteConfig;
