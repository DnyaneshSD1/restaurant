import { useRef, useState } from 'react';
import { Button, Dialog, Field, Notice } from '~/components/ui';
import type { Schemas } from '~/lib/api';
import { formatMoney } from '~/lib/format';

type Item = Schemas['PublicItem'];
export type CartLine = { key: number; item: Item; variantId?: string; addonIds: string[]; quantity: number; instructions: string };
export const dietWords = { VEG: 'Veg', NON_VEG: 'Non-veg', EGG: 'Egg', VEGAN: 'Vegan' };
export const asInput = (lines: CartLine[]): Schemas['OrderLineInput'][] => lines.map((l) => ({ menuItemId: l.item.id, variantId: l.variantId, addonIds: l.addonIds, quantity: l.quantity, instructions: l.instructions || undefined }));

/** For showing only. The server works out the real price. */
export function unitPrice(item: Item, variantId: string | undefined, addonIds: string[]) {
  const base = item.variants.find((v) => v.id === variantId)?.price ?? item.price;
  return base + item.addonGroups.flatMap((g) => g.addons).filter((a) => addonIds.includes(a.id!)).reduce((sum, a) => sum + a.price, 0);
}
const describe = (l: CartLine) => [l.item.variants.find((v) => v.id === l.variantId)?.name, ...l.item.addonGroups.flatMap((g) => g.addons).filter((a) => l.addonIds.includes(a.id!)).map((a) => a.name), l.instructions].filter(Boolean).join(', ');

export function useCart() {
  const [lines, setLines] = useState<CartLine[]>([]);
  const next = useRef(1);
  return {
    lines,
    add: (l: Omit<CartLine, 'key'>) => setLines((old) => {
      const same = old.find((o) => o.item.id === l.item.id && o.variantId === l.variantId && o.instructions === l.instructions && o.addonIds.join() === l.addonIds.join());
      return same ? old.map((o) => (o === same ? { ...o, quantity: Math.min(99, o.quantity + l.quantity) } : o)) : [...old, { ...l, key: next.current++ }];
    }),
    setQuantity: (key: number, quantity: number) => setLines((old) => (quantity < 1 ? old.filter((l) => l.key !== key) : old.map((l) => (l.key === key ? { ...l, quantity: Math.min(99, quantity) } : l)))),
    clear: () => setLines([]),
  };
}
export type Cart = ReturnType<typeof useCart>;

export function MenuPicker({ menu, cart }: { menu: Schemas['PublicMenu']; cart: Cart }) {
  const [choosing, setChoosing] = useState<Item | null>(null);
  if (menu.categories.length === 0) return <p className="py-8 text-ink-soft">The menu is empty.</p>;
  return (
    <div className="space-y-8">
      {menu.categories.map((c) => (
        <section key={c.name}>
          <h2 className="mb-2 text-xl font-bold">{c.name}</h2>
          <ul className="divide-y divide-line border-y border-line">
            {c.items.map((i) => {
              const mine = cart.lines.filter((l) => l.item.id === i.id).reduce((n, l) => n + l.quantity, 0);
              return (
                <li key={i.id} className="flex items-center gap-4 py-3">
                  {i.imageUrl && <img src={i.imageUrl} alt="" width={72} height={72} loading="lazy" className="size-18 shrink-0 rounded-control object-cover" />}
                  <div className="min-w-0 grow">
                    <h3 className="font-semibold">{i.name}</h3>
                    <p className="text-sm text-ink-soft">{dietWords[i.diet]}{i.allergens.length > 0 && `, contains ${i.allergens.join(', ')}`}</p>
                    {i.description && <p className="text-sm">{i.description}</p>}
                    <p className="font-semibold">{i.variants.length > 0 && 'From '}{formatMoney(i.price)}{mine > 0 && <span className="font-normal">, {mine} in the order</span>}</p>
                  </div>
                  {i.available
                    ? <Button look="secondary" className="shrink-0" aria-label={`Add ${i.name}`} onClick={() => (i.variants.length || i.addonGroups.length ? setChoosing(i) : cart.add({ item: i, addonIds: [], quantity: 1, instructions: '' }))}>Add</Button>
                    : <span className="shrink-0 px-2 text-ink-soft">Sold out</span>}
                </li>
              );
            })}
          </ul>
        </section>
      ))}
      {choosing && <ChooseDialog item={choosing} onClose={() => setChoosing(null)} onAdd={(l) => { cart.add(l); setChoosing(null); }} />}
    </div>
  );
}

function ChooseDialog({ item, onClose, onAdd }: { item: Item; onClose: () => void; onAdd: (l: Omit<CartLine, 'key'>) => void }) {
  const [variantId, setVariant] = useState(item.variants[0]?.id);
  const [addonIds, setAddons] = useState<string[]>([]);
  const [problem, setProblem] = useState('');
  const toggle = (group: Schemas['AddonGroup'], id: string) => setAddons((old) => {
    if (old.includes(id)) return old.filter((x) => x !== id);
    const inGroup = group.addons.map((a) => a.id!);
    const kept = group.maxChoices === 1 ? old.filter((x) => !inGroup.includes(x)) : old;
    return kept.filter((x) => inGroup.includes(x)).length >= group.maxChoices ? old : [...kept, id];
  });
  const add = () => {
    const short = item.addonGroups.find((g) => g.addons.filter((a) => addonIds.includes(a.id!)).length < g.minChoices);
    if (short) return setProblem(`${short.name}: choose at least ${short.minChoices}.`);
    onAdd({ item, variantId, addonIds, quantity: 1, instructions: '' });
  };
  const row = 'flex min-h-12 items-center gap-3';
  return (
    <Dialog title={item.name} onClose={onClose}>
      {problem && <Notice tone="error">{problem}</Notice>}
      {item.variants.length > 0 && (
        <fieldset><legend className="font-semibold">Size</legend>
          {item.variants.map((v) => <label key={v.id} className={row}><input type="radio" name="size" className="size-6 accent-accent" checked={variantId === v.id} onChange={() => setVariant(v.id)} /><span className="grow">{v.name}</span>{formatMoney(v.price)}</label>)}
        </fieldset>
      )}
      {item.addonGroups.map((g) => (
        <fieldset key={g.id}>
          <legend className="font-semibold">{g.name} <span className="font-normal text-ink-soft">{g.minChoices === g.maxChoices ? `Choose ${g.minChoices}` : g.minChoices ? `Choose ${g.minChoices} to ${g.maxChoices}` : `Up to ${g.maxChoices}`}</span></legend>
          {g.addons.map((a) => (
            <label key={a.id} className={`${row} ${a.available ? '' : 'text-ink-soft'}`}>
              <input type="checkbox" className="size-6 accent-accent" disabled={!a.available} checked={addonIds.includes(a.id!)} onChange={() => toggle(g, a.id!)} />
              <span className="grow">{a.name}{!a.available && ' (sold out)'}</span>{a.price > 0 && formatMoney(a.price)}
            </label>
          ))}
        </fieldset>
      ))}
      <div className="flex gap-3"><Button onClick={add}>Add for {formatMoney(unitPrice(item, variantId, addonIds))}</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

export function CartLines({ cart }: { cart: Cart }) {
  const [noting, setNoting] = useState<CartLine | null>(null);
  return (
    <>
      <ul className="divide-y divide-line">
        {cart.lines.map((l) => (
          <li key={l.key} className="py-3">
            <div className="flex items-baseline justify-between gap-3"><strong>{l.item.name}</strong><span>{formatMoney(unitPrice(l.item, l.variantId, l.addonIds) * l.quantity)}</span></div>
            {describe(l) && <p className="text-sm text-ink-soft">{describe(l)}</p>}
            <div className="mt-1 flex items-center gap-1">
              <button type="button" aria-label={`One less ${l.item.name}`} className="size-12 rounded-control border border-line text-xl" onClick={() => cart.setQuantity(l.key, l.quantity - 1)}>−</button>
              <span className="w-10 text-center font-semibold" aria-label={`${l.quantity} of ${l.item.name}`}>{l.quantity}</span>
              <button type="button" aria-label={`One more ${l.item.name}`} className="size-12 rounded-control border border-line text-xl" onClick={() => cart.setQuantity(l.key, l.quantity + 1)}>+</button>
              <button type="button" className="ml-auto min-h-12 px-2 underline" aria-label={`${l.instructions ? 'Change' : 'Add'} note for ${l.item.name}`} onClick={() => setNoting(l)}>{l.instructions ? 'Change note' : 'Add note'}</button>
            </div>
          </li>
        ))}
      </ul>
      {noting && <NoteDialog line={noting} onClose={() => setNoting(null)} onSave={(text) => { cart.setQuantity(noting.key, 0); cart.add({ ...noting, instructions: text }); setNoting(null); }} />}
    </>
  );
}

function NoteDialog({ line, onClose, onSave }: { line: CartLine; onClose: () => void; onSave: (text: string) => void }) {
  const [text, setText] = useState(line.instructions);
  return (
    <Dialog title={`Note for ${line.item.name}`} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); onSave(text.trim()); }}>
        <Field label="For the kitchen" hint="For example: less spicy, no onion." maxLength={200} value={text} onChange={(e) => setText(e.target.value)} />
        <div className="flex gap-3"><Button type="submit">Save</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
      </form>
    </Dialog>
  );
}
