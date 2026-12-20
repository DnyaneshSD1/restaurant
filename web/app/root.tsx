import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { isRouteErrorResponse, Links, Meta, Outlet, Scripts, ScrollRestoration, useRouteLoaderData } from 'react-router';
import type { Route } from './+types/root';
import { readTheme, themeAttribute } from './lib/theme';
import './styles/app.css';

export function loader({ request }: Route.LoaderArgs) {
  return { theme: readTheme(request.headers.get('Cookie')), origin: process.env.PUBLIC_ORIGIN ?? new URL(request.url).origin };
}

export const headers = () => ({
  'X-Content-Type-Options': 'nosniff', 'Referrer-Policy': 'strict-origin-when-cross-origin', 'X-Frame-Options': 'DENY',
});

export function Layout({ children }: { children: React.ReactNode }) {
  const data = useRouteLoaderData<typeof loader>('root');
  return (
    <html lang="en-IN" data-theme={themeAttribute(data?.theme ?? 'SYSTEM')} suppressHydrationWarning>
      <head>
        <meta charSet="utf-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1" />
        <link rel="icon" href="/favicon.svg" type="image/svg+xml" />
        <Meta />
        <Links />
      </head>
      <body>{children}<ScrollRestoration /><Scripts /></body>
    </html>
  );
}

export default function App() {
  const [queries] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } } }));
  return <QueryClientProvider client={queries}><Outlet /></QueryClientProvider>;
}

export function ErrorBoundary({ error }: Route.ErrorBoundaryProps) {
  const missing = isRouteErrorResponse(error) && error.status === 404;
  return (
    <main className="mx-auto max-w-xl px-5 py-24">
      <title>{missing ? 'Page not found' : 'Something went wrong'}</title>
      <meta name="robots" content="noindex" />
      <h1 className="text-3xl font-bold">{missing ? 'We could not find that page' : 'Something went wrong'}</h1>
      <p className="mt-3 text-ink-soft">{missing ? 'The address may have changed.' : 'Please reload the page. If it keeps happening, contact support.'}</p>
      <a href="/" className="mt-6 inline-block font-semibold underline">Go to the home page</a>
    </main>
  );
}
