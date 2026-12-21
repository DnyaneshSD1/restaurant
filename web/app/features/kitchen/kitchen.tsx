import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { KitchenTicket } from '~/components/kitchen-ticket';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Choice, Notice } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';
import { useLiveConnected, useLiveMessages, usePollWhenOffline } from '~/lib/live';
import { useCan } from '~/lib/session';
import { useBranches } from '../restaurant/shared';

type Ticket = Schemas['KitchenTicket'];
const columns: [string, Ticket['status'][]][] = [['New', ['CONFIRMED']], ['Cooking', ['ACCEPTED', 'PREPARING']], ['Ready to serve', ['READY']]];

/** A short two-tone chime. Browsers allow sound only after a tap, so the cook turns it on once per shift. */
export function chime(context: AudioContext) {
  for (const [at, hz] of [[0, 880], [0.18, 1175]] as const) {
    const tone = context.createOscillator();
    const level = context.createGain();
    tone.frequency.value = hz;
    level.gain.setValueAtTime(0.25, context.currentTime + at);
    level.gain.exponentialRampToValueAtTime(0.001, context.currentTime + at + 0.35);
    tone.connect(level).connect(context.destination);
    tone.start(context.currentTime + at);
    tone.stop(context.currentTime + at + 0.4);
  }
}

/** The kitchen display: big cards for a tablet on the wall, rush orders first, then the oldest. */
export function Kitchen() {
  const can = useCan();
  const queries = useQueryClient();
  const branches = useBranches();
  const [branchId, setBranch] = useState('');
  const [now, setNow] = useState(() => new Date());
  const [rejecting, setRejecting] = useState<Ticket | null>(null);
  const sound = useRef<AudioContext | null>(null);
  const [soundOn, setSoundOn] = useState(false);
  const live = useLiveConnected();
  const poll = usePollWhenOffline(5_000);
  const tickets = useQuery({ queryKey: ['kitchen', branchId], refetchInterval: poll, queryFn: () => unwrap(api.GET('/kitchen/tickets', { params: { query: { branchId: branchId || undefined } } })) });

  useEffect(() => { const t = setInterval(() => setNow(new Date()), 30_000); return () => clearInterval(t); }, []);
  useLiveMessages((m) => {
    // A new ticket reaches the kitchen once a person has confirmed the order.
    if (m.type === 'order' && (m.event === 'OrderConfirmed' || (m.event === 'OrderPlaced' && m.status === 'CONFIRMED')) && sound.current) chime(sound.current);
  });

  const refresh = () => queries.invalidateQueries({ queryKey: ['kitchen'] });
  const move = useMutation({
    mutationFn: ({ t, to, reason }: { t: Ticket; to: Ticket['status']; reason?: string }) => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id: t.orderId } }, body: { to, reason, version: t.version } })),
    onSettled: refresh,
  });
  const prep = useMutation({
    mutationFn: ({ id, to }: { id: string; to: 'PREPARING' | 'PREPARED' }) => unwrap(api.POST('/kitchen/lines/{id}/prep', { params: { path: { id } }, body: { prep: to } })),
    onSettled: refresh,
  });
  const error = move.error ?? prep.error;

  const turnOnSound = () => {
    const Context = window.AudioContext ?? (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    sound.current ??= new Context();
    void sound.current.resume();
    chime(sound.current);
    setSoundOn(true);
  };

  return (
    <>
      <div className="mb-5 flex flex-wrap items-end justify-between gap-4">
        <h1 className="text-3xl font-bold">Kitchen</h1>
        <div className="flex flex-wrap items-end gap-3">
          {(branches.data?.length ?? 0) > 1 && <Choice label="Branch" value={branchId} onChange={(e) => setBranch(e.target.value)}><option value="">All my branches</option>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
          <Button look="secondary" onClick={() => (soundOn ? setSoundOn(false) : turnOnSound())} aria-pressed={soundOn}>{soundOn ? 'Sound on' : 'Turn on sound'}</Button>
        </div>
      </div>
      {!live && <div className="mb-4"><Notice>Live updates are reconnecting. The screen checks for new orders every few seconds meanwhile.</Notice></div>}
      {error && <div className="mb-4"><Notice tone="error">{error.message}</Notice></div>}
      <QueryView query={tickets}>{(list) => (
        <div className="grid items-start gap-6 xl:grid-cols-3">
          {columns.map(([title, statuses]) => {
            const mine = list.filter((t) => statuses.includes(t.status));
            return (
              <section key={title} aria-label={title}>
                <h2 className="mb-3 text-xl font-bold">{title} <span className="text-ink-soft">({mine.length})</span></h2>
                {mine.length === 0 ? <p className="rounded-card border border-dashed border-line p-6 text-ink-soft">{title === 'New' ? 'No new orders. They appear here with a chime when sound is on.' : 'Nothing here.'}</p> : (
                  <ul className="grid gap-4 sm:grid-cols-2 xl:grid-cols-1">
                    {mine.map((t) => (
                      <li key={t.orderId}>
                        <KitchenTicket ticket={t} now={now} busy={move.isPending || prep.isPending}
                          onMove={(to) => (to === 'REJECTED' ? setRejecting(t) : move.mutate({ t, to }))}
                          onPrep={can('kitchen.advance') ? (line, to) => prep.mutate({ id: line.id, to }) : undefined} />
                      </li>
                    ))}
                  </ul>
                )}
              </section>
            );
          })}
        </div>
      )}</QueryView>
      {rejecting && <ReasonDialog title={`Reject ${rejecting.place}, order ${rejecting.number}?`} text="The waiter and the guest are told the kitchen cannot make it." label="Reject order" danger
        act={(reason) => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id: rejecting.orderId } }, body: { to: 'REJECTED', reason, version: rejecting.version } }))}
        onClose={() => setRejecting(null)} onDone={() => { setRejecting(null); void refresh(); }} />}
    </>
  );
}
