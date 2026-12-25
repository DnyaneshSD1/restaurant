import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { PagedList } from '~/components/paged';
import { QueryView } from '~/components/query-view';
import { Button, Choice, Dialog, Field, Notice, PageTitle } from '~/components/ui';
import { api, body, unwrap, type Schemas } from '~/lib/api';
import { when } from '~/lib/format';
import { PlanGate } from '~/lib/plan';
import { useBranches } from '../restaurant/shared';

type Connection = Schemas['Connection'];
type Item = Schemas['MenuItem'];
const apps = { ZOMATO: 'Zomato', SWIGGY: 'Swiggy', MIDDLEWARE: 'A middleware' };
const states = { AWAITING_APPROVAL: 'Waiting for approval', ACTIVE: 'Connected', PAUSED: 'Paused' };
const outcomes = { OK: 'Done', RETRY: 'Will try again', FAILED: 'Failed' };

/** Connections to delivery apps. None can work until the app approves the platform; this page says so plainly. */
export function Integrations() {
  return (
    <>
      <PageTitle>Delivery apps</PageTitle>
      <PlanGate feature="integrations.delivery" what="Connecting delivery apps">
        <Connections />
      </PlanGate>
    </>
  );
}

function Connections() {
  const q = useQuery({ queryKey: ['integrations'], queryFn: () => unwrap(api.GET('/integrations')) });
  const [adding, setAdding] = useState(false);
  const [matching, setMatching] = useState<Connection | null>(null);
  const [history, setHistory] = useState<Connection | null>(null);
  return (
    <div className="max-w-3xl space-y-6">
      <Notice>
        Zomato and Swiggy give their order connection only to partners they approve, and they have not approved this platform yet. You can ask to connect a branch now and match your menu;
        nothing is sent to them until they approve. Meanwhile, type their orders in under Orders, New order, choosing "From Zomato" or "From Swiggy".
      </Notice>
      <Button onClick={() => setAdding(true)}>Ask to connect a branch</Button>
      <QueryView query={q}>{(list) => list.length === 0 ? <p className="text-ink-soft">No connections yet.</p> : (
        <ul className="space-y-3">
          {list.map((c) => (
            <li key={c.id}>
              <article aria-label={`${apps[c.provider]}, ${c.branchName}`} className="space-y-2 rounded-card border border-line bg-surface p-4">
                <h2 className="text-lg font-bold">{apps[c.provider]} · {c.branchName}</h2>
                <p>{states[c.status!]}. ID on the app: {c.outletRef}. {c.mappedItems === 1 ? '1 item matched' : `${c.mappedItems ?? 0} items matched`}.</p>
                {!c.adapterInstalled && <p className="text-sm text-ink-soft">{apps[c.provider]} has not approved the platform yet, so this waits.</p>}
                {c.webhookUrl && <p className="text-sm">Give {apps[c.provider]} this address for orders: <code className="break-all">{c.webhookUrl}</code></p>}
                {c.problem && <Notice tone="error">{c.problem}</Notice>}
                <div className="flex flex-wrap gap-2">
                  <Button look="secondary" onClick={() => setMatching(c)} aria-label={`Match items for ${apps[c.provider]}, ${c.branchName}`}>Match items</Button>
                  <Button look="secondary" onClick={() => setHistory(c)} aria-label={`History for ${apps[c.provider]}, ${c.branchName}`}>History</Button>
                  <Remove connection={c} />
                </div>
              </article>
            </li>
          ))}
        </ul>
      )}</QueryView>
      {adding && <Request onClose={() => setAdding(false)} />}
      {matching && <Match connection={matching} onClose={() => setMatching(null)} />}
      {history && <History connection={history} onClose={() => setHistory(null)} />}
    </div>
  );
}

function Remove({ connection: c }: { connection: Connection }) {
  const queries = useQueryClient();
  const [sure, setSure] = useState(false);
  const drop = useMutation({ mutationFn: () => body(api.DELETE('/integrations/{id}', { params: { path: { id: c.id! } } })), onSuccess: () => queries.invalidateQueries({ queryKey: ['integrations'] }) });
  if (!sure) return <Button look="secondary" onClick={() => setSure(true)} aria-label={`Remove ${apps[c.provider]}, ${c.branchName}`}>Remove</Button>;
  return (
    <span className="flex flex-wrap items-center gap-2">
      <span>Remove it and its matched items?</span>
      <Button busy={drop.isPending} onClick={() => drop.mutate()}>Yes, remove</Button><Button look="secondary" onClick={() => setSure(false)}>Keep</Button>
      {drop.isError && <Notice tone="error">{drop.error.message}</Notice>}
    </span>
  );
}

function Request({ onClose }: { onClose: () => void }) {
  const queries = useQueryClient();
  const branches = useBranches();
  const [f, setF] = useState({ branchId: '', provider: 'ZOMATO' as Connection['provider'], outletRef: '' });
  const branchId = f.branchId || branches.data?.[0]?.id || '';
  const save = useMutation({
    mutationFn: () => unwrap(api.POST('/integrations', { body: { branchId, provider: f.provider, outletRef: f.outletRef.trim() } })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['integrations'] }); onClose(); },
  });
  return (
    <Dialog title="Ask to connect a branch" onClose={onClose}>
      {(branches.data?.length ?? 0) > 1 && <Choice label="Branch" value={branchId} onChange={(e) => setF({ ...f, branchId: e.target.value })}>{branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Choice>}
      <Choice label="App" value={f.provider} onChange={(e) => setF({ ...f, provider: e.target.value as Connection['provider'] })}>{Object.entries(apps).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</Choice>
      <Field label="The branch's ID on the app" hint="As the app's partner dashboard shows it." maxLength={64} value={f.outletRef} onChange={(e) => setF({ ...f, outletRef: e.target.value })} />
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} disabled={!branchId || !f.outletRef.trim()} onClick={() => save.mutate()}>Ask to connect</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

const useAllItems = () => useQuery({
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
});

type Row = { externalItemRef: string; menuItemId: string; variantId: string };

/** Each of the app's item IDs matched to a dish, and its size where the dish has sizes. */
function Match({ connection: c, onClose }: { connection: Connection; onClose: () => void }) {
  const queries = useQueryClient();
  const items = useAllItems();
  const current = useQuery({ queryKey: ['integrations', c.id, 'items'], queryFn: () => unwrap(api.GET('/integrations/{id}/items', { params: { path: { id: c.id! } } })) });
  const [rows, setRows] = useState<Row[] | null>(null);
  const list = rows ?? current.data?.map((m) => ({ externalItemRef: m.externalItemRef, menuItemId: m.menuItemId, variantId: m.variantId ?? '' })) ?? [];
  const set = (i: number, r: Partial<Row>) => setRows(list.map((x, j) => (j === i ? { ...x, ...r } : x)));
  const save = useMutation({
    mutationFn: () => unwrap(api.PUT('/integrations/{id}/items', { params: { path: { id: c.id! } }, body: list.filter((r) => r.externalItemRef.trim() || r.menuItemId)
      .map((r) => ({ externalItemRef: r.externalItemRef.trim(), menuItemId: r.menuItemId, variantId: r.variantId || undefined })) })),
    onSuccess: () => { void queries.invalidateQueries({ queryKey: ['integrations'] }); onClose(); },
  });
  return (
    <Dialog title={`Match ${apps[c.provider]} items`} wide onClose={onClose}>
      <p className="text-sm text-ink-soft">Use the item IDs from the app's menu. An order with an item not matched here waits, and you are told.</p>
      {current.isPending || items.isPending ? <p>Loading…</p> : (
        <ul className="space-y-3">
          {list.map((r, i) => {
            const dish = items.data?.find((d) => d.id === r.menuItemId);
            return (
              <li key={i} className="grid gap-2 sm:grid-cols-[1fr_1.4fr_1fr_auto] sm:items-end">
                <Field label={`App item ID ${i + 1}`} maxLength={64} value={r.externalItemRef} onChange={(e) => set(i, { externalItemRef: e.target.value })} />
                <Choice label={`Dish ${i + 1}`} value={r.menuItemId} onChange={(e) => set(i, { menuItemId: e.target.value, variantId: '' })}>
                  <option value="">Choose</option>{items.data?.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
                </Choice>
                {dish?.variants?.length ? (
                  <Choice label={`Size ${i + 1}`} value={r.variantId} onChange={(e) => set(i, { variantId: e.target.value })}>
                    <option value="">Choose</option>{dish.variants.map((v) => <option key={v.id} value={v.id}>{v.name}</option>)}
                  </Choice>
                ) : <span />}
                <Button look="secondary" onClick={() => setRows(list.filter((_, j) => j !== i))} aria-label={`Remove match ${i + 1}`}>Remove</Button>
              </li>
            );
          })}
        </ul>
      )}
      <Button look="secondary" onClick={() => setRows([...list, { externalItemRef: '', menuItemId: '', variantId: '' }])}>Add a match</Button>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      <div className="flex gap-3"><Button busy={save.isPending} onClick={() => save.mutate()}>Save matches</Button><Button look="secondary" onClick={onClose}>Cancel</Button></div>
    </Dialog>
  );
}

function History({ connection: c, onClose }: { connection: Connection; onClose: () => void }) {
  return (
    <Dialog title={`${apps[c.provider]} history`} wide onClose={onClose}>
      <PagedList queryKey={['integrations', c.id, 'log']} empty="Nothing yet." load={(cursor) => body(api.GET('/integrations/{id}/log', { params: { path: { id: c.id! }, query: { cursor } } }))}>
        {(e) => (
          <li key={`${e.at}-${e.operation}`} className="py-2">
            <span className="font-semibold">{outcomes[e.outcome]}</span> · <span className="text-ink-soft">{when(e.at)}</span>
            {e.detail && <span className="block">{e.detail}</span>}
          </li>
        )}
      </PagedList>
      <Button look="secondary" onClick={onClose}>Close</Button>
    </Dialog>
  );
}
