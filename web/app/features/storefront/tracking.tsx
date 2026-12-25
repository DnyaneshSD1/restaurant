import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Notice } from '~/components/ui';
import { finished, statusLook, statusWords, type Status } from '~/features/restaurant/shared';
import { api, unwrap, type Schemas } from '~/lib/api';
import { formatMoney, formatTime, when } from '~/lib/format';
import { usePollWhenOffline } from '~/lib/live';
import { stars } from './storefront';

const journey: Record<Schemas['Tracking']['fulfilment'], Status[]> = {
  DINE_IN: ['CONFIRMED', 'PREPARING', 'READY', 'COMPLETED'],
  TAKEAWAY: ['CONFIRMED', 'PREPARING', 'READY', 'COMPLETED'],
  DELIVERY: ['CONFIRMED', 'PREPARING', 'OUT_FOR_DELIVERY', 'DELIVERED'],
};
const headline: Partial<Record<Status, string>> = {
  CREATED: 'Sent. Waiting for the restaurant', CONFIRMED: 'The restaurant has your order', READY: 'Ready', COMPLETED: 'Enjoy your meal',
};

/** One order as its customer follows it: where it is, what is paid, and what they can do next. */
export function Tracking({ id }: { id: string }) {
  const [params, setParams] = useSearchParams();
  const back = params.get('paid') === '1';
  const poll = usePollWhenOffline(back ? 3_000 : 10_000);
  const q = useQuery({ queryKey: ['orders', 'tracking', id], queryFn: () => unwrap(api.GET('/orders/{id}/tracking', { params: { path: { id } } })),
    refetchInterval: (query) => (query.state.data && finished.includes(query.state.data.status) && query.state.data.due === 0 ? false : poll) });
  return (
    <QueryView query={q}>{(t) => (
      <div className="space-y-6">
        <header>
          <p className="text-ink-soft"><Link to={`/restaurant/${t.slug}`} className="underline">{t.restaurantName}</Link>, {t.branchName}{t.tableLabel ? `, table ${t.tableLabel}` : ''}</p>
          <h1 className="text-3xl font-bold">Order {t.number}</h1>
          <p className="text-ink-soft">{when(t.createdAt)}</p>
        </header>
        <div role="status" className={`rounded-card px-5 py-4 text-xl font-bold ${statusLook[t.status] ?? 'border border-line bg-surface'}`}>
          {headline[t.status] ?? statusWords[t.status]}
          {t.statusReason && <p className="mt-1 text-base font-normal">{t.statusReason}</p>}
          {t.promisedAt && !finished.includes(t.status) && t.status !== 'DELIVERED' && <p className="mt-1 text-base font-normal">Expected by {formatTime(t.promisedAt)}</p>}
          {t.partnerName && t.status === 'OUT_FOR_DELIVERY' && <p className="mt-1 text-base font-normal">With {t.partnerName}</p>}
        </div>
        {!['CANCELLED', 'REJECTED'].includes(t.status) && <Steps t={t} />}
        <section aria-label="What you ordered" className="rounded-card border border-line bg-surface p-5">
          <ul className="space-y-1">{t.lines.map((l, i) => <li key={i} className="flex justify-between gap-4"><span>{l.quantity} × {l.name}</span><span>{formatMoney(l.total)}</span></li>)}</ul>
          <dl className="mt-3 grid grid-cols-[1fr_auto] gap-y-1 border-t border-line pt-3">
            <dt className="font-bold">Total</dt><dd className="text-right font-bold">{formatMoney(t.total)}</dd>
            {t.paid > 0 && <><dt>Paid</dt><dd className="text-right">{formatMoney(t.paid)}</dd></>}
            {t.due > 0 && !['CANCELLED', 'REJECTED'].includes(t.status) && <><dt>To pay</dt><dd className="text-right">{formatMoney(t.due)}</dd></>}
          </dl>
          {t.receiptUrl && <a href={t.receiptUrl} className="mt-4 inline-flex min-h-12 items-center font-semibold underline">Download the receipt (PDF)</a>}
        </section>
        <Payment t={t} back={back} onSeen={() => setParams({}, { replace: true })} />
        {t.canCancel && <Cancel t={t} />}
        {t.canReview && <ReviewForm id={t.id} />}
        {t.review && (
          <section aria-label="Your review" className="rounded-card border border-line bg-surface p-5">
            <h2 className="mb-1 text-lg font-bold">Your review</h2>
            <p><span aria-hidden="true" className="text-accent">{stars(t.review.rating)}</span><span className="sr-only">{t.review.rating} out of 5</span></p>
            {t.review.body && <p className="mt-1 whitespace-pre-line">{t.review.body}</p>}
          </section>
        )}
        <Link to={`/restaurant/${t.slug}`} className="inline-flex min-h-12 items-center rounded-control border border-line bg-surface px-5 font-semibold">Order again from {t.restaurantName}</Link>
      </div>
    )}</QueryView>
  );
}

function Steps({ t }: { t: Schemas['Tracking'] }) {
  const reached = new Map(t.steps.map((s) => [s.status, s.at]));
  const path = journey[t.fulfilment];
  const furthest = Math.max(-1, ...path.map((s, i) => (reached.has(s) || (s === 'CONFIRMED' && (['ACCEPTED', 'PREPARING'] as Status[]).some((x) => reached.has(x))) ? i : -1)));
  return (
    <ol aria-label="Progress" className="grid grid-cols-4 gap-2">
      {path.map((s, i) => (
        <li key={s} aria-current={i === furthest ? 'step' : undefined} className={`rounded-control border-t-4 pt-2 text-sm ${i <= furthest ? 'border-ink font-semibold' : 'border-line text-ink-soft'}`}>
          {statusWords[s]}{reached.get(s) && <span className="block font-normal text-ink-soft">{formatTime(reached.get(s)!)}</span>}
        </li>
      ))}
    </ol>
  );
}

/** Razorpay's own page takes the payment. Coming back proves nothing: the order shows paid when Razorpay's signed event arrives. */
function Payment({ t, back, onSeen }: { t: Schemas['Tracking']; back: boolean; onSeen: () => void }) {
  const key = useRef('');
  const [waitedOut, setWaitedOut] = useState(false);
  const pay = useMutation({
    mutationFn: () => {
      key.current ||= crypto.randomUUID();
      return unwrap(api.POST('/orders/{id}/checkout', { params: { path: { id: t.id }, header: { 'Idempotency-Key': key.current } } }));
    },
    onSuccess: (p) => window.location.assign(p.url),
    onError: () => { key.current = ''; },
  });
  useEffect(() => {
    if (!back) return;
    if (t.paid > 0 && t.due === 0) { onSeen(); return; }
    const timer = setTimeout(() => setWaitedOut(true), 60_000);
    return () => clearTimeout(timer);
  }, [back, t.paid, t.due, onSeen]);
  if (back && t.paid > 0 && t.due === 0) return <Notice tone="success">Paid. Thank you.</Notice>;
  return (
    <>
      {back && !waitedOut && t.due === 0 && t.paid < t.total && <Notice>Checking your payment with Razorpay. This usually takes a few seconds.</Notice>}
      {back && waitedOut && <Notice>Razorpay has not confirmed the payment yet. If money left your account, it will show here once Razorpay confirms it, or be returned by Razorpay.</Notice>}
      {pay.isError && <Notice tone="error">{pay.error.message}</Notice>}
      {t.canPayOnline && <Button className="w-full sm:w-auto" busy={pay.isPending} onClick={() => pay.mutate()}>Pay {formatMoney(t.due)} online</Button>}
    </>
  );
}

function Cancel({ t }: { t: Schemas['Tracking'] }) {
  const client = useQueryClient();
  const cancel = useMutation({
    mutationFn: () => unwrap(api.POST('/orders/{id}/transitions', { params: { path: { id: t.id } }, body: { to: 'CANCELLED', version: t.version! } })),
    onSettled: () => client.invalidateQueries({ queryKey: ['orders'] }),
  });
  return (
    <div>
      {cancel.isError && <Notice tone="error">{cancel.error.message}</Notice>}
      <Button look="secondary" busy={cancel.isPending} onClick={() => cancel.mutate()}>Cancel this order</Button>
    </div>
  );
}

function ReviewForm({ id }: { id: string }) {
  const client = useQueryClient();
  const [rating, setRating] = useState(0);
  const [text, setText] = useState('');
  const send = useMutation({
    mutationFn: () => unwrap(api.POST('/orders/{id}/review', { params: { path: { id } }, body: { rating, body: text.trim() || undefined } })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['orders'] }),
  });
  return (
    <form className="space-y-4 rounded-card border border-line bg-surface p-5" onSubmit={(e) => { e.preventDefault(); if (rating) send.mutate(); }}>
      <fieldset>
        <legend className="mb-2 text-lg font-bold">How was it?</legend>
        <div className="flex gap-1">
          {[1, 2, 3, 4, 5].map((n) => (
            <label key={n} className="flex size-12 cursor-pointer items-center justify-center rounded-control text-3xl">
              <input type="radio" name="rating" value={n} className="sr-only" checked={rating === n} onChange={() => setRating(n)} />
              <span aria-hidden="true" className={n <= rating ? 'text-accent' : 'text-ink-soft'}>{n <= rating ? '★' : '☆'}</span>
              <span className="sr-only">{n} {n === 1 ? 'star' : 'stars'}</span>
            </label>
          ))}
        </div>
      </fieldset>
      <label className="block">
        <span className="mb-1 block font-semibold">Tell others (optional)</span>
        <textarea value={text} maxLength={1000} rows={3} onChange={(e) => setText(e.target.value)} className="w-full rounded-control border border-line bg-bg p-3" />
        <span className="text-sm text-ink-soft">{1000 - text.length} characters left. Your first name is shown with it.</span>
      </label>
      {send.isError && <Notice tone="error">{send.error.message}</Notice>}
      <Button type="submit" busy={send.isPending} disabled={!rating}>Post review</Button>
    </form>
  );
}
