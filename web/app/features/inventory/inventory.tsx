import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { ReasonDialog } from '~/components/reason-dialog';
import { Button, Check, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, when } from '~/lib/format';
import { PlanGate, useFeature } from '~/lib/plan';
import { useCan } from '~/lib/session';
import { amount, baseWords, movementWords, toQuantity, unitsFor } from '~/lib/stock';
import { useBranches } from '../restaurant/shared';

type Stock = Schemas['Stock'];
type Ingredient = Schemas['Ingredient'];
const tabs = ['Stock', 'Ingredients', 'Recipes', 'Transfers', 'History', 'Report'] as const;
type Tab = (typeof tabs)[number];

/** Stock at a branch, the ingredients it is counted in, recipes, transfers, history and the period report. */
export function Inventory() {
  const branches = useBranches();
  const [chosen, setChosen] = useState('');
  const [tab, setTab] = useState<Tab>('Stock');
  const branchId = chosen || branches.data?.[0]?.id || '';
  return (
    <>
      <PageTitle>Inventory</PageTitle>
      <PlanGate feature="inventory.stock" what="Stock and recipes">
        <div className="mb-6 flex flex-wrap items-end gap-4">
          {(branches.data?.length ?? 0) > 1 && <div className="w-64"><Choice label="Branch" value={branchId} onChange={(e) => setChosen(e.target.value)}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
          <div role="tablist" aria-label="Inventory" className="flex flex-wrap gap-1">
            {tabs.map((t) => <button key={t} type="button" role="tab" aria-selected={tab === t} onClick={() => setTab(t)} className={`min-h-12 rounded-control px-4 font-semibold ${tab === t ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{t}</button>)}
          </div>
        </div>
        <div role="tabpanel" aria-label={tab}>
          {branchId && tab === 'Stock' && <StockList branchId={branchId} />}
          {tab === 'Ingredients' && <Ingredients />}
          {tab === 'Recipes' && <Recipes />}
          {branchId && tab === 'Transfers' && <Transfers branchId={branchId} branches={branches.data ?? []} />}
          {branchId && tab === 'History' && <History branchId={branchId} />}
          {branchId && tab === 'Report' && <Report branchId={branchId} />}
        </div>
      </PlanGate>
    </>
  );
}

const useIngredients = () => useQuery({ queryKey: ['ingredients'], queryFn: () => unwrap(api.GET('/ingredients')) });

function StockList({ branchId }: { branchId: string }) {
  const can = useCan();
  const alertsIncluded = useFeature('inventory.alerts').included;
  const q = useQuery({ queryKey: ['stock', branchId], queryFn: () => unwrap(api.GET('/branches/{branchId}/stock', { params: { path: { branchId } } })) });
  const [changing, setChanging] = useState<{ stock: Stock; kind: 'ADJUST' | 'WASTE' | 'LEVEL' } | null>(null);
  return (
    <>
      {alertsIncluded && <Alerts branchId={branchId} />}
      <QueryView query={q}>{(rows) => rows.length === 0 ? <p className="text-ink-soft">No ingredients yet. Add them under Ingredients, then give your dishes recipes.</p> : (
        <>
          <p className="mb-3 font-semibold">Worth {formatMoney(rows.reduce((s, r) => s + r.value, 0))} at cost</p>
          <ul className="divide-y divide-line rounded-card border border-line bg-surface">
            {rows.map((s) => (
              <li key={s.ingredientId} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                <span>
                  <strong>{s.name}</strong>
                  {s.low && <span className="ml-2 rounded-control bg-danger px-2 text-sm font-semibold text-on-danger">Low</span>}
                  <span className="block text-sm text-ink-soft">{formatMoney(s.value)}{s.reorderLevel != null && ` · reorder at ${amount(s.reorderLevel, s.unit)}`}</span>
                </span>
                <span className="flex flex-wrap items-center gap-2">
                  <strong className={`mr-2 text-lg ${s.quantity < 0 ? 'text-danger' : ''}`}>{amount(s.quantity, s.unit)}</strong>
                  {can('inventory.adjust') && <>
                    <Button look="secondary" aria-label={`Correct the count of ${s.name}`} onClick={() => setChanging({ stock: s, kind: 'ADJUST' })}>Count</Button>
                    <Button look="secondary" aria-label={`Record waste of ${s.name}`} onClick={() => setChanging({ stock: s, kind: 'WASTE' })}>Waste</Button>
                    {alertsIncluded && <Button look="secondary" aria-label={`Reorder level for ${s.name}`} onClick={() => setChanging({ stock: s, kind: 'LEVEL' })}>Level</Button>}
                  </>}
                </span>
              </li>
            ))}
          </ul>
        </>
      )}</QueryView>
      {changing && changing.kind !== 'LEVEL' && <Adjust branchId={branchId} stock={changing.stock} kind={changing.kind} onClose={() => setChanging(null)} />}
      {changing?.kind === 'LEVEL' && <Level branchId={branchId} stock={changing.stock} onClose={() => setChanging(null)} />}
    </>
  );
}

function Alerts({ branchId }: { branchId: string }) {
  const q = useQuery({ queryKey: ['stock', 'alerts', branchId], queryFn: () => unwrap(api.GET('/inventory/alerts', { params: { query: { branchId } } })) });
  if (!q.data || (q.data.low.length === 0 && q.data.expiring.length === 0)) return null;
  return (
    <section aria-label="Needs attention" className="mb-6 rounded-card border-2 border-danger bg-surface p-4">
      <h2 className="mb-2 text-lg font-bold">Needs attention</h2>
      <ul className="space-y-1">
        {q.data.low.map((l) => <li key={l.ingredientId}><strong>{l.name}</strong> is low: {amount(l.quantity, l.unit)} left, reorder at {amount(l.reorderLevel, l.unit)}</li>)}
        {q.data.expiring.map((e) => <li key={e.batchId}><strong>{e.name}</strong>{e.batchCode && ` (batch ${e.batchCode})`} {new Date(e.expiresOn) < new Date(new Date().toDateString()) ? 'expired on' : 'expires on'} {new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium' }).format(new Date(e.expiresOn))}</li>)}
      </ul>
    </section>
  );
}

function Adjust({ branchId, stock, kind, onClose }: { branchId: string; stock: Stock; kind: 'ADJUST' | 'WASTE'; onClose: () => void }) {
  const queries = useQueryClient();
  const [unit, setUnit] = useState(unitsFor[stock.unit]![0]!.code);
  const [text, setText] = useState('');
  const [direction, setDirection] = useState<'more' | 'less'>('less');
  const [reason, setReason] = useState('');
  const [key] = useState(() => crypto.randomUUID());
  const n = toQuantity(text);
  const valid = n !== null && n > 0 && reason.trim().length > 0;
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/stock-movements', { params: { header: { 'Idempotency-Key': key } },
      body: { branchId, ingredientId: stock.ingredientId, kind, unit, reason: reason.trim(), quantity: kind === 'ADJUST' && direction === 'less' ? -n! : n! } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['stock'] }); onClose(); },
  });
  return (
    <Dialog title={kind === 'WASTE' ? `Waste of ${stock.name}` : `Correct the count of ${stock.name}`} onClose={onClose}>
      <p className="text-ink-soft">The books say {amount(stock.quantity, stock.unit)}.</p>
      {kind === 'ADJUST' && (
        <div role="group" aria-label="There is" className="grid grid-cols-2 overflow-hidden rounded-control border border-line">
          {(['less', 'more'] as const).map((d) => <button key={d} type="button" aria-pressed={direction === d} onClick={() => setDirection(d)} className={`min-h-12 font-semibold ${direction === d ? 'bg-ink text-bg' : 'bg-surface'}`}>{d === 'less' ? 'Less than that' : 'More than that'}</button>)}
        </div>
      )}
      <div className="grid grid-cols-[1fr_8rem] gap-3">
        <Field label={kind === 'WASTE' ? 'How much was thrown away' : 'By how much'} inputMode="decimal" value={text} onChange={(e) => setText(e.target.value)} error={text && (n === null || n <= 0) ? 'Enter an amount above zero.' : undefined} />
        <Choice label="Unit" value={unit} onChange={(e) => setUnit(e.target.value)}>{unitsFor[stock.unit]!.map((u) => <option key={u.code} value={u.code}>{u.label}</option>)}</Choice>
      </div>
      <Field label="Reason" hint="Kept in the audit log." value={reason} onChange={(e) => setReason(e.target.value)} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={!valid} onClick={() => go.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function Level({ branchId, stock, onClose }: { branchId: string; stock: Stock; onClose: () => void }) {
  const queries = useQueryClient();
  const [text, setText] = useState(stock.reorderLevel != null ? String(stock.reorderLevel) : '');
  const n = text.trim() === '' ? null : toQuantity(text);
  const go = useMutation({
    mutationFn: () => unwrap(api.PUT('/branches/{branchId}/stock/{ingredientId}', { params: { path: { branchId, ingredientId: stock.ingredientId } }, body: { reorderLevel: n } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['stock'] }); onClose(); },
  });
  return (
    <Dialog title={`Reorder level for ${stock.name}`} onClose={onClose}>
      <p className="text-ink-soft">When stock falls to this level, the people who look after stock here are told once. Leave it empty to switch the alert off.</p>
      <Field label={`Level in ${baseWords[stock.unit]}`} inputMode="decimal" value={text} onChange={(e) => setText(e.target.value)} error={text.trim() && (n === null || n < 0) ? 'Enter zero or more.' : undefined} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={text.trim() !== '' && (n === null || n < 0)} onClick={() => go.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function Ingredients() {
  const can = useCan();
  const q = useIngredients();
  const [editing, setEditing] = useState<Ingredient | 'new' | null>(null);
  return (
    <>
      {can('inventory.adjust') && <Button className="mb-4" onClick={() => setEditing('new')}>Add an ingredient</Button>}
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No ingredients yet.</p> : (
        <ul className="divide-y divide-line rounded-card border border-line bg-surface">
          {list.map((i) => (
            <li key={i.id} className="flex min-h-14 items-center justify-between gap-3 px-4">
              <span className={i.archived ? 'text-ink-soft' : ''}><strong>{i.name}</strong> <span className="text-sm">counted in {baseWords[i.baseUnit]}{i.archived && ', archived'}</span></span>
              {can('inventory.adjust') && <Button look="secondary" aria-label={`Change ${i.name}`} onClick={() => setEditing(i)}>Change</Button>}
            </li>
          ))}
        </ul>
      )}</QueryView>
      {editing && <IngredientForm ingredient={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </>
  );
}

function IngredientForm({ ingredient, onClose }: { ingredient?: Ingredient; onClose: () => void }) {
  const queries = useQueryClient();
  const [name, setName] = useState(ingredient?.name ?? '');
  const [baseUnit, setBase] = useState<Ingredient['baseUnit']>(ingredient?.baseUnit ?? 'g');
  const [archived, setArchived] = useState(!!ingredient?.archived);
  const save = useMutation({
    mutationFn: () => {
      const b = { name: name.trim(), baseUnit, archived };
      return ingredient?.id ? unwrap(api.PUT('/ingredients/{id}', { params: { path: { id: ingredient.id } }, body: b })) : unwrap(api.POST('/ingredients', { body: b }));
    },
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['ingredients'] }); void queries.invalidateQueries({ queryKey: ['stock'] }); onClose(); },
  });
  return (
    <Dialog title={ingredient ? `Change ${ingredient.name}` : 'Add an ingredient'} onClose={onClose}>
      <Field label="Name" value={name} onChange={(e) => setName(e.target.value)} maxLength={80} />
      <Choice label="Counted in" value={baseUnit} onChange={(e) => setBase(e.target.value as Ingredient['baseUnit'])} hint="Recipes and purchases may use kilograms, litres or dozens; stock is kept in this unit.">
        <option value="g">Grams (and kilograms)</option><option value="ml">Millilitres (and litres)</option><option value="pc">Pieces (and dozens)</option>
      </Choice>
      {ingredient && <Check label="Archived" hint="Hidden from new recipes and orders; its history stays." checked={archived} onChange={(e) => setArchived(e.target.checked)} />}
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={!name.trim()} onClick={() => save.mutate()}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

type DraftLine = { ingredientId: string; quantity: string; unit: string };

/** A dish's recipe, and one for any size that differs. Orders take these amounts when the kitchen accepts them. */
function Recipes() {
  const items = useQuery({ queryKey: ['menu', 'items', 'all'], queryFn: () => body(api.GET('/menu/items', { params: { query: { limit: 100 } } })) });
  const [dishId, setDish] = useState('');
  const dish = items.data?.data.find((i) => i.id === dishId);
  return (
    <>
      <div className="mb-6 max-w-md">
        <QueryView query={items}>{({ data }) => data.length === 0 ? <p className="text-ink-soft">Add dishes to the menu first.</p> : (
          <Choice label="Dish" value={dishId} onChange={(e) => setDish(e.target.value)}><option value="">Choose a dish</option>{data.map((i) => <option key={i.id} value={i.id}>{i.name}</option>)}</Choice>
        )}</QueryView>
      </div>
      {dish && <RecipeEditor key={dish.id} dish={dish} />}
    </>
  );
}

function RecipeEditor({ dish }: { dish: Schemas['MenuItem'] }) {
  const q = useQuery({ queryKey: ['recipe', dish.id], queryFn: () => unwrap(api.GET('/menu/items/{id}/recipe', { params: { path: { id: dish.id } } })) });
  const sizes = [{ id: '', name: dish.variants.length ? 'Every size without its own' : 'The dish' }, ...dish.variants.map((v) => ({ id: v.id ?? '', name: v.name }))];
  return (
    <QueryView query={q}>{(recipes) => (
      <div className="grid gap-6 xl:grid-cols-2">
        {sizes.map((s) => <RecipeForm key={s.id} dishId={dish.id} variantId={s.id || undefined} title={s.name} recipe={recipes.find((r) => (r.variantId ?? '') === s.id)} />)}
      </div>
    )}</QueryView>
  );
}

function RecipeForm({ dishId, variantId, title, recipe }: { dishId: string; variantId?: string; title: string; recipe?: Schemas['Recipe'] }) {
  const can = useCan();
  const queries = useQueryClient();
  const ingredients = useIngredients();
  const [lines, setLines] = useState<DraftLine[]>(recipe?.lines.map((l) => ({ ingredientId: l.ingredientId, quantity: String(l.quantity), unit: l.unit })) ?? []);
  const active = ingredients.data?.filter((i) => !i.archived) ?? [];
  const baseOf = (id: string) => ingredients.data?.find((i) => i.id === id)?.baseUnit ?? 'g';
  const bad = lines.some((l) => !l.ingredientId || (toQuantity(l.quantity) ?? 0) <= 0);
  const save = useMutation({
    mutationFn: () => unwrap(api.PUT('/menu/items/{id}/recipe', { params: { path: { id: dishId } }, body: { variantId, lines: lines.map((l) => ({ ingredientId: l.ingredientId, quantity: toQuantity(l.quantity)!, unit: l.unit })) } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['recipe', dishId] }),
  });
  const set = (i: number, patch: Partial<DraftLine>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  return (
    <section aria-label={`Recipe: ${title}`} className="rounded-card border border-line bg-surface p-4">
      <h3 className="mb-3 text-lg font-bold">{title}</h3>
      {lines.length === 0 && <p className="mb-3 text-ink-soft">{variantId ? 'Uses the dish’s recipe.' : 'No recipe: orders take nothing from stock.'}</p>}
      <ul className="space-y-3">
        {lines.map((l, i) => (
          <li key={i} className="grid grid-cols-[minmax(0,1fr)_6rem_6.5rem_auto] items-end gap-2">
            <Choice label="Ingredient" value={l.ingredientId} disabled={!can('inventory.adjust')} onChange={(e) => set(i, { ingredientId: e.target.value, unit: unitsFor[baseOf(e.target.value)]![0]!.code })}>
              <option value="">Choose</option>{active.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
            </Choice>
            <Field label="Amount" inputMode="decimal" value={l.quantity} disabled={!can('inventory.adjust')} onChange={(e) => set(i, { quantity: e.target.value })} />
            <Choice label="Unit" value={l.unit} disabled={!can('inventory.adjust')} onChange={(e) => set(i, { unit: e.target.value })}>{unitsFor[baseOf(l.ingredientId)]!.map((u) => <option key={u.code} value={u.code}>{u.label}</option>)}</Choice>
            {can('inventory.adjust') && <Button look="secondary" aria-label={`Remove line ${i + 1}`} onClick={() => setLines(lines.filter((_, j) => j !== i))}>×</Button>}
          </li>
        ))}
      </ul>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      {save.isSuccess && <Notice tone="success">Saved.</Notice>}
      {can('inventory.adjust') && (
        <div className="mt-3 flex flex-wrap gap-2">
          <Button look="secondary" onClick={() => setLines([...lines, { ingredientId: '', quantity: '', unit: 'g' }])}>Add an ingredient</Button>
          <Button busy={save.isPending} disabled={bad} onClick={() => save.mutate()}>Save {title === 'The dish' ? 'recipe' : `recipe for ${title.toLowerCase()}`}</Button>
        </div>
      )}
    </section>
  );
}

function Transfers({ branchId, branches }: { branchId: string; branches: Schemas['Branch'][] }) {
  const can = useCan();
  const queries = useQueryClient();
  const [sending, setSending] = useState(false);
  const [cancelling, setCancelling] = useState<Schemas['Transfer'] | null>(null);
  const receive = useMutation({ mutationFn: (id: string) => unwrap(api.POST('/stock-transfers/{id}/receive', { params: { path: { id }, header: { 'Idempotency-Key': `receive-${id}` } } })), onSettled: () => { void queries.invalidateQueries({ queryKey: ['transfers'] }); void queries.invalidateQueries({ queryKey: ['stock'] }); } });
  return (
    <>
      {can('inventory.adjust') && branches.length > 1 && <Button className="mb-4" onClick={() => setSending(true)}>Send stock to another branch</Button>}
      {branches.length < 2 && <p className="mb-4 text-ink-soft">Transfers need a second branch.</p>}
      {receive.isError && <Notice tone="error">{receive.error.message}</Notice>}
      <PagedList<Schemas['Transfer']> queryKey={['transfers', branchId]} empty="No transfers yet." load={(cursor) => body(api.GET('/stock-transfers', { params: { query: { branchId, cursor } } }))}>
        {(t) => (
          <li key={t.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
            <span>
              <strong>{t.fromBranch} → {t.toBranch}</strong> <span className="text-sm">{t.status === 'SENT' ? 'on its way' : t.status === 'RECEIVED' ? 'received' : 'cancelled'}</span>
              <span className="block text-sm text-ink-soft">{t.lines.map((l) => `${amount(l.quantity, l.unit)} ${l.name}`).join(', ')}, {when(t.createdAt)}</span>
            </span>
            {t.status === 'SENT' && can('inventory.adjust') && (
              <span className="flex gap-2">
                {t.toBranchId === branchId && <Button busy={receive.isPending} onClick={() => receive.mutate(t.id)}>Received</Button>}
                {t.fromBranchId === branchId && <Button look="secondary" onClick={() => setCancelling(t)}>Cancel</Button>}
              </span>
            )}
          </li>
        )}
      </PagedList>
      {sending && <SendStock fromBranchId={branchId} branches={branches} onClose={() => setSending(false)} />}
      {cancelling && <ReasonDialog title="Cancel this transfer?" text="The stock goes back to the branch it left." label="Cancel transfer" danger
        act={(reason) => unwrap(api.POST('/stock-transfers/{id}/cancel', { params: { path: { id: cancelling.id } }, body: { reason } }))}
        onClose={() => setCancelling(null)} onDone={() => { setCancelling(null); void queries.invalidateQueries({ queryKey: ['transfers'] }); void queries.invalidateQueries({ queryKey: ['stock'] }); }} />}
    </>
  );
}

function SendStock({ fromBranchId, branches, onClose }: { fromBranchId: string; branches: Schemas['Branch'][]; onClose: () => void }) {
  const queries = useQueryClient();
  const ingredients = useIngredients();
  const others = branches.filter((b) => b.id !== fromBranchId);
  const [to, setTo] = useState(others[0]?.id ?? '');
  const [lines, setLines] = useState<DraftLine[]>([{ ingredientId: '', quantity: '', unit: 'g' }]);
  const [note, setNote] = useState('');
  const [key] = useState(() => crypto.randomUUID());
  const baseOf = (id: string) => ingredients.data?.find((i) => i.id === id)?.baseUnit ?? 'g';
  const bad = !to || lines.some((l) => !l.ingredientId || (toQuantity(l.quantity) ?? 0) <= 0);
  const go = useMutation({
    mutationFn: () => unwrap(api.POST('/stock-transfers', { params: { header: { 'Idempotency-Key': key } }, body: { fromBranchId, toBranchId: to, note: note.trim() || undefined, lines: lines.map((l) => ({ ingredientId: l.ingredientId, quantity: toQuantity(l.quantity)!, unit: l.unit })) } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['transfers'] }); void queries.invalidateQueries({ queryKey: ['stock'] }); onClose(); },
  });
  const set = (i: number, patch: Partial<DraftLine>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  return (
    <Dialog title="Send stock" onClose={onClose} wide>
      <Choice label="To" value={to} onChange={(e) => setTo(e.target.value)}>{others.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>
      <ul className="space-y-3">
        {lines.map((l, i) => (
          <li key={i} className="grid grid-cols-[minmax(0,1fr)_6rem_6.5rem] items-end gap-2">
            <Choice label="Ingredient" value={l.ingredientId} onChange={(e) => set(i, { ingredientId: e.target.value, unit: unitsFor[baseOf(e.target.value)]![0]!.code })}>
              <option value="">Choose</option>{ingredients.data?.filter((x) => !x.archived).map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
            </Choice>
            <Field label="Amount" inputMode="decimal" value={l.quantity} onChange={(e) => set(i, { quantity: e.target.value })} />
            <Choice label="Unit" value={l.unit} onChange={(e) => set(i, { unit: e.target.value })}>{unitsFor[baseOf(l.ingredientId)]!.map((u) => <option key={u.code} value={u.code}>{u.label}</option>)}</Choice>
          </li>
        ))}
      </ul>
      <Button look="secondary" onClick={() => setLines([...lines, { ingredientId: '', quantity: '', unit: 'g' }])}>Add another</Button>
      <Field label="Note for the other branch" value={note} onChange={(e) => setNote(e.target.value)} maxLength={300} />
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={go.isPending} disabled={bad} onClick={() => go.mutate()}>Send</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function History({ branchId }: { branchId: string }) {
  return (
    <PagedList<Schemas['Movement']> queryKey={['stock', 'movements', branchId]} empty="Nothing has moved yet." load={(cursor) => body(api.GET('/stock-movements', { params: { query: { branchId, cursor } } }))}>
      {(m) => (
        <li key={m.id} className="flex flex-wrap justify-between gap-3 py-3">
          <span><strong>{m.name}</strong> <span className="text-sm">{movementWords[m.kind]}</span>{m.reason && <span className="block text-sm text-ink-soft">{m.reason}</span>}</span>
          <span className="text-right"><strong className={m.quantity < 0 ? 'text-danger' : ''}>{m.quantity > 0 ? '+' : ''}{amount(m.quantity, m.unit)}</strong><span className="block text-sm text-ink-soft">{when(m.at)}</span></span>
        </li>
      )}
    </PagedList>
  );
}

const iso = (d: Date) => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' }).format(d);

function Report({ branchId }: { branchId: string }) {
  const [from, setFrom] = useState(() => iso(new Date(Date.now() - 6 * 86_400_000)));
  const [to, setTo] = useState(() => iso(new Date()));
  const included = useFeature('inventory.reports');
  const q = useQuery({ queryKey: ['stock', 'report', branchId, from, to], enabled: included.included && !!from && !!to && from <= to,
    queryFn: () => unwrap(api.GET('/inventory/report', { params: { query: { branchId, from, to } } })) });
  if (!included.loading && !included.included) return <Notice>Inventory reports need the {included.lowestPlan ?? 'next'} plan or higher.</Notice>;
  return (
    <>
      <div className="mb-6 flex flex-wrap gap-4">
        <div className="w-48"><Field label="From" type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></div>
        <div className="w-48"><Field label="To" type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} /></div>
      </div>
      {from > to ? <Notice tone="error">The end comes before the start.</Notice> : (
        <QueryView query={q}>{(r) => (
          <>
            <dl className="mb-6 grid gap-px overflow-hidden rounded-card border border-line bg-line sm:grid-cols-4">
              {([['Used by orders', r.usedValue], ['Wasted', r.wastedValue], ['Received', r.receivedValue], ['In stock now', r.stockValue]] as const).map(([label, v]) => (
                <div key={label} className="bg-surface px-4 py-3"><dt className="text-sm text-ink-soft">{label}</dt><dd className="text-2xl font-bold">{formatMoney(v)}</dd></div>
              ))}
            </dl>
            <div className="overflow-x-auto" tabIndex={0} role="region" aria-label="Stock by ingredient">
              <table className="w-full min-w-[44rem] text-left">
                <thead><tr className="border-b border-line">{['Ingredient', 'Opening', 'Received', 'Used', 'Wasted', 'Counts', 'Transfers', 'Closing'].map((h) => <th key={h} scope="col" className="py-2 pr-4 font-semibold">{h}</th>)}</tr></thead>
                <tbody>
                  {r.rows.map((row) => (
                    <tr key={row.ingredientId} className="border-b border-line">
                      <th scope="row" className="py-2 pr-4 font-semibold">{row.name}</th>
                      {[row.opening, row.received, row.used, row.wasted, row.adjusted, row.transferred, row.closing].map((v, i) => <td key={i} className="py-2 pr-4">{amount(v, row.unit)}</td>)}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}</QueryView>
      )}
    </>
  );
}
