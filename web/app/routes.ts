import { index, route, type RouteConfig } from '@react-router/dev/routes';

export default [
  index('routes/home.tsx'),
  route('robots.txt', 'routes/robots.ts'),
  route('sitemap.xml', 'routes/sitemap.ts'),
  // A working reference for designers and developers. Never in a production build.
  ...(process.env.NODE_ENV === 'production' ? [] : [route('design', 'routes/design.tsx')]),
  route('*', 'routes/not-found.tsx'),
] satisfies RouteConfig;
