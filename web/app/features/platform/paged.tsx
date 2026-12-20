import { useInfiniteQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Button, Loading, Notice } from '~/components/ui';

export function PagedList<T>({ queryKey, load, empty, children }: { queryKey: unknown[]; load: (cursor?: string) => Promise<{ data: T[]; nextCursor?: string | null }>; empty: string; children: (row: T) => ReactNode }) {
  const q = useInfiniteQuery({ queryKey, queryFn: ({ pageParam }) => load(pageParam), initialPageParam: undefined as string | undefined, getNextPageParam: (last) => last.nextCursor ?? undefined });
  if (q.isPending) return <Loading />;
  const rows = q.data?.pages.flatMap((p) => p.data) ?? [];
  return (
    <div className="space-y-4">
      {q.isError && <><Notice tone="error">{q.error.message}</Notice><Button look="secondary" onClick={() => void q.refetch()}>Try again</Button></>}
      {!q.isError && rows.length === 0 && <p className="py-8 text-ink-soft">{empty}</p>}
      {rows.length > 0 && <ul className="divide-y divide-line border-y border-line">{rows.map(children)}</ul>}
      {q.hasNextPage && <Button look="secondary" busy={q.isFetchingNextPage} onClick={() => void q.fetchNextPage()}>Show more</Button>}
    </div>
  );
}
