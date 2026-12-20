import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Dialog, Field, Notice } from '~/components/ui';
import { RegistrationForm } from '~/features/registration/registration-form';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney } from '~/lib/format';
import { PagedList } from './paged';

const when = (iso: string) => new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' }).format(new Date(iso));
const Title = ({ children }: { children: string }) => <h1 className="mb-6 text-3xl font-bold">{children}</h1>;

/** Every risky action asks for a reason, which goes to the audit log. */
function ReasonDialog({ title, text, label, danger, min = 3, act, onClose, onDone }: { title: string; text: string; label: string; danger?: boolean; min?: number; act: (reason: string) => Promise<unknown>; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState('');
  const go = useMutation({ mutationFn: () => act(reason.trim()), onSuccess: onDone });
  return (
    <Dialog title={title} onClose={onClose}>
      <p>{text}</p>
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <Field label="Reason" hint={`At least ${min} characters. Kept in the audit log.`} value={reason} onChange={(e) => setReason(e.target.value)} />
      <div className="flex gap-3">
        <Button look={danger ? 'danger' : 'primary'} busy={go.isPending} disabled={reason.trim().length < min} onClick={() => go.mutate()}>{label}</Button>
        <Button look="secondary" onClick={onClose}>Cancel</Button>
      </div>
    </Dialog>
  );
}

export function Overview() {
  const q = useQuery({ queryKey: ['admin', 'overview'], queryFn: () => unwrap(api.GET('/admin/overview')) });
  return (
    <>
      <Title>Platform overview</Title>
      <QueryView query={q}>{(o) => (
        <>
          {o.pendingApprovals > 0 && <div className="mb-6"><Notice><Link to="/super-admin/registrations" className="underline">{o.pendingApprovals} {o.pendingApprovals === 1 ? 'registration is' : 'registrations are'} waiting for a decision</Link></Notice></div>}
          <dl className="grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-2 xl:grid-cols-4">
            {[['Active restaurants', o.activeRestaurants], ['Active branches', o.activeBranches], ['Monthly recurring revenue', formatMoney(o.monthlyRecurring)], ['In grace period', o.inGrace]].map(([k, v]) => (
              <div key={k} className="flex flex-col-reverse bg-surface p-5"><dt className="text-ink-soft">{k}</dt><dd className="text-3xl font-bold">{v}</dd></div>
            ))}
          </dl>
        </>
      )}</QueryView>
    </>
  );
}

export function Registrations() {
  const queries = useQueryClient();
  const [rejecting, setRejecting] = useState<Schemas['OnboardingCase'] | null>(null);
  const refresh = () => queries.invalidateQueries({ queryKey: ['admin'] });
  const decide = (id: string, decision: Schemas['Decision']) => unwrap(api.POST('/admin/registrations/{id}/decision', { params: { path: { id } }, body: decision }));
  const approve = useMutation({ mutationFn: (id: string) => decide(id, { approve: true }), onSuccess: refresh });
  return (
    <>
      <Title>Registrations</Title>
      {approve.isError && <div className="mb-4"><Notice tone="error">{approve.error.message}</Notice></div>}
      <PagedList<Schemas['OnboardingCase']> queryKey={['admin', 'registrations']} empty="Nothing is waiting for a decision."
        load={(cursor) => body(api.GET('/admin/registrations', { params: { query: { cursor, status: 'SUBMITTED' } } }))}>
        {(r) => (
          <li key={r.id} className="flex flex-wrap items-center justify-between gap-4 py-4">
            <div>
              <h2 className="text-lg font-bold">{r.restaurantName}</h2>
              <p className="text-ink-soft">{[r.ownerName, r.ownerEmail, r.city, r.plan?.replace('_', ' ').toLowerCase()].filter(Boolean).join(', ')}</p>
            </div>
            <div className="flex gap-3">
              <Button busy={approve.isPending && approve.variables === r.id} onClick={() => approve.mutate(r.id)} aria-label={`Approve ${r.restaurantName}`}>Approve</Button>
              <Button look="secondary" onClick={() => setRejecting(r)} aria-label={`Reject ${r.restaurantName}`}>Reject</Button>
            </div>
          </li>
        )}
      </PagedList>
      {rejecting && <ReasonDialog title={`Reject ${rejecting.restaurantName}?`} text="The owner receives this reason by email." label="Reject" danger
        act={(reason) => decide(rejecting.id, { approve: false, reason })} onClose={() => setRejecting(null)} onDone={() => { setRejecting(null); void refresh(); }} />}
    </>
  );
}

type Action = { kind: 'status'; to: 'ACTIVE' | 'SUSPENDED'; r: Schemas['Restaurant'] } | { kind: 'open'; r: Schemas['Restaurant'] };
const statusWords = { PENDING: 'Waiting for approval', ACTIVE: 'Active', SUSPENDED: 'Suspended', CLOSED: 'Closed', REJECTED: 'Rejected' };

export function Restaurants() {
  const queries = useQueryClient();
  const [action, setAction] = useState<Action | null>(null);
  const [opened, setOpened] = useState('');
  return (
    <>
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <h1 className="text-3xl font-bold">Restaurants</h1>
        <Link to="/super-admin/restaurants/new" className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">Add a restaurant</Link>
      </div>
      {opened && <div className="mb-4"><Notice tone="success">{opened}</Notice></div>}
      <PagedList<Schemas['Restaurant']> queryKey={['admin', 'restaurants']} empty="No restaurants yet."
        load={(cursor) => body(api.GET('/admin/restaurants', { params: { query: { cursor } } }))}>
        {(r) => (
          <li key={r.id} className="flex flex-wrap items-center justify-between gap-4 py-4">
            <div><h2 className="text-lg font-bold">{r.name}</h2><p className="text-ink-soft">{statusWords[r.status]}, {r.slug}</p></div>
            <div className="flex gap-3">
              {r.status === 'ACTIVE' && <Button look="secondary" onClick={() => setAction({ kind: 'open', r })} aria-label={`Open data for ${r.name}`}>Open data</Button>}
              {r.status === 'ACTIVE' && <Button look="danger" onClick={() => setAction({ kind: 'status', to: 'SUSPENDED', r })} aria-label={`Suspend ${r.name}`}>Suspend</Button>}
              {r.status === 'SUSPENDED' && <Button onClick={() => setAction({ kind: 'status', to: 'ACTIVE', r })} aria-label={`Reactivate ${r.name}`}>Reactivate</Button>}
            </div>
          </li>
        )}
      </PagedList>
      {action?.kind === 'status' && <ReasonDialog key="s" title={`${action.to === 'ACTIVE' ? 'Reactivate' : 'Suspend'} ${action.r.name}?`} danger={action.to === 'SUSPENDED'}
        text={action.to === 'ACTIVE' ? 'Staff can sign in and orders resume.' : 'Staff are signed out and ordering stops at once.'} label={action.to === 'ACTIVE' ? 'Reactivate' : 'Suspend'}
        act={(reason) => unwrap(api.POST('/admin/restaurants/{id}/status', { params: { path: { id: action.r.id } }, body: { status: action.to, reason } }))}
        onClose={() => setAction(null)} onDone={() => { setAction(null); void queries.invalidateQueries({ queryKey: ['admin'] }); }} />}
      {action?.kind === 'open' && <ReasonDialog key="o" title={`Open data for ${action.r.name}?`} text="Access lasts a short time. The restaurant can see who opened it, and why." label="Open" min={10}
        act={async (reason) => setOpened(`${action.r.name} is open to you until ${when((await unwrap(api.POST('/admin/access-grants', { body: { tenantId: action.r.id, reason } }))).expiresAt)}.`)}
        onClose={() => setAction(null)} onDone={() => setAction(null)} />}
    </>
  );
}

export function NewRestaurant() {
  const navigate = useNavigate();
  const queries = useQueryClient();
  return (
    <div className="max-w-3xl">
      <Title>Add a restaurant</Title>
      <RegistrationForm label="Create and invite the owner" onSubmit={async (r) => {
        await unwrap(api.POST('/admin/restaurants', { body: r }));
        await queries.invalidateQueries({ queryKey: ['admin'] });
        void navigate('/super-admin/restaurants');
      }} />
    </div>
  );
}

export function AuditLog() {
  return (
    <>
      <Title>Audit log</Title>
      <PagedList<Schemas['AuditEntry']> queryKey={['admin', 'audit']} empty="Nothing recorded yet." load={(cursor) => body(api.GET('/admin/audit-log', { params: { query: { cursor } } }))}>
        {(a) => (
          <li key={a.id ?? `${a.at}${a.entityId}${a.action}`} className="grid gap-x-6 py-3 sm:grid-cols-[11rem_minmax(0,1fr)]">
            <time dateTime={a.at} className="text-ink-soft">{when(a.at)}</time>
            <p><strong>{a.action}</strong> by {a.actorName ?? a.actorKind.toLowerCase().replace('_', ' ')}{a.restaurantName && `, ${a.restaurantName}`}{a.reason && <span className="block text-ink-soft">{a.reason}</span>}</p>
          </li>
        )}
      </PagedList>
    </>
  );
}

export function Settings() {
  const flags = useQuery({ queryKey: ['admin', 'flags'], queryFn: () => unwrap(api.GET('/admin/feature-flags')) });
  const settings = useQuery({ queryKey: ['admin', 'settings'], queryFn: () => unwrap(api.GET('/admin/settings')) });
  const queries = useQueryClient();
  const setFlag = useMutation({
    mutationFn: (f: Schemas['FeatureFlag']) => unwrap(api.PUT('/admin/feature-flags/{key}', { params: { path: { key: f.key } }, body: f })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['admin', 'flags'] }),
  });
  return (
    <div className="max-w-2xl">
      <Title>Settings</Title>
      <QueryView query={settings}>{(list) => <ul className="divide-y divide-line border-y border-line">{list.map((s) => <SettingRow key={s.key} setting={s} />)}</ul>}</QueryView>
      <h2 className="mb-4 mt-10 text-xl font-bold">Feature flags</h2>
      {setFlag.isError && <Notice tone="error">{setFlag.error.message}</Notice>}
      <QueryView query={flags}>{(list) => list.length === 0 ? <p className="text-ink-soft">No flags yet.</p> : (
        <ul>{list.map((f) => (
          <li key={f.key}><label className="flex min-h-12 items-center gap-3"><input type="checkbox" className="size-6 accent-accent" checked={f.enabled} disabled={setFlag.isPending} onChange={(e) => setFlag.mutate({ ...f, enabled: e.target.checked })} />{f.key}</label></li>
        ))}</ul>
      )}</QueryView>
    </div>
  );
}

function SettingRow({ setting }: { setting: Schemas['Setting'] }) {
  const queries = useQueryClient();
  const isSwitch = typeof setting.value === 'boolean';
  const [value, setValue] = useState(String(setting.value));
  const save = useMutation({
    mutationFn: (next: unknown) => unwrap(api.PUT('/admin/settings/{key}', { params: { path: { key: setting.key } }, body: { key: setting.key, value: next } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['admin', 'settings'] }),
  });
  const label = setting.description ?? setting.key;
  return (
    <li className="py-4">
      {isSwitch ? (
        <label className="flex min-h-12 items-center gap-3"><input type="checkbox" className="size-6 accent-accent" checked={setting.value === true} disabled={save.isPending} onChange={(e) => save.mutate(e.target.checked)} />{label}</label>
      ) : (
        <form className="flex items-end gap-3" onSubmit={(e) => { e.preventDefault(); save.mutate(Number(value)); }}>
          <div className="grow"><Field label={label} type="number" min={0} required value={value} onChange={(e) => setValue(e.target.value)} /></div>
          <Button type="submit" look="secondary" busy={save.isPending} disabled={value === '' || value === String(setting.value)}>Save</Button>
        </form>
      )}
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
    </li>
  );
}
