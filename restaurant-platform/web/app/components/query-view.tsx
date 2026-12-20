import type { UseQueryResult } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Button, Loading, Notice } from './ui';

/** Loading, failed and loaded states in one place, so no screen forgets one. */
export function QueryView<T>({ query, children }: { query: UseQueryResult<T>; children: (data: T) => ReactNode }) {
  if (query.isPending) return <Loading />;
  if (query.isError) {
    return (
      <div className="space-y-3">
        <Notice tone="error">{query.error.message}</Notice>
        <Button look="secondary" onClick={() => void query.refetch()}>Try again</Button>
      </div>
    );
  }
  return <>{children(query.data)}</>;
}
