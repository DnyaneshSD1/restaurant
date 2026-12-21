import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, body, unwrap } from '~/lib/api';
import { when } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { QueryView } from './query-view';
import { Button, Dialog, Notice } from './ui';

/** The count of unread notices; opening it lists the latest and lets people clear them. */
export function NotificationBell() {
  const [open, setOpen] = useState(false);
  const poll = usePollWhenOffline(30_000);
  const unread = useQuery({ queryKey: ['notifications', 'unread'], refetchInterval: poll, queryFn: () => body(api.GET('/me/notifications', { params: { query: { unread: true, limit: 50 } } })) });
  const count = unread.data?.data.length ?? 0;
  const label = count === 0 ? 'Notifications, none unread' : `Notifications, ${count >= 50 ? '50 or more' : count} unread`;
  return (
    <>
      <button type="button" onClick={() => setOpen(true)} aria-label={label} className="relative flex min-h-12 min-w-12 items-center justify-center rounded-control border border-line bg-surface px-3 font-semibold">
        <svg aria-hidden viewBox="0 0 24 24" className="size-6" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d="M6 8a6 6 0 1 1 12 0c0 7 3 9 3 9H3s3-2 3-9" /><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0" /></svg>
        {count > 0 && <span aria-hidden className="absolute -right-1 -top-1 min-w-6 rounded-full bg-danger px-1.5 text-center text-sm leading-6 text-on-danger">{count >= 50 ? '50+' : count}</span>}
      </button>
      {open && <Notices onClose={() => setOpen(false)} />}
    </>
  );
}

function Notices({ onClose }: { onClose: () => void }) {
  const queries = useQueryClient();
  const list = useQuery({ queryKey: ['notifications', 'all'], queryFn: () => body(api.GET('/me/notifications', { params: { query: { limit: 30 } } })) });
  const done = () => queries.invalidateQueries({ queryKey: ['notifications'] });
  const read = useMutation({ mutationFn: (id: string) => body(api.POST('/me/notifications/{id}/read', { params: { path: { id } } })), onSettled: done });
  const readAll = useMutation({ mutationFn: () => body(api.POST('/me/notifications/read-all')), onSettled: done });
  return (
    <Dialog title="Notifications" onClose={onClose}>
      {(read.isError || readAll.isError) && <Notice tone="error">{(read.error ?? readAll.error)?.message}</Notice>}
      <QueryView query={list}>{({ data }) => data.length === 0 ? <p className="text-ink-soft">Nothing yet. New orders, ready food and bill requests appear here.</p> : (
        <ul className="max-h-[60dvh] divide-y divide-line overflow-y-auto">
          {data.map((n) => (
            <li key={n.id} className="flex items-start justify-between gap-3 py-3">
              <span className={n.readAt ? 'text-ink-soft' : ''}><strong className="block">{n.title}</strong>{n.body}<span className="block text-sm text-ink-soft">{when(n.createdAt)}</span></span>
              {!n.readAt && <Button look="secondary" busy={read.isPending && read.variables === n.id} onClick={() => read.mutate(n.id)} aria-label={`Mark “${n.title}” as read`}>Read</Button>}
            </li>
          ))}
        </ul>
      )}</QueryView>
      <div className="flex flex-wrap gap-2">
        <Button busy={readAll.isPending} onClick={() => readAll.mutate()}>Mark all as read</Button>
        <Button look="secondary" onClick={onClose}>Close</Button>
      </div>
    </Dialog>
  );
}
