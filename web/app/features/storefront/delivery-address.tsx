import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Check, Choice, Field, Notice } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';
import { deliveryTo, savedAddress, states } from '~/lib/schemas';
import type { Me } from '~/lib/session';

type Form = { name: string; phone: string; line1: string; line2: string; landmark: string; city: string; pinCode: string; stateCode: string; label: string };

const oneLine = (a: Schemas['Address']) => [a.line1, a.line2, a.city, a.pinCode].filter(Boolean).join(', ');

/** A saved address or a new one, plus the name and number for the door. */
export function DeliveryAddressChooser({ me, value, onChange }: { me: Me; value?: Schemas['DeliveryAddress']; onChange: (a?: Schemas['DeliveryAddress']) => void }) {
  const client = useQueryClient();
  const saved = useQuery({ queryKey: ['me', 'addresses'], queryFn: () => unwrap(api.GET('/me/addresses')) });
  const [picked, setPicked] = useState<string>('new');
  const [form, setForm] = useState<Form>({ name: me.fullName ?? '', phone: me.phone?.replace(/^\+91/, '') ?? '', line1: '', line2: '', landmark: '', city: '', pinCode: '', stateCode: '', label: '' });
  const [keep, setKeep] = useState(false);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const save = useMutation({
    mutationFn: (a: Schemas['SavedAddress']) => unwrap(api.POST('/me/addresses', { body: a })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['me', 'addresses'] }),
  });
  const set = (k: keyof Form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const choose = (id: string) => {
    setPicked(id);
    const a = saved.data?.find((s) => s.id === id)?.address;
    if (a) setForm((f) => ({ ...f, line1: a.line1, line2: a.line2 ?? '', city: a.city, pinCode: a.pinCode, stateCode: a.stateCode }));
  };
  const use = () => {
    const found: Record<string, string> = {};
    const d = deliveryTo.safeParse(form);
    if (!d.success) for (const i of d.error.issues) found[String(i.path[0])] ??= i.message;
    const s = keep && picked === 'new' ? savedAddress.safeParse(form) : null;
    if (s && !s.success) for (const i of s.error.issues) found[String(i.path[0])] ??= i.message;
    setErrors(found);
    if (!d.success || (s && !s.success)) return;
    onChange(d.data);
    if (s?.success) {
      const { label, ...address } = s.data;
      save.mutate({ label, address });
    }
  };
  if (value) {
    return (
      <section aria-label="Delivery address" className="rounded-control border border-line p-4">
        <p className="font-semibold">Deliver to {value.name}, {value.phone}</p>
        <p className="text-ink-soft">{[value.line1, value.line2, value.landmark, value.city, value.pinCode].filter(Boolean).join(', ')}</p>
        {save.isError && <Notice tone="error">The order can go ahead, but the address was not saved: {save.error.message}</Notice>}
        <Button look="secondary" className="mt-3" onClick={() => onChange(undefined)}>Change</Button>
      </section>
    );
  }
  return (
    <fieldset className="space-y-4">
      <legend className="mb-2 text-lg font-bold">Where should we deliver?</legend>
      {saved.data && saved.data.length > 0 && (
        <div className="space-y-2">
          {saved.data.map((s) => (
            <label key={s.id} className="flex min-h-12 cursor-pointer items-center gap-3 rounded-control border border-line px-4">
              <input type="radio" name="saved-address" checked={picked === s.id} onChange={() => choose(s.id!)} />
              <span><span className="font-semibold">{s.label ?? 'Saved address'}</span> <span className="text-ink-soft">{oneLine(s.address)}</span></span>
            </label>
          ))}
          <label className="flex min-h-12 cursor-pointer items-center gap-3 rounded-control border border-line px-4">
            <input type="radio" name="saved-address" checked={picked === 'new'} onChange={() => setPicked('new')} /> <span className="font-semibold">A new address</span>
          </label>
        </div>
      )}
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label="Name for the door" autoComplete="name" value={form.name} onChange={set('name')} error={errors.name} />
        <Field label="Mobile number" type="tel" inputMode="tel" autoComplete="tel-national" value={form.phone} onChange={set('phone')} error={errors.phone} />
      </div>
      {picked === 'new' && (
        <>
          <Field label="House and street" autoComplete="address-line1" value={form.line1} onChange={set('line1')} error={errors.line1} />
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="Area (optional)" autoComplete="address-line2" value={form.line2} onChange={set('line2')} />
            <Field label="Landmark (optional)" value={form.landmark} onChange={set('landmark')} />
            <Field label="City" autoComplete="address-level2" value={form.city} onChange={set('city')} error={errors.city} />
            <Field label="PIN code" inputMode="numeric" autoComplete="postal-code" maxLength={6} value={form.pinCode} onChange={set('pinCode')} error={errors.pinCode} />
          </div>
          <Check label="Save this address for next time" checked={keep} onChange={(e) => setKeep(e.target.checked)} />
          {keep && (
            <div className="grid gap-4 sm:grid-cols-2">
              <Choice label="State" value={form.stateCode} onChange={set('stateCode')} error={errors.stateCode}>
                <option value="">Choose the state</option>{states.map(([c, n]) => <option key={c} value={c}>{n}</option>)}
              </Choice>
              <Field label="Call it (optional)" placeholder="Home, Office" maxLength={40} value={form.label} onChange={set('label')} error={errors.label} />
            </div>
          )}
        </>
      )}
      <Button look="secondary" onClick={use}>Deliver here</Button>
    </fieldset>
  );
}
