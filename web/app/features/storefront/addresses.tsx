import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Field, Notice } from '~/components/ui';
import { api, body, unwrap } from '~/lib/api';
import { savedAddress, states } from '~/lib/schemas';

const blank = { label: '', line1: '', line2: '', city: '', stateCode: '', pinCode: '' };

/** Addresses this person keeps for delivery. They belong to the person, not to any restaurant. */
export function Addresses() {
  const client = useQueryClient();
  const list = useQuery({ queryKey: ['me', 'addresses'], queryFn: () => unwrap(api.GET('/me/addresses')) });
  const [form, setForm] = useState(blank);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const done = () => client.invalidateQueries({ queryKey: ['me', 'addresses'] });
  const add = useMutation({ mutationFn: (a: { label?: string; address: Omit<ReturnType<typeof savedAddress.parse>, 'label'> }) => unwrap(api.POST('/me/addresses', { body: a })),
    onSuccess: () => { setForm(blank); void done(); } });
  const remove = useMutation({ mutationFn: (id: string) => body(api.DELETE('/me/addresses/{id}', { params: { path: { id } } })), onSettled: done });
  const set = (k: keyof typeof blank) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    const r = savedAddress.safeParse(form);
    const found: Record<string, string> = {};
    if (!r.success) for (const i of r.error.issues) found[String(i.path[0])] ??= i.message;
    setErrors(found);
    if (r.success) { const { label, ...address } = r.data; add.mutate({ label, address }); }
  };
  return (
    <div className="space-y-8">
      <QueryView query={list}>{(rows) => rows.length === 0 ? <p className="text-ink-soft">No saved addresses yet.</p> : (
        <ul className="space-y-3">
          {rows.map((a) => (
            <li key={a.id} className="flex flex-wrap items-center justify-between gap-3 rounded-card border border-line bg-surface p-4">
              <span><span className="block font-bold">{a.label ?? 'Address'}</span><span className="text-ink-soft">{[a.address.line1, a.address.line2, a.address.city, a.address.pinCode].filter(Boolean).join(', ')}</span></span>
              <Button look="secondary" busy={remove.isPending && remove.variables === a.id} onClick={() => remove.mutate(a.id!)} aria-label={`Delete ${a.label ?? a.address.line1}`}>Delete</Button>
            </li>
          ))}
        </ul>
      )}</QueryView>
      {remove.isError && <Notice tone="error">{remove.error.message}</Notice>}
      <form onSubmit={submit} className="space-y-4 rounded-card border border-line bg-surface p-5" noValidate>
        <h2 className="text-xl font-bold">Add an address</h2>
        <Field label="Call it (optional)" placeholder="Home, Office" maxLength={40} value={form.label} onChange={set('label')} error={errors.label} />
        <Field label="House and street" autoComplete="address-line1" value={form.line1} onChange={set('line1')} error={errors.line1} />
        <Field label="Area (optional)" autoComplete="address-line2" value={form.line2} onChange={set('line2')} />
        <div className="grid gap-4 sm:grid-cols-3">
          <Field label="City" autoComplete="address-level2" value={form.city} onChange={set('city')} error={errors.city} />
          <Choice label="State" value={form.stateCode} onChange={set('stateCode')} error={errors.stateCode}><option value="">Choose the state</option>{states.map(([c, n]) => <option key={c} value={c}>{n}</option>)}</Choice>
          <Field label="PIN code" inputMode="numeric" maxLength={6} autoComplete="postal-code" value={form.pinCode} onChange={set('pinCode')} error={errors.pinCode} />
        </div>
        {add.isError && <Notice tone="error">{add.error.message}</Notice>}
        <Button type="submit" busy={add.isPending}>Save address</Button>
      </form>
    </div>
  );
}
