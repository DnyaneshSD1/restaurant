import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Check, Choice, Dialog, Field, linkButton, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, toPaise, toRupees } from '~/lib/format';
import { uploadPicture } from '~/lib/upload';
import { dietWords } from './menu-picker';
import { useBranches } from './shared';

type Item = Schemas['MenuItem'];
type Group = Schemas['AddonGroup'];
type Category = Schemas['Category'];
const days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

const useMenu = () => ({
  categories: useQuery({ queryKey: ['menu', 'categories'], queryFn: () => unwrap(api.GET('/menu/categories')) }),
  groups: useQuery({ queryKey: ['menu', 'groups'], queryFn: () => unwrap(api.GET('/menu/addon-groups')) }),
  items: useQuery({
    queryKey: ['menu', 'items'],
    queryFn: async () => {
      const all: Item[] = [];
      let cursor: string | undefined;
      do {
        const page = await body(api.GET('/menu/items', { params: { query: { cursor, limit: 100 } } }));
        all.push(...page.data);
        cursor = page.nextCursor ?? undefined;
      } while (cursor);
      return all;
    },
  }),
});
const useSaved = (onDone: () => void) => {
  const queries = useQueryClient();
  return async () => { await Promise.all([queries.invalidateQueries({ queryKey: ['menu'] }), queries.invalidateQueries({ queryKey: ['branch-menu'] })]); onDone(); };
};

export function Menu() {
  const { categories, groups, items } = useMenu();
  const branches = useBranches();
  const [chosen, setBranch] = useState('');
  const branchId = chosen || branches.data?.[0]?.id || '';
  const here = useQuery({ queryKey: ['menu', 'branch', branchId], enabled: !!branchId, queryFn: () => unwrap(api.GET('/branches/{branchId}/menu-items', { params: { path: { branchId } } })) });
  const [item, setItem] = useState<Item | { categoryId: string } | null>(null);
  const [category, setCategory] = useState<Category | 'new' | null>(null);
  const [group, setGroup] = useState<Group | 'new' | null>(null);
  const [stock, setStock] = useState<Item | null>(null);
  const [importing, setImporting] = useState(false);
  return (
    <>
      <PageTitle action={<div className="flex flex-wrap gap-3"><a className={linkButton} href="/api/v1/menu/export" download="menu.csv">Export</a><Button look="secondary" onClick={() => setImporting(true)}>Import</Button><Button onClick={() => setCategory('new')}>Add a category</Button></div>}>Menu</PageTitle>
      {(branches.data?.length ?? 0) > 1 && <div className="mb-6 max-w-sm"><Choice label="Show stock and prices at" value={branchId} onChange={(e) => setBranch(e.target.value)}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice></div>}
      <QueryView query={categories}>{(cats) => (
        <QueryView query={items}>{(all) => cats.length === 0 ? <p className="py-8 text-ink-soft">Start with a category such as Starters, or import your menu from a CSV file.</p> : (
          <div className="space-y-10">
            {cats.map((c) => (
              <section key={c.id} aria-label={c.name}>
                <div className="mb-2 flex flex-wrap items-center justify-between gap-3">
                  <h2 className="text-xl font-bold">{c.name}{!c.visible && <span className="font-normal text-ink-soft"> (hidden)</span>}</h2>
                  <div className="flex gap-3"><Button look="secondary" aria-label={`Edit category ${c.name}`} onClick={() => setCategory(c)}>Edit</Button><Button look="secondary" aria-label={`Add an item to ${c.name}`} onClick={() => setItem({ categoryId: c.id! })}>Add an item</Button></div>
                </div>
                <ul className="divide-y divide-line border-y border-line">
                  {all.filter((i) => i.categoryId === c.id).map((i) => {
                    const at = here.data?.find((b) => b.menuItemId === i.id);
                    const out = at && (!at.available || (at.soldOutUntil && new Date(at.soldOutUntil) > new Date()));
                    return (
                      <li key={i.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
                        <div className="flex min-w-0 items-center gap-3">
                          {i.imageUrl && <img src={i.imageUrl} alt="" width={56} height={56} loading="lazy" className="size-14 rounded-control object-cover" />}
                          <div><h3 className="font-semibold">{i.name}{!i.visible && <span className="font-normal text-ink-soft"> (hidden)</span>}</h3>
                            <p className="text-ink-soft">{dietWords[i.diet]}, {i.variants.length ? i.variants.map((v) => `${v.name} ${formatMoney(v.price)}`).join(', ') : formatMoney(at?.price ?? i.price)}{out && <strong className="text-danger">, sold out</strong>}</p></div>
                        </div>
                        <div className="flex gap-3">{branchId && <Button look="secondary" aria-label={`Stock and price of ${i.name}`} onClick={() => setStock(i)}>Stock</Button>}<Button look="secondary" aria-label={`Edit ${i.name}`} onClick={() => setItem(i)}>Edit</Button></div>
                      </li>
                    );
                  })}
                </ul>
              </section>
            ))}
            <section aria-label="Add-on groups">
              <div className="mb-2 flex items-center justify-between gap-3"><h2 className="text-xl font-bold">Add-on groups</h2><Button look="secondary" onClick={() => setGroup('new')}>Add a group</Button></div>
              <QueryView query={groups}>{(gs) => gs.length === 0 ? <p className="text-ink-soft">Groups such as “Choose a bread” can be shared by many dishes.</p> : (
                <ul className="divide-y divide-line border-y border-line">{gs.map((g) => <li key={g.id} className="flex items-center justify-between gap-3 py-3"><span><strong>{g.name}</strong><span className="block text-ink-soft">{g.addons.map((a) => a.name).join(', ')}</span></span><Button look="secondary" aria-label={`Edit group ${g.name}`} onClick={() => setGroup(g)}>Edit</Button></li>)}</ul>
              )}</QueryView>
            </section>
          </div>
        )}</QueryView>
      )}</QueryView>
      {item && <ItemForm item={'id' in item ? item : undefined} categoryId={item.categoryId} categories={categories.data ?? []} groups={groups.data ?? []} items={items.data ?? []} onClose={() => setItem(null)} />}
      {category && <CategoryForm category={category === 'new' ? undefined : category} position={categories.data?.length ?? 0} onClose={() => setCategory(null)} />}
      {group && <GroupForm group={group === 'new' ? undefined : group} onClose={() => setGroup(null)} />}
      {stock && here.isSuccess && <StockForm item={stock} branchId={branchId} now={here.data.find((b) => b.menuItemId === stock.id)} onClose={() => setStock(null)} />}
      {importing && <ImportDialog onClose={() => setImporting(false)} />}
    </>
  );
}

const Buttons = ({ busy, onClose, children }: { busy: boolean; onClose: () => void; children?: React.ReactNode }) => <div className="flex flex-wrap gap-3"><Button type="submit" busy={busy}>Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button>{children}</div>;

function CategoryForm({ category, position, onClose }: { category?: Category; position: number; onClose: () => void }) {
  const [name, setName] = useState(category?.name ?? '');
  const [order, setOrder] = useState(String(category?.position ?? position));
  const [visible, setVisible] = useState(category?.visible ?? true);
  const save = useMutation({ mutationFn: () => { const c = { name, position: Number(order), visible }; return unwrap(category ? api.PUT('/menu/categories/{id}', { params: { path: { id: category.id! } }, body: c }) : api.POST('/menu/categories', { body: c })); }, onSuccess: useSaved(onClose) });
  return (
    <Dialog title={category ? 'Edit category' : 'Add a category'} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Field label="Name" required maxLength={80} value={name} onChange={(e) => setName(e.target.value)} />
        <Field label="Position" hint="Lower numbers come first." type="number" min={0} required value={order} onChange={(e) => setOrder(e.target.value)} />
        <Check label="Show on the menu" checked={visible} onChange={(e) => setVisible(e.target.checked)} />
        <Buttons busy={save.isPending} onClose={onClose} />
      </form>
    </Dialog>
  );
}

type PriceRow = { key: number; id?: string; name: string; price: string; available: boolean };
let nextKey = 1;
const priceRow = (r?: { id?: string; name: string; price: number; available?: boolean }): PriceRow => ({ key: nextKey++, id: r?.id, name: r?.name ?? '', price: r ? toRupees(r.price) : '', available: r?.available ?? true });

function PriceRows({ what, rows, setRows, withStock }: { what: string; rows: PriceRow[]; setRows: (r: PriceRow[]) => void; withStock?: boolean }) {
  const edit = (key: number, change: Partial<PriceRow>) => setRows(rows.map((r) => (r.key === key ? { ...r, ...change } : r)));
  return (
    <div className="space-y-3">
      {rows.map((r, i) => (
        <div key={r.key} className="grid grid-cols-[1fr_7rem] items-end gap-3 sm:grid-cols-[1fr_7rem_auto]">
          <Field label={`${what} ${i + 1}`} required value={r.name} onChange={(e) => edit(r.key, { name: e.target.value })} />
          <Field label={`Price ${i + 1} (₹)`} inputMode="decimal" required value={r.price} onChange={(e) => edit(r.key, { price: e.target.value })} />
          <div className="flex items-center gap-3">{withStock && <Check label="In stock" aria-label={`${r.name || what} in stock`} checked={r.available} onChange={(e) => edit(r.key, { available: e.target.checked })} />}<button type="button" className="min-h-12 underline" aria-label={`Remove ${what.toLowerCase()} ${i + 1}`} onClick={() => setRows(rows.filter((x) => x.key !== r.key))}>Remove</button></div>
        </div>
      ))}
      <Button look="secondary" onClick={() => setRows([...rows, priceRow()])}>Add {what.toLowerCase() === 'size' ? 'a size' : 'a choice'}</Button>
    </div>
  );
}
const priced = (rows: PriceRow[]) => rows.map((r) => {
  const price = toPaise(r.price);
  if (price === null) throw new Error(`Enter a price for ${r.name || 'every row'}, such as 140 or 140.50.`);
  return { id: r.id, name: r.name, price, available: r.available };
});

function GroupForm({ group, onClose }: { group?: Group; onClose: () => void }) {
  const [name, setName] = useState(group?.name ?? '');
  const [min, setMin] = useState(String(group?.minChoices ?? 0));
  const [max, setMax] = useState(String(group?.maxChoices ?? 1));
  const [rows, setRows] = useState(group ? group.addons.map(priceRow) : [priceRow()]);
  const save = useMutation({
    mutationFn: async () => { const g = { name, minChoices: Number(min), maxChoices: Number(max), addons: priced(rows) }; return unwrap(group ? api.PUT('/menu/addon-groups/{id}', { params: { path: { id: group.id! } }, body: g }) : api.POST('/menu/addon-groups', { body: g })); },
    onSuccess: useSaved(onClose),
  });
  return (
    <Dialog wide title={group ? 'Edit add-on group' : 'Add an add-on group'} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <Field label="Group name" hint="For example: Choose a bread" required maxLength={60} value={name} onChange={(e) => setName(e.target.value)} />
        <div className="grid grid-cols-2 gap-4"><Field label="Fewest choices" type="number" min={0} max={20} required value={min} onChange={(e) => setMin(e.target.value)} /><Field label="Most choices" type="number" min={1} max={20} required value={max} onChange={(e) => setMax(e.target.value)} /></div>
        <PriceRows what="Choice" rows={rows} setRows={setRows} withStock />
        <Buttons busy={save.isPending} onClose={onClose} />
      </form>
    </Dialog>
  );
}

type Schedule = Omit<Schemas['ItemSchedule'], 'price'> & { key: number; price: string };

function ItemForm({ item, categoryId, categories, groups, items, onClose }: { item?: Item; categoryId: string; categories: Category[]; groups: Group[]; items: Item[]; onClose: () => void }) {
  const [f, setF] = useState({ categoryId, name: item?.name ?? '', description: item?.description ?? '', diet: item?.diet ?? 'VEG', price: item ? toRupees(item.price) : '', taxCode: item?.taxCode ?? 'RESTAURANT_5', allergens: item?.allergens.join(', ') ?? '', visible: item?.visible ?? true });
  const set = (change: Partial<typeof f>) => setF((old) => ({ ...old, ...change }));
  const [sizes, setSizes] = useState(() => item?.variants.map(priceRow) ?? []);
  const [groupIds, setGroupIds] = useState(() => item?.addonGroups.map((g) => g.id!) ?? []);
  const [combo, setCombo] = useState(() => item?.combo ?? []);
  const [schedules, setSchedules] = useState<Schedule[]>(() => item?.schedules.map((s) => ({ ...s, key: nextKey++, price: s.price === undefined ? '' : toRupees(s.price) })) ?? []);
  const [picture, setPicture] = useState<File>();
  const done = useSaved(onClose);
  const save = useMutation({
    mutationFn: async () => {
      const variants = priced(sizes).map(({ id, name, price }) => ({ id, name, price }));
      const price = variants.length ? Math.min(...variants.map((v) => v.price)) : toPaise(f.price);
      if (price === null) throw new Error('Enter a price, such as 140 or 140.50.');
      const input: Schemas['MenuItemInput'] = {
        categoryId: f.categoryId, name: f.name, description: f.description || undefined, diet: f.diet, price, taxCode: f.taxCode, visible: f.visible, allergens: f.allergens.split(',').map((a) => a.trim()).filter(Boolean),
        variants, addonGroupIds: groupIds, combo, version: item?.version,
        schedules: schedules.map(({ key: _key, price: p, ...s }) => {
          const happy = s.kind === 'PRICE' ? toPaise(p) : undefined;
          if (happy === null) throw new Error('Enter the happy-hour price.');
          return { ...s, price: happy };
        }),
        imageUploadId: picture ? (await uploadPicture(picture)).id : undefined,
      };
      return unwrap(item ? api.PUT('/menu/items/{id}', { params: { path: { id: item.id } }, body: input }) : api.POST('/menu/items', { body: input }));
    },
    onSuccess: done,
  });
  const remove = useMutation({ mutationFn: () => body(api.DELETE('/menu/items/{id}', { params: { path: { id: item!.id } } })), onSuccess: done });
  const [removing, setRemoving] = useState(false);
  const editSchedule = (key: number, change: Partial<Schedule>) => setSchedules((old) => old.map((s) => (s.key === key ? { ...s, ...change } : s)));
  const others = items.filter((i) => i.id !== item?.id);
  return (
    <Dialog wide title={item ? `Edit ${item.name}` : 'Add an item'} onClose={onClose}>
      <form className="space-y-6" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {(save.error ?? remove.error) && <Notice tone="error">{(save.error ?? remove.error)!.message}</Notice>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Name" required maxLength={120} value={f.name} onChange={(e) => set({ name: e.target.value })} />
          <Choice label="Category" value={f.categoryId} onChange={(e) => set({ categoryId: e.target.value })}>{categories.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</Choice>
          {sizes.length === 0 && <Field label="Price (₹)" hint="Without GST" inputMode="decimal" required value={f.price} onChange={(e) => set({ price: e.target.value })} />}
          <Choice label="GST" hint="Ask your accountant if unsure." value={f.taxCode} onChange={(e) => set({ taxCode: e.target.value })}><option value="RESTAURANT_5">5%, most restaurants</option><option value="RESTAURANT_18">18%, restaurants in costlier hotels</option><option value="EXEMPT">No GST</option></Choice>
          <Choice label="Diet" value={f.diet} onChange={(e) => set({ diet: e.target.value as Item['diet'] })}>{Object.entries(dietWords).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</Choice>
          <Field label="Allergens (optional)" hint="Separate with commas" value={f.allergens} onChange={(e) => set({ allergens: e.target.value })} />
        </div>
        <Field label="Description (optional)" maxLength={1000} value={f.description} onChange={(e) => set({ description: e.target.value })} />
        <Field label={item?.imageUrl ? 'Replace the picture' : 'Picture (optional)'} hint="JPEG or PNG, up to 5 MB" type="file" accept="image/jpeg,image/png" onChange={(e) => setPicture(e.target.files?.[0])} />
        <Check label="Show on the menu" checked={f.visible} onChange={(e) => set({ visible: e.target.checked })} />
        <fieldset><legend className="mb-2 text-lg font-bold">Sizes</legend><PriceRows what="Size" rows={sizes} setRows={setSizes} /></fieldset>
        {groups.length > 0 && <fieldset><legend className="text-lg font-bold">Add-on groups</legend>{groups.map((g) => <Check key={g.id} label={g.name} checked={groupIds.includes(g.id!)} onChange={(e) => setGroupIds((old) => (e.target.checked ? [...old, g.id!] : old.filter((x) => x !== g.id)))} />)}</fieldset>}
        {others.length > 0 && (
          <fieldset className="space-y-3"><legend className="mb-2 text-lg font-bold">Combo</legend>
            <p className="text-ink-soft">Choose what is inside. The combo sells out when a part does.</p>
            {combo.map((p, i) => (
              <div key={i} className="grid grid-cols-[1fr_5rem_auto] items-end gap-3">
                <Choice label={`Part ${i + 1}`} value={p.menuItemId} onChange={(e) => setCombo(combo.map((x, n) => (n === i ? { ...x, menuItemId: e.target.value } : x)))}>{others.map((o) => <option key={o.id} value={o.id}>{o.name}</option>)}</Choice>
                <Field label={`How many ${i + 1}`} type="number" min={1} max={20} value={p.quantity} onChange={(e) => setCombo(combo.map((x, n) => (n === i ? { ...x, quantity: Number(e.target.value) } : x)))} />
                <button type="button" className="min-h-12 underline" aria-label={`Remove part ${i + 1}`} onClick={() => setCombo(combo.filter((_, n) => n !== i))}>Remove</button>
              </div>
            ))}
            <Button look="secondary" disabled={combo.length >= Math.min(10, others.length)} onClick={() => { const free = others.find((o) => !combo.some((c) => c.menuItemId === o.id)); if (free) setCombo([...combo, { menuItemId: free.id, quantity: 1 }]); }}>Add a part</Button>
          </fieldset>
        )}
        <fieldset className="space-y-4"><legend className="mb-2 text-lg font-bold">Serving times and happy hours</legend>
          {schedules.map((s, i) => (
            <div key={s.key} className="space-y-3 rounded-card border border-line p-4">
              <div className="grid gap-3 sm:grid-cols-4">
                <Choice label={`Rule ${i + 1}`} value={s.kind} onChange={(e) => editSchedule(s.key, { kind: e.target.value as Schedule['kind'] })}><option value="AVAILABILITY">Served only</option><option value="PRICE">Happy hour</option></Choice>
                <Field label={`From ${i + 1}`} type="time" required value={s.starts} onChange={(e) => editSchedule(s.key, { starts: e.target.value })} />
                <Field label={`Until ${i + 1}`} type="time" required value={s.ends} onChange={(e) => editSchedule(s.key, { ends: e.target.value })} />
                {s.kind === 'PRICE' && <Field label={`Happy-hour price ${i + 1} (₹)`} inputMode="decimal" required value={s.price} onChange={(e) => editSchedule(s.key, { price: e.target.value })} />}
              </div>
              <div role="group" aria-label={`Days of rule ${i + 1}`} className="flex flex-wrap gap-2">
                {days.map((d, n) => { const on = s.weekdays.includes(n + 1); return <button key={d} type="button" aria-pressed={on} className={`min-h-12 min-w-14 rounded-control border border-line font-semibold ${on ? 'bg-ink text-bg' : 'bg-surface'}`} onClick={() => editSchedule(s.key, { weekdays: on ? s.weekdays.filter((x) => x !== n + 1) : [...s.weekdays, n + 1] })}>{d}</button>; })}
                <button type="button" className="min-h-12 px-2 underline" aria-label={`Remove rule ${i + 1}`} onClick={() => setSchedules(schedules.filter((x) => x.key !== s.key))}>Remove</button>
              </div>
              {s.kind === 'PRICE' && sizes.length > 0 && <p className="text-ink-soft">Happy hours change dishes without sizes only.</p>}
            </div>
          ))}
          <Button look="secondary" onClick={() => setSchedules([...schedules, { key: nextKey++, kind: 'AVAILABILITY', weekdays: [1, 2, 3, 4, 5, 6, 7], starts: '08:00', ends: '11:00', price: '' }])}>Add a rule</Button>
        </fieldset>
        <Buttons busy={save.isPending} onClose={onClose}>{item && (removing ? <Button look="danger" busy={remove.isPending} onClick={() => remove.mutate()}>Yes, remove {item.name}</Button> : <Button look="secondary" onClick={() => setRemoving(true)}>Remove item</Button>)}</Buttons>
      </form>
    </Dialog>
  );
}

/** 4 in the morning: after the last guests, before the first. */
export function nextMorning(now = new Date()) {
  const t = new Date(now);
  t.setHours(4, 0, 0, 0);
  if (t <= now) t.setDate(t.getDate() + 1);
  return t.toISOString();
}

function StockForm({ item, branchId, now, onClose }: { item: Item; branchId: string; now?: Schemas['BranchItem']; onClose: () => void }) {
  const until = now?.soldOutUntil && new Date(now.soldOutUntil) > new Date() ? now.soldOutUntil : undefined;
  const [state, setState] = useState(now && !now.available ? 'OFF' : until ? 'TODAY' : 'ON');
  const [price, setPrice] = useState(now?.price === undefined ? '' : toRupees(now.price));
  const save = useMutation({
    mutationFn: async () => {
      const own = price.trim() ? toPaise(price) : undefined;
      if (own === null) throw new Error('Enter a price, such as 140 or 140.50.');
      return unwrap(api.PUT('/branches/{branchId}/menu-items/{id}', { params: { path: { branchId, id: item.id } }, body: { menuItemId: item.id, price: own, available: state !== 'OFF', soldOutUntil: state === 'TODAY' ? (until ?? nextMorning()) : undefined } }));
    },
    onSuccess: useSaved(onClose),
  });
  return (
    <Dialog title={item.name} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.isError && <Notice tone="error">{save.error.message}</Notice>}
        <fieldset><legend className="font-semibold">At this branch</legend>
          {[['ON', 'In stock'], ['TODAY', 'Sold out until tomorrow morning'], ['OFF', 'Not sold here']].map(([v, label]) => <label key={v} className="flex min-h-12 items-center gap-3"><input type="radio" name="stock" className="size-6 accent-accent" checked={state === v} onChange={() => setState(v!)} />{label}</label>)}
        </fieldset>
        {item.variants.length === 0 && <Field label="Price here (₹)" hint={`Leave empty to use ${formatMoney(item.price)}`} inputMode="decimal" value={price} onChange={(e) => setPrice(e.target.value)} />}
        <Buttons busy={save.isPending} onClose={onClose} />
      </form>
    </Dialog>
  );
}

function ImportDialog({ onClose }: { onClose: () => void }) {
  const input = useRef<HTMLInputElement>(null);
  const saved = useSaved(() => {});
  const go = useMutation({
    mutationFn: async () => {
      const file = input.current?.files?.[0];
      if (!file) throw new Error('Choose a file.');
      return unwrap(api.POST('/menu/import', { body: await file.text(), headers: { 'Content-Type': 'text/csv' }, bodySerializer: (b) => b }));
    },
    onSuccess: saved,
  });
  const r = go.data;
  return (
    <Dialog title="Import your menu" onClose={onClose}>
      <p>Use a CSV file with the columns category, name, description, diet, price, gst and visible. Prices are in rupees. Export your menu to see an example.</p>
      <p className="text-ink-soft">Dishes with the same category and name are updated. If one row has a problem, nothing is saved.</p>
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      {r && r.problems.length === 0 && <Notice tone="success">{r.created} added, {r.updated} updated.</Notice>}
      {r && r.problems.length > 0 && <div role="alert"><p className="font-semibold text-danger">Nothing was saved. Fix these rows and try again:</p><ul className="mt-2 max-h-60 space-y-1 overflow-y-auto">{r.problems.map((p) => <li key={p.row}>Row {p.row}: {p.message}</li>)}</ul></div>}
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); go.mutate(); }}>
        <label className="block font-semibold">CSV file<input ref={input} type="file" accept=".csv,text/csv" className="mt-1 block min-h-12 w-full font-normal" /></label>
        <div className="flex gap-3"><Button type="submit" busy={go.isPending}>Import</Button><Button look="secondary" onClick={onClose}>Close</Button></div>
      </form>
    </Dialog>
  );
}
