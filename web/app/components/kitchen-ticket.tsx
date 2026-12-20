import type { Schemas } from '~/lib/api';
import { formatTime, minutesSince } from '~/lib/format';

type Ticket = Schemas['KitchenTicket'];

// Colour is never the only signal: each state also has its own word.
const states: Partial<Record<Ticket['status'], { word: string; band: string; action?: string; next?: Ticket['status'] }>> = {
  CONFIRMED: { word: 'New', band: 'bg-new text-on-new', action: 'Accept', next: 'ACCEPTED' },
  ACCEPTED: { word: 'Accepted', band: 'bg-accepted text-on-accepted', action: 'Start cooking', next: 'PREPARING' },
  PREPARING: { word: 'Preparing', band: 'bg-preparing text-on-preparing', action: 'Order ready', next: 'READY' },
  READY: { word: 'Ready', band: 'bg-ready text-on-ready' },
};

export function KitchenTicket({ ticket, now, onMove }: { ticket: Ticket; now: Date; onMove: (to: Ticket['status']) => void }) {
  const state = states[ticket.status];
  if (!state) return null;
  const minutes = minutesSince(ticket.placedAt, now);
  return (
    <article aria-label={`${ticket.number}, ${ticket.place}, ${state.word}`} className="flex flex-col overflow-hidden rounded-card border border-line bg-surface">
      <header className={`flex items-baseline justify-between gap-3 px-4 py-3 ${state.band}`}>
        <h3 className="text-2xl font-bold">{ticket.place}</h3>
        <span className="text-lg font-semibold">{state.word}</span>
      </header>
      <p className="flex justify-between px-4 pt-3 text-ink-soft">
        <span>{ticket.number}, {formatTime(ticket.placedAt)}</span>
        <strong className="text-lg text-ink">{minutes} min</strong>
      </p>
      <ul className="grow space-y-3 px-4 py-3">
        {ticket.lines.map((line) => (
          <li key={line.id} className="grid grid-cols-[2.25rem_1fr] text-xl leading-snug">
            <strong>{line.quantity}</strong>
            <span>
              <span className={line.prep === 'PREPARED' ? 'line-through opacity-60' : ''}>{line.name}</span>
              {line.prep === 'PREPARED' && <span className="sr-only"> (prepared)</span>}
              {line.instructions && <em className="block text-base font-semibold not-italic text-danger">{line.instructions}</em>}
            </span>
          </li>
        ))}
      </ul>
      {state.action && state.next && (
        <button type="button" onClick={() => onMove(state.next!)} className="m-3 min-h-16 rounded-control bg-ink text-xl font-semibold text-bg">
          {state.action}
        </button>
      )}
    </article>
  );
}
