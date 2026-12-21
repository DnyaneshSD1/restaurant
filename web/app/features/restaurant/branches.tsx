import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';
import { states } from '~/lib/schemas';
import { useBranches } from './shared';

type Branch = Schemas['Branch'];
type Hours = NonNullable<Branch['hours']>;
const statusWords = { DRAFT: 'Not open yet', OPEN: 'Open', PAUSED: 'Paused', CLOSED: 'Closed for good' };
const days = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

export function Branches() {
  const branches = useBranches();
  const [editing, setEditing] = useState<Branch | 'new' | null>(null);
  return (
    <>
      <PageTitle action={<Button onClick={() => setEditing('new')}>Add a branch</Button>}>Branches</PageTitle>
      <QueryView query={branches}>{(list) => list.length === 0 ? <p className="text-ink-soft">No branches yet.</p> : (
        <ul className="divide-y divide-line border-y border-line">{list.map((b) => (
          <li key={b.id} className="flex flex-wrap items-center justify-between gap-3 py-4">
            <div><h2 className="text-lg font-bold">{b.name}</h2><p className="text-ink-soft">{statusWords[b.status]}, {b.address.line1}, {b.address.city}</p></div>
            {b.status !== 'CLOSED' && <Button look="secondary" aria-label={`Edit ${b.name}`} onClick={() => setEditing(b)}>Edit</Button>}
          </li>
        ))}</ul>
      )}</QueryView>
      {editing && <BranchForm branch={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </>
  );
}

function BranchForm({ branch, onClose }: { branch?: Branch; onClose: () => void }) {
  const queries = useQueryClient();
  const taxes = useQuery({ queryKey: ['tax-registrations'], queryFn: () => unwrap(api.GET('/tax-registrations')) });
  const [f, setF] = useState({ name: branch?.name ?? '', line1: branch?.address.line1 ?? '', city: branch?.address.city ?? '', stateCode: branch?.address.stateCode ?? '', pinCode: branch?.address.pinCode ?? '', tax: branch?.taxRegistrationId ?? '', fssai: branch?.fssaiLicence ?? '', status: branch?.status ?? 'DRAFT' });
  const set = (change: Partial<typeof f>) => setF((old) => ({ ...old, ...change }));
  const [hours, setHours] = useState<Hours>(branch?.hours ?? []);
  const save = useMutation({
    mutationFn: () => {
      const input: Schemas['BranchInput'] = { name: f.name, address: { ...branch?.address, line1: f.line1, city: f.city, stateCode: f.stateCode, pinCode: f.pinCode }, taxRegistrationId: f.tax || undefined, fssaiLicence: f.fssai || undefined, status: f.status, hours };
      return unwrap(branch ? api.PUT('/branches/{id}', { params: { path: { id: branch.id } }, body: input }) : api.POST('/branches', { body: input }));
    },
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['branches'] }); onClose(); },
  });
  const opening = f.status === 'OPEN' && branch?.status !== 'OPEN' && branch?.status !== 'PAUSED';
  return (
    <Dialog wide title={branch ? `Edit ${branch.name}` : 'Add a branch'} onClose={onClose}>
      <form className="space-y-6" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Branch name" required maxLength={80} value={f.name} onChange={(e) => set({ name: e.target.value })} />
          <Choice label="Status" value={f.status} onChange={(e) => set({ status: e.target.value as Branch['status'] })}>{Object.entries(statusWords).filter(([k]) => branch || k !== 'CLOSED').map(([k, v]) => <option key={k} value={k}>{v}</option>)}</Choice>
          <Field label="Street address" required maxLength={200} value={f.line1} onChange={(e) => set({ line1: e.target.value })} />
          <Field label="City" required maxLength={80} value={f.city} onChange={(e) => set({ city: e.target.value })} />
          <Choice label="State" required value={f.stateCode} onChange={(e) => set({ stateCode: e.target.value, tax: '' })}><option value="">Choose a state</option>{states.map(([v, n]) => <option key={v} value={v}>{n}</option>)}</Choice>
          <Field label="PIN code" required inputMode="numeric" pattern="[1-9][0-9]{5}" maxLength={6} value={f.pinCode} onChange={(e) => set({ pinCode: e.target.value })} />
          <Choice label="GST registration" hint="Add more in Settings." value={f.tax} onChange={(e) => set({ tax: e.target.value })}><option value="">Choose one</option>{taxes.data?.filter((t) => t.stateCode === f.stateCode).map((t) => <option key={t.id} value={t.id}>{t.gstin ?? `${t.legalName}, not registered`}</option>)}</Choice>
          <Field label="FSSAI licence (optional)" inputMode="numeric" pattern="[0-9]{14}" maxLength={14} value={f.fssai} onChange={(e) => set({ fssai: e.target.value })} />
        </div>
        {opening && <Notice>An open branch takes orders and counts towards your subscription.</Notice>}
        {f.status === 'CLOSED' && <Notice tone="error">A closed branch cannot be opened again. Choose Paused for a break.</Notice>}
        <fieldset className="min-w-0 space-y-2"><legend className="mb-2 text-lg font-bold">Opening hours</legend>
          <p className="text-ink-soft">For your guests to see. To stop taking orders, set the status to Paused.</p>
          {days.map((d, i) => {
            const mine = hours.filter((h) => h.weekday === i + 1);
            const put = (next: Hours) => setHours([...hours.filter((h) => h.weekday !== i + 1), ...next]);
            return (
              <div key={d} className="flex flex-wrap items-center gap-3 border-b border-line py-2">
                <strong className="w-28">{d}</strong>{mine.length === 0 && <span className="text-ink-soft">Closed</span>}
                {mine.map((h, n) => (
                  <span key={n} className="flex flex-wrap items-center gap-2">
                    <input type="time" required aria-label={`${d} opens ${n + 1}`} className="min-h-12 rounded-control border border-line bg-surface px-2" value={h.opens} onChange={(e) => put(mine.map((x, k) => (k === n ? { ...x, opens: e.target.value } : x)))} />to
                    <input type="time" required aria-label={`${d} closes ${n + 1}`} className="min-h-12 rounded-control border border-line bg-surface px-2" value={h.closes} onChange={(e) => put(mine.map((x, k) => (k === n ? { ...x, closes: e.target.value } : x)))} />
                    <button type="button" className="min-h-12 px-1 underline" aria-label={`Remove ${d} hours ${n + 1}`} onClick={() => put(mine.filter((_, k) => k !== n))}>Remove</button>
                  </span>
                ))}
                {mine.length < 3 && <button type="button" className="min-h-12 px-1 underline" aria-label={`Add hours on ${d}`} onClick={() => put([...mine, { weekday: i + 1, opens: '11:00', closes: '23:00' }])}>Add hours</button>}
              </div>
            );
          })}
        </fieldset>
        <div className="flex gap-3"><Button type="submit" busy={save.isPending}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}
