import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { Button, Choice, Field } from '~/components/ui';
import { useBranches } from '~/features/restaurant/shared';

/** Today's date in India, as the API counts days: 2026-12-25. */
export function indiaToday(now = new Date()): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now);
}

export function addDays(day: string, n: number): string {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}

export const daysBetween = (from: string, to: string) => Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000) + 1;

/** 25 Dec, or 19–25 Dec for a range. */
export function span(from: string, to: string): string {
  const f = new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'short', timeZone: 'UTC' });
  const a = f.format(new Date(`${from}T00:00:00Z`));
  return from === to ? a : `${a}–${f.format(new Date(`${to}T00:00:00Z`))}`;
}

export type Preset = { key: string; label: string; days: number; offset?: number; month?: boolean };

export const DASHBOARD_PRESETS: Preset[] = [
  { key: 'today', label: 'Today', days: 1 }, { key: 'yesterday', label: 'Yesterday', days: 1, offset: 1 },
  { key: '7d', label: 'Last 7 days', days: 7 }, { key: '30d', label: 'Last 30 days', days: 30 },
];
export const REPORT_PRESETS: Preset[] = [
  { key: '7d', label: 'Last 7 days', days: 7 }, { key: '30d', label: 'Last 30 days', days: 30 }, { key: 'month', label: 'This month', days: 0, month: true }, { key: '90d', label: 'Last 90 days', days: 90 },
];

export function presetRange(p: Preset, today = indiaToday()): { from: string; to: string } {
  if (p.month) return { from: `${today.slice(0, 8)}01`, to: today };
  const to = addDays(today, -(p.offset ?? 0));
  return { from: addDays(to, -(p.days - 1)), to };
}

/** The period and branch a screen shows, kept in the address so a view can be shared and reloaded. */
export function usePeriod(presets: Preset[], fallback: string) {
  const [params, setParams] = useSearchParams();
  const today = indiaToday();
  const preset = presets.find((p) => p.key === (params.get('range') ?? fallback));
  const custom = params.get('range') === 'custom' && params.get('from') && params.get('to');
  const range = custom ? { from: params.get('from')!, to: params.get('to')! } : presetRange(preset ?? presets.find((p) => p.key === fallback)!, today);
  const branchId = params.get('branch') ?? undefined;
  const set = (next: Record<string, string | undefined>) => setParams((old) => {
    const p = new URLSearchParams(old);
    Object.entries(next).forEach(([k, v]) => (v ? p.set(k, v) : p.delete(k)));
    return p;
  }, { replace: true });
  return { ...range, branchId, key: custom ? 'custom' : (preset?.key ?? fallback), set, today };
}

/** One row above the charts: preset periods, a custom range, and the branch. */
export function PeriodFilter({ period, presets, maxDays, label }: { period: ReturnType<typeof usePeriod>; presets: Preset[]; maxDays: number; label: string }) {
  const branches = useBranches();
  const [custom, setCustom] = useState(period.key === 'custom');
  const [from, setFrom] = useState(period.from);
  const [to, setTo] = useState(period.to);
  const days = daysBetween(from, to);
  const problem = from > to ? 'The start is after the end.' : to > period.today ? 'Choose dates up to today.' : days > maxDays ? `Choose at most ${maxDays} days.` : undefined;
  return (
    <div className="mb-6 space-y-3" role="group" aria-label={label}>
      <div className="flex flex-wrap items-end gap-3">
        <div role="radiogroup" aria-label="Period" className="flex flex-wrap gap-1">
          {presets.map((p) => (
            <button key={p.key} type="button" role="radio" aria-checked={!custom && period.key === p.key} onClick={() => { setCustom(false); period.set({ range: p.key, from: undefined, to: undefined }); }}
              className={`min-h-12 rounded-control px-4 font-semibold ${!custom && period.key === p.key ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>{p.label}</button>
          ))}
          <button type="button" role="radio" aria-checked={custom} onClick={() => setCustom(true)}
            className={`min-h-12 rounded-control px-4 font-semibold ${custom ? 'bg-ink text-bg' : 'border border-line bg-surface'}`}>Choose dates</button>
        </div>
        {(branches.data?.length ?? 0) > 1 && (
          <div className="min-w-56">
            <Choice label="Branch" value={period.branchId ?? ''} onChange={(e) => period.set({ branch: e.target.value || undefined })}>
              <option value="">All my branches</option>
              {branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
            </Choice>
          </div>
        )}
      </div>
      {custom && (
        <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); if (!problem) period.set({ range: 'custom', from, to }); }}>
          <div className="w-44"><Field label="From" type="date" value={from} max={period.today} onChange={(e) => setFrom(e.target.value)} /></div>
          <div className="w-44"><Field label="To" type="date" value={to} max={period.today} onChange={(e) => setTo(e.target.value)} error={problem} /></div>
          <Button type="submit" look="secondary" disabled={!!problem}>Show</Button>
        </form>
      )}
    </div>
  );
}

/** "+12%" against the period before, or nothing when there is nothing to compare with. */
export function change(now: number, before: number): string | null {
  if (before === 0) return null;
  const p = Math.round(((now - before) / before) * 100);
  return `${p > 0 ? '+' : ''}${p}%`;
}
