import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { when } from '~/lib/format';
import { states } from '~/lib/schemas';
import { uploadPicture } from '~/lib/upload';

export function Settings() {
  const restaurant = useQuery({ queryKey: ['restaurant'], queryFn: () => unwrap(api.GET('/restaurant')) });
  const taxes = useQuery({ queryKey: ['tax-registrations'], queryFn: () => unwrap(api.GET('/tax-registrations')) });
  const [adding, setAdding] = useState(false);
  const schemes = { REGULAR: 'Charges GST', COMPOSITION: 'Composition scheme, no GST on bills', UNREGISTERED: 'Not registered, no GST on bills' };
  return (
    <div className="max-w-2xl space-y-10">
      <section><PageTitle>Settings</PageTitle><QueryView query={restaurant}>{(r) => <ProfileForm key={r.name} restaurant={r} />}</QueryView></section>
      <section aria-label="GST registrations">
        <div className="mb-2 flex items-center justify-between gap-3"><h2 className="text-xl font-bold">GST registrations</h2><Button look="secondary" onClick={() => setAdding(true)}>Add one</Button></div>
        <QueryView query={taxes}>{(list) => list.length === 0 ? <p className="text-ink-soft">Add one before you open a branch.</p> : <ul className="divide-y divide-line border-y border-line">{list.map((t) => <li key={t.id} className="py-3"><strong>{t.gstin ?? t.legalName}</strong><span className="block text-ink-soft">{states.find(([c]) => c === t.stateCode)?.[1]}, {schemes[t.scheme]}</span></li>)}</ul>}</QueryView>
      </section>
      {adding && <TaxForm onClose={() => setAdding(false)} />}
    </div>
  );
}

function ProfileForm({ restaurant: r }: { restaurant: Schemas['Restaurant'] }) {
  const queries = useQueryClient();
  const [name, setName] = useState(r.name);
  const [cuisines, setCuisines] = useState(r.cuisines.join(', '));
  const [logo, setLogo] = useState<File>();
  const [cover, setCover] = useState<File>();
  const save = useMutation({
    mutationFn: async () => unwrap(api.PATCH('/restaurant', { body: { name, cuisines: cuisines.split(',').map((c) => c.trim()).filter(Boolean), logoUploadId: logo && (await uploadPicture(logo)).id, coverUploadId: cover && (await uploadPicture(cover)).id } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['restaurant'] }),
  });
  const file = 'JPEG or PNG, up to 5 MB';
  return (
    <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      {save.isSuccess && <Notice tone="success">Saved.</Notice>}
      <Field label="Restaurant name" required minLength={2} maxLength={120} value={name} onChange={(e) => setName(e.target.value)} />
      <Field label="Cuisines" hint="Separate with commas" required value={cuisines} onChange={(e) => setCuisines(e.target.value)} />
      <div className="flex items-end gap-4">{r.logoUrl && <img src={r.logoUrl} alt="Current logo" width={64} height={64} className="size-16 rounded-control border border-line object-contain" />}<div className="grow"><Field label={r.logoUrl ? 'Replace the logo' : 'Logo'} hint={file} type="file" accept="image/jpeg,image/png" onChange={(e) => setLogo(e.target.files?.[0])} /></div></div>
      <div className="flex items-end gap-4">{r.coverUrl && <img src={r.coverUrl} alt="Current cover picture" width={96} height={64} className="h-16 w-24 rounded-control border border-line object-cover" />}<div className="grow"><Field label={r.coverUrl ? 'Replace the cover picture' : 'Cover picture'} hint={file} type="file" accept="image/jpeg,image/png" onChange={(e) => setCover(e.target.files?.[0])} /></div></div>
      <Button type="submit" busy={save.isPending}>Save</Button>
    </form>
  );
}

function TaxForm({ onClose }: { onClose: () => void }) {
  const queries = useQueryClient();
  const [f, setF] = useState<{ legalName: string; gstin: string; stateCode: string; scheme: Schemas['TaxRegistration']['scheme'] }>({ legalName: '', gstin: '', stateCode: '', scheme: 'REGULAR' });
  const set = (change: Partial<typeof f>) => setF((old) => ({ ...old, ...change }));
  const save = useMutation({
    mutationFn: () => unwrap(api.POST('/tax-registrations', { body: { ...f, gstin: f.scheme === 'UNREGISTERED' ? undefined : f.gstin.trim().toUpperCase() } })),
    onSuccess: async () => { await queries.invalidateQueries({ queryKey: ['tax-registrations'] }); onClose(); },
  });
  return (
    <Dialog title="Add a GST registration" onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Choice label="How is it registered?" value={f.scheme} onChange={(e) => set({ scheme: e.target.value as typeof f.scheme })}><option value="REGULAR">Regular GST</option><option value="COMPOSITION">Composition scheme</option><option value="UNREGISTERED">Not registered</option></Choice>
        <Field label="Legal name" hint="As on your registration or PAN card" required maxLength={200} value={f.legalName} onChange={(e) => set({ legalName: e.target.value })} />
        <Choice label="State" required value={f.stateCode} onChange={(e) => set({ stateCode: e.target.value })}><option value="">Choose a state</option>{states.map(([v, n]) => <option key={v} value={v}>{n}</option>)}</Choice>
        {f.scheme !== 'UNREGISTERED' && <Field label="GSTIN" required maxLength={15} value={f.gstin} onChange={(e) => set({ gstin: e.target.value })} />}
        <div className="flex gap-3"><Button type="submit" busy={save.isPending}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}

export function AuditLog() {
  return (
    <>
      <PageTitle>Audit log</PageTitle>
      <PagedList<Schemas['AuditEntry']> queryKey={['audit']} empty="Nothing recorded yet." load={(cursor) => body(api.GET('/audit-log', { params: { query: { cursor } } }))}>
        {(a) => (
          <li key={a.id ?? `${a.at}${a.entityId}${a.action}`} className="grid gap-x-6 py-3 sm:grid-cols-[11rem_minmax(0,1fr)]">
            <time dateTime={a.at} className="text-ink-soft">{when(a.at)}</time>
            <p><strong>{a.action}</strong> by {a.actorName ?? { MEMBER: 'an employee', CUSTOMER: 'a guest', PLATFORM_ADMIN: 'the platform team', SYSTEM: 'the system' }[a.actorKind]}{a.reason && <span className="block text-ink-soft">{a.reason}</span>}</p>
          </li>
        )}
      </PagedList>
    </>
  );
}

const ticketWords = { OPEN: 'Open', WAITING: 'Waiting for you', RESOLVED: 'Resolved' };
export function Support() {
  const queries = useQueryClient();
  const [subject, setSubject] = useState('');
  const [text, setText] = useState('');
  const send = useMutation({ mutationFn: () => unwrap(api.POST('/support-tickets', { body: { subject, body: text } })), onSuccess: async () => { setSubject(''); setText(''); await queries.invalidateQueries({ queryKey: ['tickets'] }); } });
  return (
    <div className="max-w-2xl">
      <PageTitle>Support</PageTitle>
      <form className="mb-10 space-y-4" onSubmit={(e) => { e.preventDefault(); send.mutate(); }}>
        {send.isError && <Notice tone="error">{send.error.message}</Notice>}
        {send.isSuccess && <Notice tone="success">Sent. You can follow it below.</Notice>}
        <Field label="Subject" required maxLength={150} value={subject} onChange={(e) => setSubject(e.target.value)} />
        <label className="block font-semibold">What happened?<textarea required maxLength={4000} rows={5} value={text} onChange={(e) => setText(e.target.value)} className="mt-1 block w-full rounded-control border border-line bg-surface p-3 font-normal" /></label>
        <Button type="submit" busy={send.isPending}>Send</Button>
      </form>
      <PagedList<Schemas['Ticket']> queryKey={['tickets']} empty="You have not asked anything yet." load={(cursor) => body(api.GET('/support-tickets', { params: { query: { cursor } } }))}>
        {(t) => <li key={t.id} className="py-3"><strong>{t.subject}</strong><span className="block text-ink-soft">{ticketWords[t.status!]}, {when(t.createdAt!)}</span></li>}
      </PagedList>
    </div>
  );
}
