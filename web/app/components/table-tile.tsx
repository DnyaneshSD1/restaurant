import { formatMoney } from '~/lib/format';

export type TableState = 'FREE' | 'SEATED' | 'ORDERED' | 'READY' | 'BILL';
const words: Record<TableState, string> = { FREE: 'Free', SEATED: 'Seated', ORDERED: 'In kitchen', READY: 'Food ready', BILL: 'Wants bill' };
const looks: Record<TableState, string> = {
  FREE: 'border-dashed border-line', SEATED: 'border-line bg-surface', ORDERED: 'border-line bg-surface',
  READY: 'border-ready bg-ready text-on-ready', BILL: 'border-new bg-new text-on-new',
};

export function TableTile({ label, seats, state, total, onOpen }: { label: string; seats: number; state: TableState; total?: number; onOpen: () => void }) {
  return (
    <button type="button" onClick={onOpen} className={`flex min-h-28 flex-col justify-between rounded-card border p-3 text-left ${looks[state]}`}>
      <span className="flex items-baseline justify-between">
        <strong className="text-2xl">{label}</strong><span className="text-sm">{seats} seats</span>
      </span>
      <span className="flex flex-wrap items-baseline justify-between gap-x-2 font-semibold">
        {words[state]}{total !== undefined && <span>{formatMoney(total)}</span>}
      </span>
    </button>
  );
}
