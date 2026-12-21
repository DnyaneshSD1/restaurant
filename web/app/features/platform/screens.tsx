import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Field, Notice } from '~/components/ui';
import { RegistrationForm } from '~/features/registration/registration-form';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney } from '~/lib/format';
import { ReasonDialog } from '~/components/reason-dialog';
import { when } from '~/lib/format';
import { PagedList } from '~/components/paged';

const Title = ({ children }: { children: string }) => <h1 className="mb-6 text-3xl font-bold">{children}</h1>;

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

type Action = { to: 'ACTIVE' | 'SUSPENDED'; r: Schemas['Restaurant'] };
const statusWords = { PENDING: 'Waiting for approval', ACTIVE: 'Active', SUSPENDED: 'Suspended', CLOSED: 'Closed', REJECTED: 'Rejected' };

export function Restaurants() {
  const queries = useQueryClient();
  const [action, setAction] = useState<Action | null>(null);
  return (
    <>
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <h1 className="text-3xl font-bold">Restaurants</h1>
        <Link to="/super-admin/restaurants/new" className="flex min-h-12 items-center rounded-control bg-accent px-5 font-semibold text-on-accent">Add a restaurant</Link>
      </div>
      <PagedList<Schemas['Restaurant']> queryKey={['admin', 'restaurants']} empty="No restaurants yet."
        load={(cursor) => body(api.GET('/admin/restaurants', { params: { query: { cursor } } }))}>
        {(r) => (
          <li key={r.id} className="flex flex-wrap items-center justify-between gap-4 py-4">
            <div><h2 className="text-lg font-bold"><Link to={`/super-admin/restaurants/${r.id}`} className="underline">{r.name}</Link></h2><p className="text-ink-soft">{statusWords[r.status]}, {r.slug}</p></div>
            <div className="flex gap-3">
              {r.status === 'ACTIVE' && <Button look="danger" onClick={() => setAction({ to: 'SUSPENDED', r })} aria-label={`Suspend ${r.name}`}>Suspend</Button>}
              {r.status === 'SUSPENDED' && <Button onClick={() => setAction({ to: 'ACTIVE', r })} aria-label={`Reactivate ${r.name}`}>Reactivate</Button>}
            </div>
          </li>
        )}
      </PagedList>
      {action && <ReasonDialog title={`${action.to === 'ACTIVE' ? 'Reactivate' : 'Suspend'} ${action.r.name}?`} danger={action.to === 'SUSPENDED'}
        text={action.to === 'ACTIVE' ? 'Staff can sign in and orders resume.' : 'Staff are signed out and ordering stops at once.'} label={action.to === 'ACTIVE' ? 'Reactivate' : 'Suspend'}
        act={(reason) => unwrap(api.POST('/admin/restaurants/{id}/status', { params: { path: { id: action.r.id } }, body: { status: action.to, reason } }))}
        onClose={() => setAction(null)} onDone={() => { setAction(null); void queries.invalidateQueries({ queryKey: ['admin'] }); }} />}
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

const plans = { BASIC: 'Basic', PRO: 'Pro', ELITE: 'Elite', ELITE_PLUS: 'Elite Plus' };
export function RestaurantDetail({ id }: { id: string }) {
  const queries = useQueryClient();
  const key = ['admin', 'entitlements', id];
  const q = useQuery({ queryKey: key, queryFn: () => unwrap(api.GET('/admin/restaurants/{id}/entitlements', { params: { path: { id } } })) });
  const [changing, setChanging] = useState<Schemas['Entitlement'] | null>(null);
  return (
    <div className="max-w-3xl">
      <Title>Features</Title>
      <QueryView query={q}>{(e) => (
        <>
          <p className="mb-4 text-ink-soft">{plans[e.plan]} plan. A change here applies to this restaurant only, whatever its plan says.</p>
          <ul className="divide-y divide-line border-y border-line">
            {e.features.map((f) => (
              <li key={f.feature} className="flex min-h-16 flex-wrap items-center justify-between gap-3 py-2">
                <span><strong>{f.feature}</strong><span className="block text-ink-soft">{f.included ? 'On' : 'Off'}{f.monthlyLimit !== undefined && `, ${f.usedThisMonth ?? 0} of ${f.monthlyLimit} used this month`}</span></span>
                <Button look="secondary" aria-label={`Turn ${f.included ? 'off' : 'on'} ${f.feature}`} onClick={() => setChanging(f)}>{f.included ? 'Turn off' : 'Turn on'}</Button>
              </li>
            ))}
          </ul>
        </>
      )}</QueryView>
      {changing && <ReasonDialog title={`Turn ${changing.included ? 'off' : 'on'} ${changing.feature}?`} text="This works at once and stays until you change it back." label={changing.included ? 'Turn off' : 'Turn on'} danger={changing.included}
        act={(reason) => unwrap(api.PUT('/admin/restaurants/{id}/entitlements', { params: { path: { id } }, body: { feature: changing.feature, granted: !changing.included, reason } }))}
        onClose={() => setChanging(null)} onDone={() => { setChanging(null); void queries.invalidateQueries({ queryKey: key }); }} />}
    </div>
  );
}

const ticketWords = { OPEN: 'Open', WAITING: 'Waiting for the restaurant', RESOLVED: 'Resolved' };
export function SupportQueue() {
  const queries = useQueryClient();
  const move = useMutation({
    mutationFn: ({ id, status }: { id: string; status: Schemas['TicketStatus']['status'] }) => unwrap(api.POST('/admin/support-tickets/{id}/status', { params: { path: { id } }, body: { status } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['admin', 'tickets'] }),
  });
  return (
    <>
      <Title>Support</Title>
      {move.isError && <Notice tone="error">{move.error.message}</Notice>}
      <PagedList<Schemas['Ticket']> queryKey={['admin', 'tickets']} empty="No tickets yet." load={(cursor) => body(api.GET('/admin/support-tickets', { params: { query: { cursor } } }))}>
        {(t) => (
          <li key={t.id} className="space-y-2 py-4">
            <h2 className="text-lg font-bold">{t.subject}</h2>
            <p className="text-ink-soft">{t.restaurantName}, {when(t.createdAt!)}, {ticketWords[t.status!]}</p>
            <p className="max-w-prose whitespace-pre-line break-words">{t.body}</p>
            <div className="flex flex-wrap gap-3">
              {(['OPEN', 'WAITING', 'RESOLVED'] as const).filter((s) => s !== t.status).map((status) => (
                <Button key={status} look="secondary" busy={move.isPending && move.variables.id === t.id} aria-label={`Mark ${t.subject} as ${ticketWords[status].toLowerCase()}`} onClick={() => move.mutate({ id: t.id!, status })}>{ticketWords[status]}</Button>
              ))}
            </div>
          </li>
        )}
      </PagedList>
    </>
  );
}
