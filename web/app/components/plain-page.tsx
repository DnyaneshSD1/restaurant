import type { ReactNode } from 'react';

export function PlainPage({ title, wide, children }: { title: string; wide?: boolean; children: ReactNode }) {
  return (
    <main className={`mx-auto px-5 py-12 sm:py-20 ${wide ? 'max-w-3xl' : 'max-w-md'}`}>
      <a href="/" className="text-sm font-semibold underline">Home</a>
      <h1 className="mb-8 mt-4 text-3xl font-bold">{title}</h1>
      {children}
    </main>
  );
}
export const privateMeta = (title: string) => () => [{ title }, { name: 'robots', content: 'noindex, nofollow' }];
