import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Check, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime, toPaise, toRupees } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { PlanGate } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { statusWords, useBranches, type Status } from '../restaurant/shared';

type Delivery = Schemas['Delivery'];
type Zone = Schemas['DeliveryZone'];
type Partner = Schemas['DeliveryPartner'];
const moveWords: Partial<Record<string, string>> = { OUT_FOR_DELIVERY: 'Picked up', DELIVERED: 'Delivered' };

/** A link that opens the address in the phone's map app. */
export const mapLink = (a: Schemas['DeliveryAddress']) => `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent([a.line1, a.line2, a.city, a.pinCode].filter(Boolean).join(', '))}`;

/** Dispatch for managers, and the rider's own list for delivery staff. */
export function Deliveries() {
  const can = useCan();
  return (
    <PlanGate feature="delivery.own" what="Own delivery">
      {can('delivery.manage') ? <Dispatch /> : can('delivery.perform') ? <MyDeliveries /> : <Notice>Delivery screens are for dispatch and delivery staff.</Notice>}
    </PlanGate>
  );
}

function Dispatch() {
  const [tab, setTab] = useState<'Open' | 'Zones' | 'Partners' | 'Borzo'>('Open');
  return (
    <>
      <PageTitle>Deliveries</PageTitle>
      <div role="tablist" aria-label="Deliveries" className="mb-6 flex gap-1">
        {(['Open', 'Zones', 'Partners', 'Borzo'] as const).map((t) => <button key={t} type="button" role="tab" aria-selected={tab === t} onClick={() => setTab(t)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === t ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{t === 'Open' ? 'Open deliveries' : t}</button>)}
      </div>
      <div role="tabpanel" aria-label={tab}>{tab === 'Open' ? <Board /> : tab === 'Zones' ? <Zones /> : tab === 'Partners' ? <Partners /> : <BorzoAccount />}</div>
    </>
  );
}

const usePartners = () => useQuery({ queryKey: ['delivery-partners'], queryFn: () => unwrap(api.GET('/delivery-partners')) });

function Board() {
  const poll = usePollWhenOffline(10_000);
  const q = useQuery({ queryKey: ['orders', 'deliveries'], refetchInterval: poll, queryFn: () => unwrap(api.GET('/deliveries')) });
  return (
    <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No deliveries on the way. Take a delivery order under Orders, New order.</p> : (
      <ul className="grid items-start gap-4 xl:grid-cols-2">{list.map((d) => <li key={d.orderId}><DeliveryCard delivery={d} dispatch /></li>)}</ul>
    )}</QueryView>
  );
}

/** One delivery: where it goes, what it holds, the money to collect, and who carries it. */
export function DeliveryCard({ delivery: d, dispatch }: { delivery: Delivery; dispatch?: boolean }) {
  const queries = useQueryClient();
  const partners = usePartners();
  const [partnerId, setPartner] = useState(d.partnerId ?? '');
  const refresh = () => queries.invalidateQueries({ queryKey: ['orders'] });
  const assign = useMutation({ mutationFn: () => unwrap(api.PUT('/orders/{id}/delivery', { params: { path: { id: d.orderId } }, body: { partnerId } })), onSettled: refresh });
  const move = useMutation({ mutationFn: (to: string) => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id: d.orderId } }, body: { to: to as Status, version: d.version } })), onSettled: refresh });
  const a = d.address;
  const moves = d.allowedNext.filter((to) => moveWords[to]);
  return (
    <article aria-label={`Delivery ${d.number}, ${statusWords[d.status as Status] ?? d.status}`} className="overflow-hidden rounded-card border border-line bg-surface">
      <header className="flex flex-wrap items-baseline justify-between gap-x-3 border-b border-line px-4 py-3">
        <h2 className="text-xl font-bold">{d.number} · {d.zone}</h2><span className="font-semibold">{statusWords[d.status as Status] ?? d.status}</span>
      </header>
      <div className="space-y-3 p-4">
        <address className="not-italic">
          <strong>{d.customerName}</strong><br />{a.line1}{a.line2 && <>, {a.line2}</>}<br />{a.city} {a.pinCode}
          {d.landmark && <span className="block text-ink-soft">Landmark: {d.landmark}</span>}
        </address>
        <div className="flex flex-wrap gap-2">
          <a href={`tel:${d.phone}`} className="inline-flex min-h-12 items-center rounded-control border border-line px-4 font-semibold" aria-label={`Call ${d.customerName}`}>Call</a>
          <a href={mapLink(a)} target="_blank" rel="noreferrer" className="inline-flex min-h-12 items-center rounded-control border border-line px-4 font-semibold">Open in maps</a>
        </div>
        <p>{d.items.map((i) => `${i.quantity} × ${i.name}`).join(', ')}</p>
        {d.notes && <p className="font-semibold">Note: {d.notes}</p>}
        <p className="text-lg font-bold">{d.cashToCollect > 0 ? `Collect ${formatMoney(d.cashToCollect)}` : `Paid, ${formatMoney(d.total)}`}</p>
        {d.promisedAt && <p className="text-ink-soft">Promised by {formatTime(d.promisedAt)}{d.pickedUpAt && `, left at ${formatTime(d.pickedUpAt)}`}</p>}
        {(assign.isError || move.isError) && <Notice tone="error">{(assign.error ?? move.error)?.message}</Notice>}
        {dispatch && d.provider === 'BORZO' && <BorzoRider delivery={d} />}
        {dispatch && d.canBookRider && <BookBorzo delivery={d} />}
        {dispatch && !d.pickedUpAt && d.provider !== 'BORZO' && (
          <div className="flex flex-wrap items-end gap-2">
            <div className="min-w-48 grow"><Choice label="Delivered by" value={partnerId} onChange={(e) => setPartner(e.target.value)}>
              <option value="">Choose</option>{partners.data?.filter((p) => (p.active || p.id === d.partnerId) && p.provider !== 'Borzo').map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
            </Choice></div>
            <Button busy={assign.isPending} disabled={!partnerId || partnerId === d.partnerId} onClick={() => assign.mutate()} aria-label={`Assign delivery ${d.number}`}>Assign</Button>
          </div>
        )}
        {dispatch && d.pickedUpAt && d.provider !== 'BORZO' && <p>With {d.partnerName}</p>}
        {moves.length > 0 && (dispatch ? !!d.partnerId && d.provider !== 'BORZO' : true) && (
          <div className="flex flex-wrap gap-2">{moves.map((to) => <Button key={to} busy={move.isPending} onClick={() => move.mutate(to)} aria-label={`${moveWords[to]}: delivery ${d.number}`}>{moveWords[to]}</Button>)}</div>
        )}
      </div>
    </article>
  );
}

function MyDeliveries() {
  const poll = usePollWhenOffline(15_000);
  const q = useQuery({ queryKey: ['orders', 'deliveries', 'mine'], refetchInterval: poll, queryFn: () => unwrap(api.GET('/deliveries/mine')) });
  return (
    <>
      <PageTitle>My deliveries</PageTitle>
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">Nothing to deliver right now. New ones appear here, and the bell tells you.</p> : (
        <ul className="grid items-start gap-4 lg:grid-cols-2">{list.map((d) => <li key={d.orderId}><DeliveryCard delivery={d} /></li>)}</ul>
      )}</QueryView>
    </>
  );
}

function Zones() {
  const branches = useBranches();
  const q = useQuery({ queryKey: ['delivery-zones'], queryFn: () => unwrap(api.GET('/delivery-zones')) });
  const [editing, setEditing] = useState<Zone | 'new' | null>(null);
  const name = (id: string) => branches.data?.find((b) => b.id === id)?.name;
  return (
    <>
      <Button className="mb-4" onClick={() => setEditing('new')}>Add a zone</Button>
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No zones yet. A zone lists the PIN codes a branch delivers to, its fee and how long it takes.</p> : (
        <ul className="divide-y divide-line rounded-card border border-line bg-surface">
          {list.map((z) => (
            <li key={z.id} className="flex min-h-14 flex-wrap items-center justify-between gap-3 px-4 py-2">
              <span className={z.active === false ? 'text-ink-soft' : ''}><strong>{z.name}</strong>{(branches.data?.length ?? 0) > 1 && `, ${name(z.branchId)}`}{z.active === false && ', switched off'}
                <span className="block text-sm text-ink-soft">{formatMoney(z.fee)} fee{z.minimumOrder ? `, orders over ${formatMoney(z.minimumOrder)}` : ''}, about {z.etaMinutes} min · {z.pinCodes?.join(', ')}</span></span>
              <Button look="secondary" aria-label={`Change ${z.name}`} onClick={() => setEditing(z)}>Change</Button>
            </li>
          ))}
        </ul>
      )}</QueryView>
      {editing && <ZoneForm zone={editing === 'new' ? undefined : editing} branches={branches.data ?? []} onClose={() => setEditing(null)} />}
    </>
  );
}

function ZoneForm({ zone, branches, onClose }: { zone?: Zone; branches: Schemas['Branch'][]; onClose: () => void }) {
  const queries = useQueryClient();
  const [f, setF] = useState({ branchId: zone?.branchId ?? branches[0]?.id ?? '', name: zone?.name ?? '', pins: zone?.pinCodes?.join(', ') ?? '', fee: zone ? toRupees(zone.fee) : '', minimum: zone?.minimumOrder ? toRupees(zone.minimumOrder) : '', eta: String(zone?.etaMinutes ?? 30), active: zone?.active !== false });
  const pins = f.pins.split(/[\s,]+/).filter(Boolean);
  const pinsOk = pins.length > 0 && pins.every((p) => /^[1-9][0-9]{5}$/.test(p));
  const fee = toPaise(f.fee);
  const minimum = f.minimum.trim() ? toPaise(f.minimum) : 0;
  const eta = Number(f.eta);
  const bad = !f.name.trim() || !pinsOk || fee === null || minimum === null || !(eta >= 5 && eta <= 240);
  const save = useMutation({
    mutationFn: () => {
      const b = { branchId: f.branchId, name: f.name.trim(), pinCodes: pins, fee: fee!, minimumOrder: minimum!, etaMinutes: eta, active: f.active };
      return zone?.id ? unwrap(api.PUT('/delivery-zones/{id}', { params: { path: { id: zone.id } }, body: b })) : unwrap(api.POST('/delivery-zones', { body: b }));
    },
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['delivery-zones'] }); onClose(); },
  });
  return (
    <Dialog title={zone ? `Change ${zone.name}` : 'Add a delivery zone'} onClose={onClose}>
      {branches.length > 1 && <Choice label="Branch" value={f.branchId} onChange={(e) => setF({ ...f, branchId: e.target.value })}>{branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
      <Field label="Name" value={f.name} maxLength={60} onChange={(e) => setF({ ...f, name: e.target.value })} />
      <Field label="PIN codes" hint="Separate them with commas or spaces." value={f.pins} onChange={(e) => setF({ ...f, pins: e.target.value })} error={f.pins && !pinsOk ? 'Enter 6-digit PIN codes.' : undefined} />
      <div className="grid grid-cols-3 gap-3">
        <Field label="Fee, ₹" inputMode="decimal" value={f.fee} onChange={(e) => setF({ ...f, fee: e.target.value })} />
        <Field label="Minimum order, ₹" inputMode="decimal" value={f.minimum} onChange={(e) => setF({ ...f, minimum: e.target.value })} />
        <Field label="Minutes" inputMode="numeric" value={f.eta} onChange={(e) => setF({ ...f, eta: e.target.value.replace(/\D/g, '') })} error={f.eta && !(eta >= 5 && eta <= 240) ? '5 to 240' : undefined} />
      </div>
      <Check label="Taking deliveries" checked={f.active} onChange={(e) => setF({ ...f, active: e.target.checked })} />
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={bad} onClick={() => save.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function Partners() {
  const q = usePartners();
  const [editing, setEditing] = useState<Partner | 'new' | null>(null);
  return (
    <>
      <Button className="mb-4" onClick={() => setEditing('new')}>Add a partner</Button>
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">Nobody yet. Add your delivery staff, or a delivery service you call.</p> : (
        <ul className="divide-y divide-line rounded-card border border-line bg-surface">
          {list.map((p) => (
            <li key={p.id} className="flex min-h-14 flex-wrap items-center justify-between gap-3 px-4 py-2">
              <span className={p.active ? '' : 'text-ink-soft'}><strong>{p.name}</strong>{!p.active && ', switched off'}<span className="block text-sm text-ink-soft">{p.membershipId ? `Employee${p.memberName ? `: ${p.memberName}` : ''}` : `Outside service: ${p.provider}`}{p.phone && ` · ${p.phone}`}</span></span>
              <Button look="secondary" aria-label={`Change ${p.name}`} onClick={() => setEditing(p)}>Change</Button>
            </li>
          ))}
        </ul>
      )}</QueryView>
      {editing && <PartnerForm partner={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </>
  );
}

function PartnerForm({ partner, onClose }: { partner?: Partner; onClose: () => void }) {
  const queries = useQueryClient();
  const members = useQuery({ queryKey: ['members'], queryFn: () => unwrap(api.GET('/members')) });
  const [own, setOwn] = useState(partner ? !!partner.membershipId : true);
  const [f, setF] = useState({ name: partner?.name ?? '', phone: partner?.phone?.replace(/^\+91/, '') ?? '', membershipId: partner?.membershipId ?? '', provider: partner?.provider ?? '', active: partner?.active ?? true });
  const phoneOk = !f.phone || /^[6-9]\d{9}$/.test(f.phone);
  const bad = !f.name.trim() || !phoneOk || (own ? !f.membershipId : !f.provider.trim());
  const save = useMutation({
    mutationFn: () => {
      const b = { name: f.name.trim(), phone: f.phone ? `+91${f.phone}` : undefined, active: f.active, membershipId: own ? f.membershipId : undefined, provider: own ? undefined : f.provider.trim() };
      return partner?.id ? unwrap(api.PUT('/delivery-partners/{id}', { params: { path: { id: partner.id } }, body: b })) : unwrap(api.POST('/delivery-partners', { body: b }));
    },
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['delivery-partners'] }); onClose(); },
  });
  return (
    <Dialog title={partner ? `Change ${partner.name}` : 'Add a delivery partner'} onClose={onClose}>
      <div role="group" aria-label="Who delivers" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
        {[true, false].map((v) => <button key={String(v)} type="button" aria-pressed={own === v} onClick={() => setOwn(v)} className={`min-h-12 font-semibold ${own === v ? 'bg-ink text-bg' : 'bg-surface'}`}>{v ? 'Our employee' : 'Outside service'}</button>)}
      </div>
      {own ? (
        <Choice label="Employee" hint="Their role must allow delivering orders." value={f.membershipId} onChange={(e) => {
          const m = members.data?.find((x) => x.id === e.target.value);
          setF({ ...f, membershipId: e.target.value, name: f.name || m?.fullName || '', phone: f.phone || m?.phone?.replace(/^\+91/, '') || '' });
        }}>
          <option value="">Choose</option>{members.data?.filter((m) => m.status === 'ACTIVE').map((m) => <option key={m.id} value={m.id}>{m.fullName ?? m.phone ?? m.email} ({m.roleName})</option>)}
        </Choice>
      ) : <Field label="Service" hint="For example Porter or Dunzo. Its deliveries are moved by hand here." value={f.provider} maxLength={60} onChange={(e) => setF({ ...f, provider: e.target.value })} />}
      <Field label="Name on the dispatch list" value={f.name} maxLength={80} onChange={(e) => setF({ ...f, name: e.target.value })} />
      <Field label="Mobile number" inputMode="numeric" value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value.replace(/\D/g, '').slice(0, 10) })} error={phoneOk ? undefined : 'Enter a 10-digit Indian mobile number.'} />
      <Check label="Taking deliveries" checked={f.active} onChange={(e) => setF({ ...f, active: e.target.checked })} />
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={bad} onClick={() => save.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

const borzoWords: Record<string, string> = { new: 'Borzo is checking the booking', available: 'Looking for a rider', active: 'Rider on the way', delayed: 'Delayed by Borzo', completed: 'Delivered', canceled: 'Cancelled', reactivated: 'Looking for a rider again' };

/** A rider booked from Borzo: what Borzo says, who is coming, and the tracking page. Borzo moves the order itself. */
function BorzoRider({ delivery: d }: { delivery: Delivery }) {
  const queries = useQueryClient();
  const cancel = useMutation({ mutationFn: () => unwrap(api.DELETE('/deliveries/{orderId}/borzo', { params: { path: { orderId: d.orderId } } })), onSettled: () => queries.invalidateQueries({ queryKey: ['orders'] }) });
  return (
    <section aria-label="Borzo rider" className="space-y-2 rounded-control border border-line p-3">
      <p><strong>Borzo:</strong> {borzoWords[d.providerStatus ?? ''] ?? d.providerStatus ?? 'Booked'}{d.providerFee != null && <span className="text-ink-soft">, {formatMoney(d.providerFee)}</span>}</p>
      {d.courierName && <p>{d.courierName}{d.courierPhone && <> · <a href={`tel:${d.courierPhone}`} className="font-semibold underline" aria-label={`Call the rider, ${d.courierName}`}>Call</a></>}</p>}
      <div className="flex flex-wrap gap-2">
        {d.trackingUrl && <a href={d.trackingUrl} target="_blank" rel="noreferrer" className="inline-flex min-h-12 items-center rounded-control border border-line px-4 font-semibold">Track on Borzo</a>}
        {!d.pickedUpAt && <Button look="secondary" busy={cancel.isPending} onClick={() => cancel.mutate()} aria-label={`Cancel the Borzo rider for ${d.number}`}>Cancel rider</Button>}
      </div>
      {cancel.isError && <Notice tone="error">{cancel.error.message}</Notice>}
    </section>
  );
}

/** Asks Borzo's price first, then books on one confirmed click. One key per booking, so a repeat cannot book twice. */
function BookBorzo({ delivery: d }: { delivery: Delivery }) {
  const queries = useQueryClient();
  const [open, setOpen] = useState(false);
  const [key] = useState(() => crypto.randomUUID());
  const quote = useQuery({ queryKey: ['borzo-quote', d.orderId], enabled: open, retry: false, gcTime: 0,
    queryFn: () => unwrap(api.POST('/deliveries/{orderId}/borzo/quote', { params: { path: { orderId: d.orderId } } })) });
  const book = useMutation({
    mutationFn: () => unwrap(api.POST('/deliveries/{orderId}/borzo', { params: { path: { orderId: d.orderId }, header: { 'Idempotency-Key': key } } })),
    onSuccess: () => { setOpen(false); void queries.invalidateQueries({ queryKey: ['orders'] }); },
  });
  return (
    <>
      <Button look="secondary" onClick={() => setOpen(true)} aria-label={`Book a Borzo rider for ${d.number}`}>Book a Borzo rider</Button>
      {open && (
        <Dialog title={`Borzo rider for ${d.number}`} onClose={() => setOpen(false)}>
          {quote.isPending ? <p>Asking Borzo for its price…</p> : quote.isError ? <Notice tone="error">{quote.error.message}</Notice> : (
            <p className="text-lg">Borzo charges <strong>{formatMoney(quote.data.fee)}</strong> for a motorbike rider now, billed to your Borzo account.</p>
          )}
          <p className="text-sm text-ink-soft">The rider calls you at pickup. Borzo marks the order picked up and delivered.</p>
          {book.isError && <Notice tone="error">{book.error.message}</Notice>}
          <div className="flex gap-3">
            <Button busy={book.isPending} disabled={!quote.data} onClick={() => book.mutate()}>{quote.data ? `Book for ${formatMoney(quote.data.fee)}` : 'Book'}</Button>
            <Button look="secondary" onClick={() => setOpen(false)}>Not now</Button>
          </div>
        </Dialog>
      )}
    </>
  );
}

/** The restaurant's own Borzo account. Its token and callback key are kept sealed and never shown again. */
function BorzoAccount() {
  const queries = useQueryClient();
  const q = useQuery({ queryKey: ['logistics-accounts'], queryFn: () => unwrap(api.GET('/logistics/accounts')) });
  const [f, setF] = useState({ token: '', secret: '', mode: 'test' as 'test' | 'live' });
  const [changing, setChanging] = useState(false);
  const done = () => { setF({ token: '', secret: '', mode: f.mode }); setChanging(false); void queries.invalidateQueries({ queryKey: ['logistics-accounts'] }); void queries.invalidateQueries({ queryKey: ['orders'] }); };
  const save = useMutation({ mutationFn: () => unwrap(api.PUT('/logistics/accounts/borzo', { body: { token: f.token.trim(), callbackSecret: f.secret.trim(), mode: f.mode } })), onSuccess: done });
  const drop = useMutation({ mutationFn: () => body(api.DELETE('/logistics/accounts/borzo')), onSuccess: done });
  return (
    <QueryView query={q}>{(list) => {
      const a = list.find((x) => x.provider === 'BORZO' && x.status === 'ACTIVE');
      return (
        <div className="max-w-2xl space-y-5">
          <p>Borzo sends a motorbike rider for an order, billed to the restaurant's own Borzo account. Book one from an open delivery once it is paid.</p>
          {a && !changing ? (
            <section aria-label="Borzo account" className="space-y-3 rounded-card border border-line bg-surface p-4">
              <p><strong>Connected</strong>, {a.mode === 'live' ? 'live' : 'test'} account.</p>
              <div>
                <p className="font-semibold">Callback address</p>
                <p className="text-sm text-ink-soft">In Borzo's personal cabinet, under Integration, paste this as the callback URL and switch delivery callbacks on.</p>
                <code className="mt-1 block break-all rounded-control bg-bg p-2">{a.callbackUrl}</code>
              </div>
              {drop.isError && <Notice tone="error">{drop.error.message}</Notice>}
              <div className="flex flex-wrap gap-3"><Button look="secondary" onClick={() => setChanging(true)}>Change keys</Button><Button look="secondary" busy={drop.isPending} onClick={() => drop.mutate()}>Disconnect</Button></div>
            </section>
          ) : (
            <section aria-label="Connect Borzo" className="space-y-4 rounded-card border border-line bg-surface p-4">
              <p className="text-sm text-ink-soft">From Borzo's personal cabinet, under Integration: the API token and the callback secret key.</p>
              <Field label="API token" type="password" autoComplete="off" value={f.token} onChange={(e) => setF({ ...f, token: e.target.value })} />
              <Field label="Callback secret key" type="password" autoComplete="off" value={f.secret} onChange={(e) => setF({ ...f, secret: e.target.value })} />
              <Choice label="Account" value={f.mode} onChange={(e) => setF({ ...f, mode: e.target.value as 'test' | 'live' })}><option value="test">Test (Borzo's test environment)</option><option value="live">Live</option></Choice>
              {save.isError && <Notice tone="error">{save.error.message}</Notice>}
              <div className="flex gap-3">
                <Button busy={save.isPending} disabled={f.token.trim().length < 8 || f.secret.trim().length < 8} onClick={() => save.mutate()}>Connect Borzo</Button>
                {changing && <Button look="secondary" onClick={() => setChanging(false)}>Cancel</Button>}
              </div>
            </section>
          )}
        </div>
      );
    }}</QueryView>
  );
}
