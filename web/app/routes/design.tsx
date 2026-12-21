import { useState } from 'react';
import { useRouteLoaderData } from 'react-router';
import { KitchenTicket } from '~/components/kitchen-ticket';
import { TableTile } from '~/components/table-tile';
import { ThemeSelect } from '~/components/theme-select';
import { Button } from '~/components/ui';
import type { Schemas } from '~/lib/api';
import type { loader as rootLoader } from '~/root';

export const meta = () => [{ title: 'Design reference' }, { name: 'robots', content: 'noindex' }];

const now = new Date('2026-12-20T14:30:00Z');
const line = (id: string, name: string, quantity: number, extra: Partial<Schemas['OrderLine']> = {}): Schemas['OrderLine'] =>
  ({ id, name, quantity, unitPrice: 14000, lineTotal: 14000 * quantity, choices: [], prep: 'WAITING', ...extra });
const ticket = (n: number, place: string, status: Schemas['KitchenTicket']['status'], ago: number, lines: Schemas['OrderLine'][]): Schemas['KitchenTicket'] =>
  ({ orderId: String(n), number: `A-${n}`, place, fulfilment: 'DINE_IN', status, priority: 0, placedAt: new Date(now.getTime() - ago * 60_000).toISOString(), lines, version: 1, allowedNext: ({ CONFIRMED: ['ACCEPTED', 'REJECTED'], ACCEPTED: ['PREPARING'], PREPARING: ['READY'] } as Record<string, Schemas['KitchenTicket']['status'][]>)[status] ?? [] });
const samples = [
  ticket(41, 'Table 7', 'CONFIRMED', 1, [line('1', 'Paneer butter masala', 2, { instructions: 'No onion' }), line('2', 'Garlic naan', 4)]),
  ticket(40, 'Table 3', 'ACCEPTED', 4, [line('3', 'Masala dosa', 3)]),
  ticket(38, 'Takeaway', 'PREPARING', 11, [line('4', 'Veg biryani', 1, { prep: 'PREPARED' }), line('5', 'Raita', 1)]),
  ticket(36, 'Table 12', 'READY', 16, [line('6', 'Chole bhature', 2, { prep: 'PREPARED' })]),
];

export default function Design() {
  const root = useRouteLoaderData<typeof rootLoader>('root');
  const [tickets, setTickets] = useState(samples);
  return (
    <main className="mx-auto max-w-7xl px-5 py-10">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div><h1 className="text-3xl font-bold">Design reference</h1><p className="text-ink-soft">Sample data. Development builds only.</p></div>
        <ThemeSelect initial={root?.theme ?? 'SYSTEM'} />
      </div>
      <h2 className="mb-4 mt-10 text-xl font-semibold">Kitchen tickets</h2>
      <div className="grid items-stretch gap-4 sm:grid-cols-2 xl:grid-cols-4">
        {tickets.map((t) => (
          <KitchenTicket key={t.orderId} ticket={t} now={now}
            onMove={(status) => setTickets((all) => all.map((x) => (x.orderId === t.orderId ? { ...x, status } : x)))} />
        ))}
      </div>
      <h2 className="mb-4 mt-12 text-xl font-semibold">Waiter table grid</h2>
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
        <TableTile label="3" seats={4} state="ORDERED" total={42000} onOpen={() => {}} />
        <TableTile label="5" seats={2} state="FREE" onOpen={() => {}} />
        <TableTile label="7" seats={4} state="SEATED" onOpen={() => {}} />
        <TableTile label="9" seats={6} state="BILL" total={186000} onOpen={() => {}} />
        <TableTile label="12" seats={4} state="READY" total={29400} onOpen={() => {}} />
      </div>
      <h2 className="mb-4 mt-12 text-xl font-semibold">Buttons</h2>
      <div className="flex flex-wrap gap-3"><Button>Save menu</Button><Button look="secondary">Cancel</Button><Button look="danger">Cancel bill</Button><Button disabled>Saving</Button></div>
    </main>
  );
}
