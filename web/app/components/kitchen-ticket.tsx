import type { Schemas } from '~/lib/api';
import { formatTime, minutesSince } from '~/lib/format';

type Ticket = Schemas['KitchenTicket'];
type Status = Ticket['status'];
type Line = Ticket['lines'][number];

// Colour is never the only signal: each state also has its own word.
const states: Partial<Record<Status, { word: string; band: string }>> = {
  CONFIRMED: { word: 'New', band: 'bg-new text-on-new' },
  ACCEPTED: { word: 'Accepted', band: 'bg-accepted text-on-accepted' },
  PREPARING: { word: 'Preparing', band: 'bg-preparing text-on-preparing' },
  READY: { word: 'Ready', band: 'bg-ready text-on-ready' },
};
const moves: Partial<Record<Status, string>> = { ACCEPTED: 'Accept', PREPARING: 'Start cooking', READY: 'Order ready', REJECTED: 'Reject' };
/** A ticket older than this many minutes is shown as late. */
export const LATE_AFTER = 20;

export function KitchenTicket({ ticket, now, onMove, onPrep, busy }: {
  ticket: Ticket; now: Date; busy?: boolean;
  onMove: (to: Status) => void;
  /** Tapping a dish marks it as started, then done. Left out where the person may not prepare. */
  onPrep?: (line: Line, prep: 'PREPARING' | 'PREPARED') => void;
}) {
  const state = states[ticket.status];
  if (!state) return null;
  const minutes = minutesSince(ticket.placedAt, now);
  const late = minutes >= LATE_AFTER && ticket.status !== 'READY';
  const cooking = ticket.status === 'ACCEPTED' || ticket.status === 'PREPARING';
  const next = (ticket.allowedNext ?? []).filter((to): to is Status => to in moves);
  return (
    <article aria-label={`${ticket.number}, ${ticket.place}, ${state.word}${ticket.priority ? ', rush' : ''}${late ? ', late' : ''}`}
      className={`flex flex-col overflow-hidden rounded-card border bg-surface ${ticket.priority ? 'border-4 border-danger' : 'border-line'}`}>
      <header className={`flex items-baseline justify-between gap-3 px-4 py-3 ${state.band}`}>
        <h3 className="text-2xl font-bold">{ticket.place}</h3>
        <span className="text-lg font-semibold">{state.word}</span>
      </header>
      <p className="flex flex-wrap justify-between gap-x-3 px-4 pt-3 text-ink-soft">
        <span>{ticket.number}, {formatTime(ticket.placedAt)}</span>
        <span className="flex gap-2">
          {ticket.priority === 1 && <strong className="rounded-control bg-danger px-2 text-on-danger">Rush</strong>}
          <strong className={`text-lg ${late ? 'text-danger' : 'text-ink'}`}>{minutes} min{late && ' (late)'}</strong>
        </span>
      </p>
      {ticket.notes && <p className="px-4 pt-2 text-lg font-semibold text-danger">Note: {ticket.notes}</p>}
      <ul className="grow space-y-1 px-2 py-3">
        {ticket.lines.map((line) => {
          const done = line.prep === 'PREPARED';
          const text = (
            <>
              <strong>{line.quantity}</strong>
              <span>
                <span className={done ? 'line-through opacity-60' : ''}>{line.name}</span>
                {line.choices.length > 0 && <span className="block text-base text-ink-soft">{line.choices.join(', ')}</span>}
                {line.instructions && <em className="block text-base font-semibold not-italic text-danger">{line.instructions}</em>}
              </span>
              <span className="text-sm font-semibold">{done ? 'Done' : line.prep === 'PREPARING' ? 'Cooking' : ''}</span>
            </>
          );
          const row = 'grid w-full grid-cols-[2.25rem_1fr_auto] items-baseline gap-x-1 rounded-control px-2 py-1 text-left text-xl leading-snug';
          return (
            <li key={line.id}>
              {onPrep && cooking && !done && line.prep !== 'CANCELLED' ? (
                <button type="button" disabled={busy} className={`${row} min-h-12 hover:bg-bg`}
                  aria-label={`${line.quantity} ${line.name}: ${line.prep === 'PREPARING' ? 'mark done' : 'start'}`}
                  onClick={() => onPrep(line, line.prep === 'PREPARING' ? 'PREPARED' : 'PREPARING')}>{text}</button>
              ) : <div className={row}>{text}</div>}
            </li>
          );
        })}
      </ul>
      {next.length > 0 && (
        <div className="flex gap-2 p-3">
          {next.map((to) => (
            <button key={to} type="button" disabled={busy} onClick={() => onMove(to)}
              className={`min-h-16 rounded-control text-xl font-semibold disabled:opacity-50 ${to === 'REJECTED' ? 'border border-line px-4' : 'grow bg-ink text-bg'}`}>
              {moves[to]}
            </button>
          ))}
        </div>
      )}
    </article>
  );
}
