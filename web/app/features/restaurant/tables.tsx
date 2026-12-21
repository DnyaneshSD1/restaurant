import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { QueryView } from '~/components/query-view';
import { usePollWhenOffline } from '~/lib/live';
import { TableTile, type TableState } from '~/components/table-tile';
import { Button, Check, Dialog, Field, linkButton, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { useCan } from '~/lib/session';
import { useBranches, useTables } from './shared';

type Table = Schemas['Table'];
type Order = Schemas['Order'];

export function tableState(t: Table, orders: Order[]): TableState {
  const mine = orders.filter((o) => o.branchId === t.branchId && o.tableLabel === t.label);
  if (t.billRequestedAt) return 'BILL';
  return mine.some((o) => o.status === 'READY') ? 'READY' : mine.length ? 'ORDERED' : t.openSessionId ? 'SEATED' : 'FREE';
}

export function Tables() {
  const can = useCan();
  const branches = useBranches();
  const tables = useTables();
  const poll = usePollWhenOffline(10_000);
  const orders = useQuery({ queryKey: ['orders', 'live', ''], refetchInterval: poll, queryFn: () => body(api.GET('/orders', { params: { query: { live: true, limit: 100 } } })) });
  const [editing, setEditing] = useState<Table | { branchId: string } | null>(null);
  const [openId, setOpen] = useState('');
  const opened = tables.data?.find((t) => t.id === openId);
  return (
    <>
      <PageTitle>Tables and QR codes</PageTitle>
      <QueryView query={branches}>{(list) => (
        <QueryView query={tables}>{(all) => (
          <div className="space-y-10">
            {can('table.manage') && <QrPanel title="For the whole restaurant" text="For your website or the entrance. Guests choose a branch and order to take away." />}
            {list.filter((b) => b.status !== 'CLOSED').map((b) => {
              const mine = all.filter((t) => t.branchId === b.id);
              const live = orders.data?.data ?? [];
              return (
                <section key={b.id} aria-label={b.name}>
                  <div className="mb-3 flex flex-wrap items-center justify-between gap-3"><h2 className="text-xl font-bold">{b.name}</h2>{can('table.manage') && <Button look="secondary" aria-label={`Add a table to ${b.name}`} onClick={() => setEditing({ branchId: b.id })}>Add a table</Button>}</div>
                  {b.status !== 'OPEN' && <div className="mb-3"><Notice>This branch is not open yet, so its codes do not take orders.</Notice></div>}
                  {mine.length === 0 ? <p className="text-ink-soft">No tables yet.</p> : (
                    <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-5">
                      {mine.filter((t) => t.active).map((t) => <TableTile key={t.id} label={t.label} seats={t.seats} state={tableState(t, live)} onOpen={() => setOpen(t.id!)} />)}
                    </div>
                  )}
                  {can('table.manage') && mine.some((t) => !t.active) && <p className="mt-3 text-ink-soft">Not in use: {mine.filter((t) => !t.active).map((t) => <button key={t.id} type="button" className="mr-2 min-h-12 underline" onClick={() => setEditing(t)}>{t.label}</button>)}</p>}
                </section>
              );
            })}
          </div>
        )}</QueryView>
      )}</QueryView>
      {opened && <TableDialog table={opened} onClose={() => setOpen('')} onEdit={() => { setOpen(''); setEditing(opened); }} />}
      {editing && <TableForm table={'id' in editing ? editing : undefined} branchId={editing.branchId} onClose={() => setEditing(null)} />}
    </>
  );
}

function TableDialog({ table, onClose, onEdit }: { table: Table; onClose: () => void; onEdit: () => void }) {
  const can = useCan();
  const queries = useQueryClient();
  const clear = useMutation({ mutationFn: () => body(api.POST('/tables/{id}/clear', { params: { path: { id: table.id! } } })), onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['tables'] }); onClose(); } });
  return (
    <Dialog title={`Table ${table.label}`} onClose={onClose}>
      {clear.isError && <Notice tone="error">{clear.error.message}</Notice>}
      <div className="flex flex-wrap gap-3">
        {can('order.create') && <Link to={`/restaurant/orders/new?table=${table.id}`} className={linkButton}>New order</Link>}
        {can('order.advance') && table.openSessionId && <Button look="secondary" busy={clear.isPending} onClick={() => clear.mutate()}>Guests have left</Button>}
        {can('table.manage') && <Button look="secondary" onClick={onEdit}>Edit table</Button>}
      </div>
      {can('table.manage') && <><QrPanel title="QR code" text="Guests scan it to order to this table." tableId={table.id} /><Waiters table={table} /></>}
      <Button look="secondary" onClick={onClose}>Close</Button>
    </Dialog>
  );
}

function QrPanel({ title, text, tableId }: { title: string; text: string; tableId?: string }) {
  const queries = useQueryClient();
  const codes = useQuery({ queryKey: ['qr-codes'], queryFn: () => unwrap(api.GET('/qr-codes')) });
  const [colour, setColour] = useState('#000000');
  const [logo, setLogo] = useState(false);
  const [replacing, setReplacing] = useState(false);
  const make = useMutation({ mutationFn: () => unwrap(api.POST('/qr-codes', { body: { tableId, foreground: colour, logo } })), onSuccess: async () => { setReplacing(false); await queries.invalidateQueries({ queryKey: ['qr-codes'] }); } });
  const code = codes.data?.find((c) => (tableId ? c.tableId === tableId : !c.branchId && !c.tableId));
  return (
    <section aria-label={title} className="rounded-card border border-line p-4">
      <h3 className="text-lg font-bold">{title}</h3>
      <p className="mb-3 text-ink-soft">{text}</p>
      {codes.isError && <Notice tone="error">{codes.error.message}</Notice>}
      {code && !replacing && (
        <div className="flex flex-wrap items-center gap-4">
          <img src={code.pngUrl} alt="QR code" width={120} height={120} className="rounded-control border border-line" />
          <div className="flex flex-wrap gap-3">
            <a href={code.pdfUrl} download="qr-code.pdf" className={linkButton}>Card to print (PDF)</a>
            <a href={code.pngUrl} download="qr-code.png" className={linkButton}>Picture (PNG)</a>
            <Button look="secondary" onClick={() => setReplacing(true)}>Replace</Button>
          </div>
        </div>
      )}
      {codes.isSuccess && (!code || replacing) && (
        <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); make.mutate(); }}>
          {replacing && <Notice>The printed code stops working at once.</Notice>}
          {make.isError && <Notice tone="error">{make.error.message}</Notice>}
          <label className="flex min-h-12 items-center gap-3"><input type="color" value={colour} onChange={(e) => setColour(e.target.value)} className="h-10 w-14" />Colour</label>
          <Check label="Put our logo in the middle" checked={logo} onChange={(e) => setLogo(e.target.checked)} />
          <div className="flex gap-3"><Button type="submit" busy={make.isPending}>{replacing ? 'Make a new code' : 'Make a QR code'}</Button>{replacing && <Button look="secondary" onClick={() => setReplacing(false)}>Keep the old one</Button>}</div>
        </form>
      )}
    </section>
  );
}

function Waiters({ table }: { table: Table }) {
  const can = useCan();
  const queries = useQueryClient();
  const team = useQuery({ queryKey: ['members'], enabled: can('member.view'), queryFn: () => unwrap(api.GET('/members')) });
  const save = useMutation({ mutationFn: (membershipIds: string[]) => body(api.PUT('/tables/{id}/assignments', { params: { path: { id: table.id! } }, body: { membershipIds } })), onSuccess: () => queries.invalidateQueries({ queryKey: ['tables'] }) });
  const here = team.data?.filter((m) => m.status === 'ACTIVE' && m.branchIds.includes(table.branchId)) ?? [];
  const mine = table.assignedTo ?? [];
  if (here.length === 0) return null;
  return (
    <fieldset>
      <legend className="text-lg font-bold">Who looks after this table</legend>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      {here.map((m) => <Check key={m.id} label={m.fullName} hint={m.roleName} disabled={save.isPending} checked={mine.includes(m.id)} onChange={(e) => save.mutate(e.target.checked ? [...mine, m.id] : mine.filter((x) => x !== m.id))} />)}
    </fieldset>
  );
}

function TableForm({ table, branchId, onClose }: { table?: Table; branchId: string; onClose: () => void }) {
  const queries = useQueryClient();
  const [label, setLabel] = useState(table?.label ?? '');
  const [seats, setSeats] = useState(String(table?.seats ?? 4));
  const [area, setArea] = useState(table?.area ?? '');
  const [active, setActive] = useState(table?.active ?? true);
  const save = useMutation({
    mutationFn: () => { const t = { branchId, label: label.trim(), seats: Number(seats), area: area.trim() || undefined, active }; return unwrap(table ? api.PUT('/tables/{id}', { params: { path: { id: table.id! } }, body: t }) : api.POST('/tables', { body: t })); },
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['tables'] }); onClose(); },
  });
  return (
    <Dialog title={table ? `Edit table ${table.label}` : 'Add a table'} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Field label="Number or name" required maxLength={20} value={label} onChange={(e) => setLabel(e.target.value)} />
        <Field label="Seats" type="number" min={1} max={100} required value={seats} onChange={(e) => setSeats(e.target.value)} />
        <Field label="Area (optional)" hint="For example: Terrace" maxLength={40} value={area} onChange={(e) => setArea(e.target.value)} />
        {table && <Check label="In use" checked={active} onChange={(e) => setActive(e.target.checked)} />}
        <div className="flex gap-3"><Button type="submit" busy={save.isPending}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}
