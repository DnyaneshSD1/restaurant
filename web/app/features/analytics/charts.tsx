import { useId, useState, type KeyboardEvent, type ReactNode } from 'react';

/**
 * Small charts drawn by hand in SVG, in the brand's accent: one series each, so colour only says "this is the measure".
 * Every chart has a hover and keyboard read-out and a table view, so no figure depends on seeing the bars.
 */

export type Bar = { key: string; label: string; short: string; value: number; detail?: string };

/** A rounded number a little above the largest value, so the top gridline is a clean figure. */
export function niceMax(max: number): number {
  if (max <= 0) return 1;
  const step = 10 ** Math.floor(Math.log10(max));
  for (const m of [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10]) if (m * step >= max) return m * step;
  return 10 * step;
}

/** A bar's outline: 4px rounded at the data end, square at the baseline. */
export function columnPath(x: number, y: number, w: number, h: number, r = 4): string {
  if (h <= 0) return '';
  const rr = Math.min(r, w / 2, h);
  return `M${x},${y + h}V${y + rr}Q${x},${y} ${x + rr},${y}H${x + w - rr}Q${x + w},${y} ${x + w},${y + rr}V${y + h}Z`;
}

function TableToggle({ shown, onToggle, controls }: { shown: boolean; onToggle: () => void; controls: string }) {
  return <button type="button" aria-expanded={shown} aria-controls={controls} onClick={onToggle} className="min-h-12 text-sm font-semibold underline">{shown ? 'Hide the table' : 'Show as a table'}</button>;
}

export function ColumnChart({ title, bars, format, valueName }: { title: string; bars: Bar[]; format: (n: number) => string; valueName: string }) {
  const [active, setActive] = useState<number | null>(null);
  const [table, setTable] = useState(false);
  const id = useId();
  const W = 720, H = 220, left = 64, bottom = 28, top = 12;
  const plotW = W - left - 8, plotH = H - top - bottom;
  const max = niceMax(Math.max(0, ...bars.map((b) => b.value)));
  const band = plotW / Math.max(1, bars.length);
  const width = Math.min(24, band * 0.6);
  const every = Math.max(1, Math.ceil(bars.length / 8));
  const y = (v: number) => top + plotH - (v / max) * plotH;
  const keys = (e: KeyboardEvent) => {
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      e.preventDefault();
      setActive((a) => Math.min(bars.length - 1, Math.max(0, (a ?? -1) + (e.key === 'ArrowRight' ? 1 : -1))));
    }
  };
  const total = bars.reduce((s, b) => s + b.value, 0);
  const current = active === null ? null : bars[active];
  return (
    <figure className="rounded-card border border-line bg-surface p-4">
      <figcaption className="mb-2 flex flex-wrap items-baseline justify-between gap-2">
        <span className="font-bold">{title}</span>
        <TableToggle shown={table} onToggle={() => setTable((t) => !t)} controls={`${id}-table`} />
      </figcaption>
      <div className="relative">
        <svg viewBox={`0 0 ${W} ${H}`} className="block h-auto w-full outline-offset-4" role="img" tabIndex={0} onKeyDown={keys} onBlur={() => setActive(null)}
          aria-label={`${title}. ${bars.length} bars, total ${format(total)}. Use the arrow keys to read each bar.`}>
          {[0, 0.5, 1].map((f) => (
            <g key={f}>
              <line x1={left} x2={W - 8} y1={y(max * f)} y2={y(max * f)} stroke="currentColor" strokeOpacity={f === 0 ? 0.5 : 0.15} strokeWidth={1} />
              <text x={left - 8} y={y(max * f)} dy="0.32em" textAnchor="end" className="fill-ink-soft text-[12px]">{format(max * f)}</text>
            </g>
          ))}
          {bars.map((b, i) => {
            const x = left + i * band + (band - width) / 2;
            const h = (b.value / max) * plotH;
            return (
              <g key={b.key} onMouseEnter={() => setActive(i)} onMouseLeave={() => setActive(null)}>
                <rect x={left + i * band} y={top} width={band} height={plotH} fill="transparent" />
                <path d={columnPath(x, top + plotH - h, width, h)} className="fill-accent" opacity={active === null || active === i ? 1 : 0.5} />
                {i % every === 0 && <text x={left + i * band + band / 2} y={H - 8} textAnchor="middle" className="fill-ink-soft text-[12px]">{b.short}</text>}
              </g>
            );
          })}
        </svg>
        {current && (
          <div role="status" className="pointer-events-none absolute top-0 z-10 -translate-x-1/2 rounded-control border border-line bg-surface px-3 py-2 text-sm shadow"
            style={{ left: `${((left + (active! + 0.5) * band) / W) * 100}%` }}>
            <div className="font-semibold">{current.label}</div>
            <div>{valueName}: {format(current.value)}</div>
            {current.detail && <div className="text-ink-soft">{current.detail}</div>}
          </div>
        )}
      </div>
      {table && (
        <table id={`${id}-table`} className="mt-3 w-full text-left text-sm">
          <thead><tr className="border-b border-line"><th className="py-2">When</th><th className="py-2 text-right">{valueName}</th><th className="py-2">Details</th></tr></thead>
          <tbody>{bars.map((b) => <tr key={b.key} className="border-b border-line/40"><td className="py-1">{b.label}</td><td className="py-1 text-right tabular-nums">{format(b.value)}</td><td className="py-1 text-ink-soft">{b.detail}</td></tr>)}</tbody>
        </table>
      )}
    </figure>
  );
}

export type Cell = { weekday: number; hour: number; value: number; label: string };
const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
export const hourName = (h: number) => `${h % 12 === 0 ? 12 : h % 12} ${h < 12 || h === 24 ? 'am' : 'pm'}`;

/** Busy times: one light-to-dark scale of the accent, from quiet to busy. Hours outside opening times are left out. */
export function Heatmap({ title, cells, legend }: { title: string; cells: Cell[]; legend: ReactNode }) {
  const [active, setActive] = useState<Cell | null>(null);
  const [table, setTable] = useState(false);
  const id = useId();
  if (cells.length === 0) return null;
  const hours = cells.map((c) => c.hour);
  const first = Math.min(...hours), last = Math.max(...hours);
  const columns = Array.from({ length: last - first + 1 }, (_, i) => first + i);
  const max = Math.max(...cells.map((c) => c.value));
  const at = (w: number, h: number) => cells.find((c) => c.weekday === w && c.hour === h);
  const shade = (v: number) => `color-mix(in oklab, var(--color-accent) ${Math.round(12 + (88 * v) / max)}%, var(--color-surface))`;
  return (
    <figure className="rounded-card border border-line bg-surface p-4">
      <figcaption className="mb-2 flex flex-wrap items-baseline justify-between gap-2">
        <span className="font-bold">{title}</span>
        <TableToggle shown={table} onToggle={() => setTable((t) => !t)} controls={`${id}-table`} />
      </figcaption>
      <div className="overflow-x-auto">
        <div className="grid min-w-[36rem] gap-[2px]" style={{ gridTemplateColumns: `3rem repeat(${columns.length}, minmax(1.5rem, 1fr))` }} aria-hidden="true">
          <span />
          {columns.map((h) => <span key={h} className="text-center text-xs text-ink-soft">{(h - first) % 2 === 0 ? hourName(h) : ''}</span>)}
          {WEEKDAYS.map((name, i) => (
            <div key={name} className="contents">
              <span className="text-sm text-ink-soft">{name}</span>
              {columns.map((h) => {
                const c = at(i + 1, h);
                return <span key={h} className="h-7 rounded-[4px]" style={{ background: c ? shade(c.value) : 'transparent' }} onMouseEnter={() => setActive(c ?? null)} onMouseLeave={() => setActive(null)} />;
              })}
            </div>
          ))}
        </div>
      </div>
      <p className="mt-2 min-h-6 text-sm" role="status">{active ? `${WEEKDAYS[active.weekday - 1]} ${hourName(active.hour)}: ${active.label}` : legend}</p>
      {table && (
        <table id={`${id}-table`} className="mt-3 w-full text-left text-sm">
          <thead><tr className="border-b border-line"><th className="py-2">Day</th><th className="py-2">Hour</th><th className="py-2">Average</th></tr></thead>
          <tbody>{cells.map((c) => <tr key={`${c.weekday}-${c.hour}`} className="border-b border-line/40"><td className="py-1">{WEEKDAYS[c.weekday - 1]}</td><td className="py-1">{hourName(c.hour)}</td><td className="py-1">{c.label}</td></tr>)}</tbody>
        </table>
      )}
    </figure>
  );
}

/** A headline figure with its comparison in words beside it. */
export function Stat({ label, value, note }: { label: string; value: ReactNode; note?: ReactNode }) {
  return (
    <div className="bg-surface px-4 py-3">
      <dt className="text-sm text-ink-soft">{label}</dt>
      <dd className="text-2xl font-bold tabular-nums">{value}</dd>
      {note && <dd className="text-sm text-ink-soft">{note}</dd>}
    </div>
  );
}

/** Compact rupees for axes: ₹1.2L, ₹45K, ₹900. */
export function shortMoney(paise: number): string {
  const r = paise / 100;
  if (r >= 1e7) return `₹${+(r / 1e7).toFixed(1)}Cr`;
  if (r >= 1e5) return `₹${+(r / 1e5).toFixed(1)}L`;
  if (r >= 1e3) return `₹${+(r / 1e3).toFixed(1)}K`;
  return `₹${Math.round(r)}`;
}
