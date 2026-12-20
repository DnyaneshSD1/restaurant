import { useRouteLoaderData } from 'react-router';
import { ThemeSelect } from '~/components/theme-select';
import type { loader as rootLoader } from '~/root';
import type { Route } from './+types/home';

const title = 'Restaurant ordering, kitchen and billing in one place';
const description = 'QR ordering, a kitchen display, billing with GST invoices and stock control for restaurants in India.';

export function meta({ matches }: Route.MetaArgs) {
  const origin = (matches[0]?.loaderData as { origin: string } | undefined)?.origin ?? '';
  return [
    { title }, { name: 'description', content: description },
    { property: 'og:title', content: title }, { property: 'og:description', content: description },
    { property: 'og:type', content: 'website' }, { property: 'og:url', content: `${origin}/` },
    { tagName: 'link', rel: 'canonical', href: `${origin}/` },
  ];
}

export default function Home() {
  const root = useRouteLoaderData<typeof rootLoader>('root');
  return (
    <main className="mx-auto max-w-3xl px-5 py-20">
      <h1 className="text-4xl font-bold leading-tight sm:text-5xl">{title}</h1>
      <p className="mt-5 max-w-prose text-lg text-ink-soft">{description}</p>
      <div className="mt-8 flex flex-wrap gap-3">
        <a href="/register" className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">Register your restaurant</a>
        <a href="/login" className="flex min-h-12 items-center rounded-control border border-line bg-surface px-5 font-semibold">Sign in</a>
      </div>
      <div className="mt-10"><ThemeSelect initial={root?.theme ?? 'SYSTEM'} /></div>
    </main>
  );
}
